#!/bin/sh
# Writes a release version into every file that carries it. Run from the repository root:
#
#   scripts/bump-version.sh <version> [patch|minor|major]
#
# The release tooling runs it, then updates CHANGELOG.md and opens the release pull request. The bump type is
# accepted for a common interface and not needed here. The SDK, its kits and the release workflows all read the
# version from VERSION (release-publish.yml publishes on a VERSION change), so VERSION is the only file it writes.
set -eu

usage() {
    echo "usage: $0 <version> [patch|minor|major], where <version> is like 1.2.3" >&2
    exit 2
}

VERSION="${1-}"
# Anything but digits and dots (a newline included) is refused before any file is touched.
case "${VERSION}" in
"" | *[!0-9.]*) usage ;;
*) ;;
esac
printf '%s' "${VERSION}" | grep -Eq '^[0-9]+\.[0-9]+\.[0-9]+$' || usage

case "${2-}" in
"" | patch | minor | major) ;;
*) usage ;;
esac

if [ ! -f VERSION ]; then
    echo "$0: run from the repository root, where VERSION is" >&2
    exit 1
fi

printf '%s\n' "${VERSION}" >VERSION
