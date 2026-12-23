"""Unit tests for scripts/rokt-size-report.sh.

Run with ``python3 -m unittest scripts/test_rokt_size_report.py``.
"""

from __future__ import annotations

import json
import os
import shlex
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

SCRIPT_PATH = Path(__file__).resolve().parent / "rokt-size-report.sh"

# Synthetic APK payload sizes above rokt-size-report.sh's plausibility floors.
FLAVOR_DEX_BYTES = {
    "baseline": 800 * 1024,
    "compose": 900 * 1024,
    "kit": 1900 * 1024,
    "sdkplus": 3000 * 1024,
}


def _write_executable(path: Path, content: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o755)
    with os.fdopen(fd, "w", encoding="utf-8") as handle:
        handle.write(content)


def _can_exec_in(directory: Path) -> bool:
    probe = directory / ".exec-probe.sh"
    _write_executable(probe, "#!/usr/bin/env bash\nexit 0\n")
    try:
        subprocess.run([str(probe)], check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        return True
    except OSError:
        return False
    finally:
        probe.unlink(missing_ok=True)


class RoktSizeReportTest(unittest.TestCase):
    def _create_fixture(
        self,
        tmp_dir: Path,
        *,
        compose_build_gradle: str,
        fail_compose_publish: bool,
        fail_exclude_compose_task: bool = False,
    ) -> tuple[Path, Path]:
        repo_root = tmp_dir / "repo"
        repo_root.mkdir()
        subprocess.run(["git", "init", "-q", str(repo_root)], check=True)
        subprocess.run(
            ["git", "-C", str(repo_root), "config", "user.email", "test@example.com"],
            check=True,
        )
        subprocess.run(
            ["git", "-C", str(repo_root), "config", "user.name", "Test"],
            check=True,
        )

        compose_gradle = repo_root / "android-compose" / "build.gradle"
        compose_gradle.parent.mkdir(parents=True, exist_ok=True)
        compose_gradle.write_text(compose_build_gradle, encoding="utf-8")
        subprocess.run(["git", "-C", str(repo_root), "add", "."], check=True)
        subprocess.run(
            ["git", "-C", str(repo_root), "commit", "-q", "--no-verify", "--no-gpg-sign", "-m", "fixture"],
            check=True,
        )

        calls_log = tmp_dir / "gradle-calls.log"
        quoted_calls_log = shlex.quote(str(calls_log))
        root_gradlew = f"""#!/usr/bin/env bash
set -euo pipefail
printf 'root: %s\\n' "$*" >> {quoted_calls_log}
has_exclude_compose=false
has_batch_publish=false
has_compose_publish=false
has_legacy_compose_publish=false
has_size_report_prop=false
prev=""
for arg in "$@"; do
    if [[ "${{prev}}" == "-x" ]]; then
        if [[ "${{arg}}" == ":android-compose:publishMavenPublicationToMavenLocal" ]]; then
            has_exclude_compose=true
        fi
        prev=""
        continue
    fi
    case "${{arg}}" in
    -x)
        prev="-x"
        ;;
    -Psize.report=true)
        has_size_report_prop=true
        ;;
    :android-compose:publishMavenPublicationToMavenLocal)
        has_compose_publish=true
        ;;
    :android-compose:publishSizeReportPublicationToMavenLocal)
        has_legacy_compose_publish=true
        ;;
    publishMavenPublicationToMavenLocal)
        has_batch_publish=true
        ;;
    esac
done
if [[ {str(fail_exclude_compose_task).lower()} == true && ${{has_exclude_compose}} == true ]]; then
    echo "Task ':android-compose:publishMavenPublicationToMavenLocal' not found in project ':android-compose'." >&2
    exit 1
fi
if [[ ${{has_legacy_compose_publish}} == true && ${{has_size_report_prop}} == false ]]; then
    echo "Task ':android-compose:publishSizeReportPublicationToMavenLocal' requires -Psize.report=true." >&2
    exit 1
fi
if [[ ${{has_batch_publish}} == true && ${{has_exclude_compose}} == false && {str(fail_exclude_compose_task).lower()} == false ]]; then
    echo "Execution failed for task ':android-compose:validatePomForMavenPublication'." >&2
    exit 1
fi
if [[ ${{has_compose_publish}} == true && {str(fail_compose_publish).lower()} == true ]]; then
    echo "Execution failed for task ':android-compose:validatePomForMavenPublication'." >&2
    exit 1
fi
exit 0
"""
        _write_executable(repo_root / "gradlew", root_gradlew)

        apk_writer = tmp_dir / "write_fake_apk.py"
        apk_writer.write_text(
            f"""import json, sys, zipfile
from pathlib import Path
sizes = {FLAVOR_DEX_BYTES!r}
repo_root = Path(sys.argv[1])
for task in sys.argv[2:]:
    if task.startswith("assemble") and task.endswith("Release"):
        flavor = task[len("assemble"):-len("Release")].lower()
        if flavor in sizes:
            release_dir = repo_root / "size-report-rokt" / "build" / "outputs" / "apk" / flavor / "release"
            release_dir.mkdir(parents=True, exist_ok=True)
            apk_name = f"size-report-rokt-{{flavor}}-release-unsigned.apk"
            with zipfile.ZipFile(release_dir / apk_name, "w", compression=zipfile.ZIP_STORED) as archive:
                archive.writestr("classes.dex", b"\\x00" * sizes[flavor])
            (release_dir / "output-metadata.json").write_text(
                json.dumps({{"elements": [{{"outputFile": apk_name}}]}}),
                encoding="utf-8",
            )
""",
            encoding="utf-8",
        )

        quoted_python = shlex.quote(sys.executable)
        quoted_writer = shlex.quote(str(apk_writer))
        quoted_repo_root = shlex.quote(str(repo_root))
        fixture_gradlew = f"""#!/usr/bin/env bash
set -euo pipefail
printf 'fixture: %s\\n' "$*" >> {quoted_calls_log}
{quoted_python} {quoted_writer} {quoted_repo_root} "$@"
exit 0
"""
        _write_executable(repo_root / "size-report-rokt" / "gradlew", fixture_gradlew)

        return repo_root, calls_log

    def _run_report(self, tmp_dir: Path, repo_root: Path) -> subprocess.CompletedProcess[str]:
        env = os.environ.copy()
        if not _can_exec_in(tmp_dir):
            bash_env = tmp_dir / "bash-env.sh"
            bash_env.write_text('./gradlew() { bash ./gradlew "$@"; }\n', encoding="utf-8")
            env["BASH_ENV"] = str(bash_env)
        return subprocess.run(
            ["bash", str(SCRIPT_PATH), str(repo_root)],
            capture_output=True,
            text=True,
            env=env,
        )

    def test_compose_publish_failure_skips_only_compose(self) -> None:
        with tempfile.TemporaryDirectory() as raw_tmp:
            tmp_dir = Path(raw_tmp)
            repo_root, calls_log = self._create_fixture(
                tmp_dir,
                compose_build_gradle="apply plugin: 'mparticle.android.library.publish'\n",
                fail_compose_publish=True,
            )

            result = self._run_report(tmp_dir, repo_root)

            self.assertEqual(result.returncode, 0, msg=result.stderr)
            payload = json.loads(result.stdout)
            self.assertIn("baseline_install_bytes", payload)
            self.assertIn("kit_install_bytes", payload)
            self.assertIn("sdkplus_install_bytes", payload)
            self.assertNotIn("compose_install_bytes", payload)
            self.assertIn(
                "WARNING: failed to publish :android-compose to mavenLocal; skipping compose flavor.",
                result.stderr,
            )

            calls = calls_log.read_text(encoding="utf-8").splitlines()
            self.assertTrue(
                any(
                    c.startswith("root: publishMavenPublicationToMavenLocal ")
                    and "-x :android-compose:publishMavenPublicationToMavenLocal" in c
                    for c in calls
                ),
                msg=calls,
            )
            self.assertTrue(
                any(
                    c.startswith("root: :android-compose:publishMavenPublicationToMavenLocal ")
                    for c in calls
                ),
                msg=calls,
            )
            self.assertFalse(
                any("assembleComposeRelease" in c for c in calls),
                msg=calls,
            )

    def test_compose_publish_success_measures_compose_separately(self) -> None:
        with tempfile.TemporaryDirectory() as raw_tmp:
            tmp_dir = Path(raw_tmp)
            repo_root, calls_log = self._create_fixture(
                tmp_dir,
                compose_build_gradle="apply plugin: 'mparticle.android.library.publish'\n",
                fail_compose_publish=False,
            )

            result = self._run_report(tmp_dir, repo_root)

            self.assertEqual(result.returncode, 0, msg=result.stderr)
            payload = json.loads(result.stdout)
            self.assertIn("baseline_install_bytes", payload)
            self.assertIn("compose_install_bytes", payload)
            self.assertIn("kit_install_bytes", payload)
            self.assertIn("sdkplus_install_bytes", payload)

            calls = calls_log.read_text(encoding="utf-8").splitlines()
            self.assertTrue(
                any(
                    c.startswith("root: :android-compose:publishMavenPublicationToMavenLocal ")
                    for c in calls
                ),
                msg=calls,
            )
            self.assertTrue(
                any("assembleComposeRelease" in c for c in calls),
                msg=calls,
            )

    def test_legacy_size_report_compose_does_not_exclude_maven_publish_task(self) -> None:
        with tempfile.TemporaryDirectory() as raw_tmp:
            tmp_dir = Path(raw_tmp)
            repo_root, calls_log = self._create_fixture(
                tmp_dir,
                compose_build_gradle="publishing { publications { sizeReport(MavenPublication) {} } }\n",
                fail_compose_publish=False,
                fail_exclude_compose_task=True,
            )

            result = self._run_report(tmp_dir, repo_root)

            self.assertEqual(result.returncode, 0, msg=result.stderr)
            payload = json.loads(result.stdout)
            self.assertIn("baseline_install_bytes", payload)
            self.assertIn("compose_install_bytes", payload)
            self.assertIn("kit_install_bytes", payload)
            self.assertIn("sdkplus_install_bytes", payload)

            calls = calls_log.read_text(encoding="utf-8").splitlines()
            self.assertTrue(
                any(
                    "-Psize.report=true" in c
                    and ":android-compose:publishSizeReportPublicationToMavenLocal" in c
                    for c in calls
                ),
                msg=calls,
            )


if __name__ == "__main__":
    unittest.main()
