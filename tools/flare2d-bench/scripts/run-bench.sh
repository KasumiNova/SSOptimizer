#!/usr/bin/env bash
set -euo pipefail
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
JAVA_BIN="${JAVA_BIN:-java}"
exec "$JAVA_BIN" -Xmx1024m --enable-native-access=ALL-UNNAMED -cp "$SCRIPT_DIR/lib/*" github.kasuminova.flare2d.bench.BenchMain "$@"
