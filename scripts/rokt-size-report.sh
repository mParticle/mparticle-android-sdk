#!/usr/bin/env bash
# Measures what the Rokt SDK+ umbrella (com.rokt:rokt-sdk-plus -- Core SDK + Rokt kit + Rokt
# SDK + payment extension) adds to a minified release APK, alongside the Core SDK on its own.
#
# The umbrella can only be measured against published artifacts: the kit plugin wires kits to
# module coordinates rather than projects, and the Rokt SDK needs a newer AGP than the shared
# build. So this publishes the chain to mavenLocal, then builds the standalone size-report-rokt
# fixture (own wrapper/AGP) against it.
#
# Prints one line of JSON on stdout; everything else goes to stderr.
#
# Usage: rokt-size-report.sh [repo-root] [--skip-build]
set -euo pipefail

SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" &>/dev/null && pwd)"

ACTIVE_FLAVORS=(baseline kit sdkplus)
HAS_COMPOSE=false
SKIP_BUILD=false
REPO_ROOT_ARG=""

for arg in "$@"; do
    case "${arg}" in
    --skip-build) SKIP_BUILD=true ;;
    -*)
        echo "Unknown option: ${arg}" >&2
        exit 1
        ;;
    *) REPO_ROOT_ARG="${arg}" ;;
    esac
done

REPO_ROOT="$(cd -- "${REPO_ROOT_ARG:-${SCRIPT_DIR}/..}" &>/dev/null && pwd)"

log() { echo "$*" >&2; }

# Base and head are published to the same mavenLocal, so they must not share a version: with an
# identical coordinate Gradle is free to serve the artifact it already resolved and both sides
# would report the same numbers. A per-checkout version makes that impossible.
publish_version() {
    local sha
    sha="$(git -C "${REPO_ROOT}" rev-parse --short HEAD)"
    echo "0.0.0-size-${sha}"
}

build() {
    local version sha
    version="$(publish_version)"
    sha="${MP_GIT_SHA:-$(git -C "${REPO_ROOT}" rev-parse HEAD)}"

    # cd, never `-p`: android-core's build.gradle shells out to `git rev-parse` via
    # String.execute(), which inherits the *process* working directory. Run from anywhere
    # without a .git and it silently falls through to MP_GIT_SHA, which NPEs when unset.
    cd "${REPO_ROOT}"
    export MP_GIT_SHA="${sha}"

    local compose_gradle="${REPO_ROOT}/android-compose/build.gradle"
    local compose_uses_maven_publish=false
    if [[ -f ${compose_gradle} ]] && grep -Eq "^[[:space:]]*(apply[[:space:]]+plugin:|id)[[:space:]]+['\"]mparticle\.android\.library\.publish['\"]" "${compose_gradle}"; then
        compose_uses_maven_publish=true
    fi

    local publish_args=(publishMavenPublicationToMavenLocal)
    if [[ ${compose_uses_maven_publish} == true ]]; then
        publish_args+=(-x :android-compose:publishMavenPublicationToMavenLocal)
    fi

    log "Publishing com.mparticle:*:${version} to mavenLocal..."
    ./gradlew "${publish_args[@]}" -PVERSION="${version}" --no-daemon --quiet >&2

    if [[ ${compose_uses_maven_publish} == true ]]; then
        log "Publishing com.mparticle:android-compose:${version} to mavenLocal..."
        if ./gradlew :android-compose:publishMavenPublicationToMavenLocal \
            -PVERSION="${version}" --no-daemon --quiet >&2; then
            HAS_COMPOSE=true
        else
            log "WARNING: failed to publish :android-compose to mavenLocal; skipping compose flavor."
            HAS_COMPOSE=false
        fi
    elif [[ -f ${compose_gradle} ]] && grep -q 'sizeReport(MavenPublication)' "${compose_gradle}"; then
        log "Publishing com.mparticle:android-compose:${version} to mavenLocal (size-report)..."
        if ./gradlew -Psize.report=true \
            :android-compose:publishSizeReportPublicationToMavenLocal \
            -PVERSION="${version}" --no-daemon --quiet >&2; then
            HAS_COMPOSE=true
        else
            log "WARNING: failed to publish :android-compose to mavenLocal; skipping compose flavor."
            HAS_COMPOSE=false
        fi
    else
        log "Skipping compose flavor: :android-compose does not publish to mavenLocal in ${REPO_ROOT}."
        HAS_COMPOSE=false
    fi

    log "Publishing com.mparticle:android-rokt-kit:${version} to mavenLocal..."
    # settings-kits.gradle renames the project paths, hence :kits:android-rokt:rokt.
    ./gradlew -c settings-kits.gradle \
        :kits:android-rokt:rokt:publishMavenPublicationToMavenLocal \
        -PVERSION="${version}" \
        -Pmparticle.kit.mparticleFromMavenLocalOnly=true --no-daemon --quiet >&2

    log "Publishing com.rokt:rokt-sdk-plus:${version} to mavenLocal..."
    ./gradlew -c settings-rokt-sdk-plus.gradle \
        :rokt-sdk-plus:publishMavenPublicationToMavenLocal \
        -PVERSION="${version}" --no-daemon --quiet >&2

    ACTIVE_FLAVORS=(baseline kit sdkplus)
    log "Assembling size-report-rokt fixture (${ACTIVE_FLAVORS[*]})..."
    (
        cd "${REPO_ROOT}/size-report-rokt"
        ./gradlew assembleBaselineRelease assembleKitRelease assembleSdkplusRelease \
            -PmparticleVersion="${version}" --no-daemon --quiet
    ) >&2

    if [[ ${HAS_COMPOSE} == true ]]; then
        log "Assembling size-report-rokt fixture (compose)..."
        if (
            cd "${REPO_ROOT}/size-report-rokt"
            ./gradlew assembleComposeRelease -PmparticleVersion="${version}" --no-daemon --quiet
        ) >&2; then
            ACTIVE_FLAVORS=(baseline compose kit sdkplus)
        else
            log "WARNING: assembleComposeRelease failed; skipping compose flavor."
            HAS_COMPOSE=false
        fi
    fi
}

