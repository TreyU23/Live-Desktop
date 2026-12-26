#!/bin/bash
# Builds the macOS native helpers (Swift) and the Java backend. Requires Xcode command line tools and a JDK.
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
(cd "$root/native-macos" && swift build -c release)
"$root/mvnw" -q -f "$root/backend/pom.xml" -DskipTests package
echo "Built: native-macos/.build/release and backend/target"
