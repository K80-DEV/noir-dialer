#!/usr/bin/env bash
set -euo pipefail
cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.."

gradle="${NOIR_GRADLE:-./gradlew}"
"$gradle" :app:assembleDebug :helper:assembleDebug "$@"
"$gradle" :app:testDebugUnitTest "$@"
