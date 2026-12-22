#!/usr/bin/env bash
# Runs what the "Build pro APK" workflow runs on GitHub, so a broken build is found before pushing.
#
# Usage:  android/tools/preflight.sh
# Cloud sessions: run android/tools/cloud-setup.sh once, then "source <workdir>/env.sh" first.
#
# Without the release signing variables the APK is signed with the debug key. That is fine for a
# check; only GitHub builds the APK the phone installs.
set -euo pipefail
cd "$(dirname "$0")/.."

# The setup leaves extra options (tool versions, offline mode) in GRADLE_FLAGS. Offline mode is
# dropped here: the saved library cache lacks a file that lint needs, so it has to be allowed to
# download what is missing (seen 2026-12-22: org.ow2.asm:asm:9.9).
FLAGS="${GRADLE_FLAGS:-}"
FLAGS="${FLAGS//--offline/}"
run() { ./gradlew $FLAGS --no-configuration-cache "$@"; }

echo "== 1/3 Unit tests"
run :core-asr:testDebugUnitTest :feature-dictation:testDebugUnitTest :app:testFossDebugUnitTest
echo "== 2/3 Lint"
run lintFossRelease
echo "== 3/3 Release APK"
run assembleFossRelease
echo "All three release build steps passed."