# AGP writes output-metadata.json beside the APK. Reading it instead of globbing survives the
# `-unsigned` suffix this build produces, and any future rename.
apk_path() {
    local flavor="$1"
    local dir="${REPO_ROOT}/size-report-rokt/build/outputs/apk/${flavor}/release"
    local metadata="${dir}/output-metadata.json"
    if [[ ! -f ${metadata} ]]; then
        log "ERROR: no output-metadata.json for flavor '${flavor}' at ${dir}"
        return 1
    fi
    local file_name
    file_name="$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["elements"][0]["outputFile"])' "${metadata}")"
    echo "${dir}/${file_name}"
}

install_bytes() { wc -c <"$1" | tr -d ' '; }

# unzip -v columns: Length Method Size Cmpr ... Name. $3 is the compressed size, the closest
# portable proxy for what a user downloads.
# The trailing totals line also starts with a number, but its $3 is the compression
# percentage ("47%"), which awk would coerce to 47 and add to the sum.
download_bytes() {
    unzip -v "$1" | awk '$1 ~ /^[0-9]+$/ && $3 ~ /^[0-9]+$/ { s += $3 } END { print s + 0 }'
}

# unzip -l columns: Length Date Time Name. Uncompressed dex bytes = the code-only impact.
dex_bytes() { unzip -l "$1" | awk '$4 ~ /\.dex$/ { s += $1 } END { print s + 0 }'; }

# A fixture that silently stops linking the kit or the payment extension still produces a
# perfectly valid APK, and the report would present that as a large size *saving*. Fail closed
# instead: the workflow leaves the JSON empty and the comment reads "not measured".
# Floors are set well below the figures actually observed (baseline 1.24 MB, kit +2.09 MB,
# payment extension +5.46 MB), so they catch a collapse rather than tracking normal drift.
MIN_BASELINE_BYTES=$((768 * 1024))
MIN_COMPOSE_OVER_BASELINE_BYTES=$((64 * 1024))
MIN_KIT_OVER_BASELINE_BYTES=$((1024 * 1024))
MIN_SDKPLUS_OVER_KIT_BYTES=$((1024 * 1024))

assert_plausible() {
    local baseline="$1" kit="$2" sdkplus="$3"
    local ok=true

    # The baseline is a Compose + Material3 reference app. If R8 shrinks Compose out of it --
    # because the reference screen stopped being reachable -- the baseline collapses towards an
    # empty APK and every delta silently reverts to charging the kit for Compose.
    if ((baseline < MIN_BASELINE_BYTES)); then
        log "IMPLAUSIBLE: baseline APK is ${baseline} bytes, expected at least ${MIN_BASELINE_BYTES}."
        log "  R8 has probably shrunk Compose out of the reference app -- check that"
        log "  ReferenceAppActivity is still declared in the manifest and still renders."
        ok=false
    fi
    if ((kit - baseline < MIN_KIT_OVER_BASELINE_BYTES)); then
        log "IMPLAUSIBLE: Core + Rokt kit adds $((kit - baseline)) bytes, expected at least ${MIN_KIT_OVER_BASELINE_BYTES}."
        log "  R8 has probably stripped it -- check that the fixture still calls MParticleRokt."
        ok=false
    fi
    if ((sdkplus - kit < MIN_SDKPLUS_OVER_KIT_BYTES)); then
        log "IMPLAUSIBLE: the payment extension adds $((sdkplus - kit)) bytes, expected at least ${MIN_SDKPLUS_OVER_KIT_BYTES}."
        log "  Check the -keep rule for com.rokt.payment.extension.** in proguard-rules.pro."
        ok=false
    fi

    [[ ${ok} == true ]]
}

