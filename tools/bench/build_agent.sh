#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd -P)
BUILD_DIR="$SCRIPT_DIR/build"
CLASSES_DIR="$BUILD_DIR/classes"
OUT_JAR="$BUILD_DIR/bench-agent.jar"

ASM_JAR="${ASM_JAR:-}"
if [[ -z "$ASM_JAR" || ! -f "$ASM_JAR" ]]; then
    search_roots=()
    [[ -n "${GRADLE_USER_HOME:-}" && -d "$GRADLE_USER_HOME" ]] && search_roots+=("$GRADLE_USER_HOME")
    [[ -d "$HOME/.gradle" ]] && search_roots+=("$HOME/.gradle")
    if ((${#search_roots[@]} > 0)); then
        ASM_JAR=$(find "${search_roots[@]}" -name 'asm-9.*.jar' ! -name '*-sources.jar' ! -name '*-javadoc.jar' 2>/dev/null | sort -V | tail -n 1 || true)
    fi
fi

if [[ -z "$ASM_JAR" || ! -f "$ASM_JAR" ]]; then
    echo "未找到 asm-9.x.jar，请通过 ASM_JAR 或 GRADLE_USER_HOME 指定路径" >&2
    exit 1
fi

mkdir -p "$CLASSES_DIR"
find "$CLASSES_DIR" -mindepth 1 -delete

# 解包 ASM 字节码进 agent jar，避免依赖原版类路径
(cd "$CLASSES_DIR" && jar xf "$ASM_JAR" org/objectweb/asm)

javac --release 17 -cp "$ASM_JAR" -d "$CLASSES_DIR" \
    "$SCRIPT_DIR/agent/src/ssobench/BenchCollector.java" \
    "$SCRIPT_DIR/agent/src/ssobench/BenchAgent.java"

cat > "$BUILD_DIR/MANIFEST.MF" <<'EOF'
Manifest-Version: 1.0
Premain-Class: ssobench.BenchAgent
EOF

jar cfm "$OUT_JAR" "$BUILD_DIR/MANIFEST.MF" -C "$CLASSES_DIR" .
echo "Built: $OUT_JAR (ASM: $ASM_JAR)"
