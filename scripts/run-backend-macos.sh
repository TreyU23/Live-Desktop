#!/bin/bash
# Development run: Spring Boot backend on 127.0.0.1:4317 using the macOS bridge built by build-macos.sh.
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
export LIVE_DESKTOP_ROOT="$root"
export LIVE_DESKTOP_BRIDGE_SECRET="${LIVE_DESKTOP_BRIDGE_SECRET:-$(uuidgen)}"
export DATA_DIR="${DATA_DIR:-$HOME/Library/Application Support/Live Desktop/data}"
export WORKSPACE_ROOT="${WORKSPACE_ROOT:-$HOME/Library/Application Support/Live Desktop/Workspace}"
mkdir -p "$DATA_DIR" "$WORKSPACE_ROOT"
cd "$root/backend"
exec "$root/mvnw" -q spring-boot:run