main() {
    if [[ ${SKIP_BUILD} == true ]]; then
        if [[ -f "${REPO_ROOT}/size-report-rokt/build/outputs/apk/compose/release/output-metadata.json" ]]; then
            ACTIVE_FLAVORS=(baseline compose kit sdkplus)
        fi
    else
        build
    fi

    local install_baseline=0 download_baseline=0 dex_baseline=0
    local install_compose=0 download_compose=0 dex_compose=0
    local install_kit=0 download_kit=0 dex_kit=0
    local install_sdkplus=0 download_sdkplus=0 dex_sdkplus=0
    local include_compose=false

    local flavor apk install download dex
    for flavor in baseline kit sdkplus; do
        apk="$(apk_path "${flavor}")"
        install="$(install_bytes "${apk}")"
        download="$(download_bytes "${apk}")"
        dex="$(dex_bytes "${apk}")"
        case "${flavor}" in
        baseline)
            install_baseline="${install}"
            download_baseline="${download}"
            dex_baseline="${dex}"
            ;;
        kit)
            install_kit="${install}"
            download_kit="${download}"
            dex_kit="${dex}"
            ;;
        sdkplus)
            install_sdkplus="${install}"
            download_sdkplus="${download}"
            dex_sdkplus="${dex}"
            ;;
        *)
            log "Unknown flavor: ${flavor}"
            return 1
            ;;
        esac
        log "${flavor}: ${install} bytes installed"
    done

    if [[ " ${ACTIVE_FLAVORS[*]} " == *" compose "* ]]; then
        local compose_metrics="" compose_rc=0
        set +e
        compose_metrics="$(
            set -euo pipefail
            c_apk="$(apk_path compose)"
            [[ -f ${c_apk} ]]
            c_install="$(install_bytes "${c_apk}")"
            c_download="$(download_bytes "${c_apk}")"
            c_dex="$(dex_bytes "${c_apk}")"
            printf '%s %s %s\n' "${c_install}" "${c_download}" "${c_dex}"
        )"
        compose_rc=$?
        set -e

        if ((compose_rc == 0)); then
            read -r install_compose download_compose dex_compose <<<"${compose_metrics}"
            log "compose: ${install_compose} bytes installed"
            if ((install_compose - install_baseline < MIN_COMPOSE_OVER_BASELINE_BYTES)); then
                log "IMPLAUSIBLE: Core + Compose adds $((install_compose - install_baseline)) bytes, expected at least ${MIN_COMPOSE_OVER_BASELINE_BYTES}."
                log "  R8 has probably stripped it -- check that the compose fixture still starts MParticle."
                log "WARNING: dropping compose flavor from report; emitting baseline, kit, and sdkplus."
                ACTIVE_FLAVORS=(baseline kit sdkplus)
            else
                include_compose=true
            fi
        else
            log "WARNING: failed to measure compose APK; dropping compose flavor."
            ACTIVE_FLAVORS=(baseline kit sdkplus)
        fi
    fi

    # Before emitting, not after: a failure here must leave stdout empty so the report
    # reads "not measured" instead of showing a fabricated saving.
    assert_plausible "${install_baseline}" "${install_kit}" "${install_sdkplus}"

    local json="{"
    json+="\"baseline_install_bytes\":${install_baseline},\"baseline_download_bytes\":${download_baseline},\"baseline_dex_bytes\":${dex_baseline}"
    if [[ ${include_compose} == true ]]; then
        json+=",\"compose_install_bytes\":${install_compose},\"compose_download_bytes\":${download_compose},\"compose_dex_bytes\":${dex_compose}"
    fi
    json+=",\"kit_install_bytes\":${install_kit},\"kit_download_bytes\":${download_kit},\"kit_dex_bytes\":${dex_kit}"
    json+=",\"sdkplus_install_bytes\":${install_sdkplus},\"sdkplus_download_bytes\":${download_sdkplus},\"sdkplus_dex_bytes\":${dex_sdkplus}"
    echo "${json}}"
}

main
