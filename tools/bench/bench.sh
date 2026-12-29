#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
RUNNER_PY="$SCRIPT_DIR/run_benchmark.py"

DEFAULT_TARGETS=(vanilla fr fr_vopt ct_fr_vopt_hn starcore_full_zink sso_bc)
DEFAULT_HEAP_MIN="8g"
DEFAULT_HEAP_MAX="8g"
DEFAULT_MISSION="sb_modded_std"
DEFAULT_RES="1920x1080"
DEFAULT_WARMUP_SEC="30"
DEFAULT_MEASURE_SEC="275"
DEFAULT_BATTLE_SIZE="1000"
DEFAULT_EXCLUDE_MODS=(moci_shippack moci_mechlib moci_filmshield)
DEFAULT_EXCLUDE_REASON="FastRender 渲染线程分离未桥接 ARBVertexArrayObject，启用 Moci 机甲包时会在战斗中因 Moci_MeleeHitEffects 抛出 No OpenGL context 崩溃（原版与 SSOptimizer 正常）；为保证 6 组阵容均能完赛统一排除"

show_usage() {
  cat <<'EOF'

SSOptimizer Linux 基准测试一键工具 (bench.sh)

用法:
  ./bench.sh <子命令> [覆盖参数...]

子命令:
  install   隔离克隆游戏，安装全部竞品/SSO/扩展模组/SectorBench 并执行离线预处理
  doctor    一键预检系统硬件、宿主干扰、Java 25+ 与前置文件完整性
  smoke     对选中目标依次执行快速启动冒烟自检
  verify    依次执行 doctor + smoke
  run       一键全量跑分（自动开启 --resume 断点续跑，输出到 results/bench_<时间戳>）
  all       依次执行 install -> doctor -> smoke -> run
  chart     从已有跑分目录生成单设备报告或双设备海报，不启动游戏
  help      显示本帮助信息

默认测试参数:
  目标:     vanilla fr fr_vopt ct_fr_vopt_hn starcore_full_zink sso_bc
  堆内存:   -Xms8g -Xmx8g
  战役:     sb_modded_std (1000 DP, 1920x1080, 预热 30s + 采样 275s)
  基准目录: 环境变量 SSO_BENCH_DIR 或 <脚本目录>/bench_game

常用示例:
  ./bench.sh install --source-game /path/to/starsector --download-missing
  ./bench.sh verify
  ./bench.sh chart --report-dir ./results/desktop
  ./bench.sh chart --laptop-dir ./results/laptop --desktop-dir ./results/desktop
  ./bench.sh run
  ./bench.sh run --targets vanilla sso sso_bc --out-dir ./results/custom
  ./bench.sh all --source-game /path/to/starsector --download-missing

EOF
}

check_ide_environment() {
  local warn_msg=""
  if compgen -v ANTIGRAVITY_ >/dev/null; then
    warn_msg="检测到环境变量包含 ANTIGRAVITY_*"
  elif [ -r /proc/self/cgroup ] && grep -qiE 'antigravity|vscode|code|cursor' /proc/self/cgroup; then
    warn_msg="检测到当前进程运行在编辑器或 IDE 的 cgroup 中"
  fi
  if [ -n "$warn_msg" ]; then
    echo "[WARN] $warn_msg，建议切换到独立系统终端运行以减少后台负载对帧率的影响。" >&2
  fi
}

find_python3() {
  for cand in python3 python; do
    if command -v "$cand" >/dev/null 2>&1; then
      if "$cand" -c 'import sys; raise SystemExit(0 if sys.version_info >= (3, 9) else 1)' >/dev/null 2>&1; then
        echo "$cand"
        return 0
      fi
    fi
  done
  echo "[ERROR] 未检测到 Python 3.9+，请先安装 python3 后重试。" >&2
  exit 1
}

has_arg() {
  local target="$1"
  shift
  for item in "$@"; do
    if [ "$item" = "$target" ] || [[ "$item" == "$target="* ]]; then
      return 0
    fi
  done
  return 1
}

COMMON_ARGS=()
build_common_args() {
  COMMON_ARGS=()
  if ! has_arg "--bench-dir" "$@"; then
    local bench_dir="${SSO_BENCH_DIR:-$SCRIPT_DIR/bench_game}"
    COMMON_ARGS+=(--bench-dir "$bench_dir")
  fi
  if ! has_arg "--packages-dir" "$@"; then
    if [ -d "$SCRIPT_DIR/packages" ]; then
      COMMON_ARGS+=(--packages-dir "$SCRIPT_DIR/packages")
    fi
  fi
  if ! has_arg "--mission" "$@"; then
    COMMON_ARGS+=(--mission "$DEFAULT_MISSION")
  fi
  if ! has_arg "--heap-min" "$@"; then
    COMMON_ARGS+=(--heap-min "$DEFAULT_HEAP_MIN")
  fi
  if ! has_arg "--heap-max" "$@"; then
    COMMON_ARGS+=(--heap-max "$DEFAULT_HEAP_MAX")
  fi
  if ! has_arg "--res" "$@"; then
    COMMON_ARGS+=(--res "$DEFAULT_RES")
  fi
  if ! has_arg "--exclude-mods" "$@" && [ "${#DEFAULT_EXCLUDE_MODS[@]}" -gt 0 ]; then
    COMMON_ARGS+=(--exclude-mods "${DEFAULT_EXCLUDE_MODS[@]}")
    if ! has_arg "--exclude-reason" "$@" && [ -n "$DEFAULT_EXCLUDE_REASON" ]; then
      COMMON_ARGS+=(--exclude-reason "$DEFAULT_EXCLUDE_REASON")
    fi
  fi
}

run_install() {
  build_common_args "$@"
  local args=("${COMMON_ARGS[@]}" --setup-only)
  if ! has_arg "--battle-size" "$@"; then
    args+=(--battle-size "$DEFAULT_BATTLE_SIZE")
  fi
  args+=("$@")
  "$PYTHON_BIN" "$RUNNER_PY" "${args[@]}"
}

run_doctor() {
  build_common_args "$@"
  local args=("${COMMON_ARGS[@]}" --doctor)
  if ! has_arg "--targets" "$@"; then
    args+=(--targets "${DEFAULT_TARGETS[@]}")
  fi
  args+=("$@")
  "$PYTHON_BIN" "$RUNNER_PY" "${args[@]}"
}

run_smoke() {
  build_common_args "$@"
  local args=("${COMMON_ARGS[@]}" --smoke)
  if ! has_arg "--targets" "$@"; then
    args+=(--targets "${DEFAULT_TARGETS[@]}")
  fi
  args+=("$@")
  "$PYTHON_BIN" "$RUNNER_PY" "${args[@]}"
}

run_full_bench() {
  build_common_args "$@"
  local args=("${COMMON_ARGS[@]}" --skip-setup --resume)
  if ! has_arg "--targets" "$@"; then
    args+=(--targets "${DEFAULT_TARGETS[@]}")
  fi
  if ! has_arg "--warmup-sec" "$@"; then
    args+=(--warmup-sec "$DEFAULT_WARMUP_SEC")
  fi
  if ! has_arg "--measure-sec" "$@"; then
    args+=(--measure-sec "$DEFAULT_MEASURE_SEC")
  fi
  if ! has_arg "--out-dir" "$@"; then
    local stamp
    stamp="$(date +%Y%m%d_%H%M%S)"
    args+=(--out-dir "$SCRIPT_DIR/results/bench_$stamp")
  fi
  args+=("$@")
  "$PYTHON_BIN" "$RUNNER_PY" "${args[@]}"
}

CMD="${1:-help}"
if [ "$#" -gt 0 ]; then
  shift
fi

case "$CMD" in
  help|-h|--help)
    show_usage
    exit 0
    ;;
esac

if [ ! -f "$RUNNER_PY" ]; then
  echo "[ERROR] 未找到核心脚本: $RUNNER_PY" >&2
  exit 1
fi

PYTHON_BIN="$(find_python3)"

case "$CMD" in
  chart)
    exec "$PYTHON_BIN" "$SCRIPT_DIR/render_benchmark_chart.py" "$@"
    ;;
  install)
    run_install "$@"
    ;;
  doctor)
    run_doctor "$@"
    ;;
  smoke)
    check_ide_environment
    run_smoke "$@"
    ;;
  verify)
    run_doctor "$@"
    check_ide_environment
    run_smoke "$@"
    ;;
  run)
    check_ide_environment
    run_full_bench "$@"
    ;;
  all)
    run_install "$@"
    run_doctor "$@"
    check_ide_environment
    run_smoke "$@"
    run_full_bench "$@"
    ;;
  *)
    echo "[ERROR] 未知子命令: $CMD" >&2
    show_usage
    exit 2
    ;;
esac
