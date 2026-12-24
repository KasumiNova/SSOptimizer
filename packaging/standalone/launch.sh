#!/usr/bin/env bash
set -euo pipefail
home=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd -P)
parent=$(dirname -- "$home")
verb=launch
game=${SSOPTIMIZER_GAME_DIR:-}
no_sso=0
direct=0

usage() {
    printf '%s\n' '用法：launch.sh [launch|prepare|config] [--game <游戏目录>] [--no-sso] [--direct] [-- 游戏参数...]'
}

case ${1:-} in
    launch|prepare|config) verb=$1; shift ;;
esac

while (($#)); do
    case $1 in
        --game) (($# >= 2)) || { usage >&2; exit 2; }; game=$2; shift 2 ;;
        --no-sso) no_sso=1; shift ;;
        --direct) direct=1; shift ;;
        --) [[ $verb == launch ]] || { usage >&2; exit 2; }; shift; break ;;
        -h|--help) usage; exit 0 ;;
        *) usage >&2; exit 2 ;;
    esac
done

if [[ -z $game ]]; then
    if [[ -f $parent/starsector-core/data/config/settings.json || -f $parent/data/config/settings.json ]]; then
        game=$parent
    elif [[ ! -s $home/work/game-dir.txt ]]; then
        usage >&2
        exit 2
    fi
fi

if [[ -n $game ]]; then
    [[ -d $game ]] || { printf '游戏目录不存在：%s\n' "$game" >&2; exit 1; }
    game=$(realpath -- "$game")
fi

if [[ -x $home/runtime/bin/java ]]; then
    java="$home/runtime/bin/java"
elif [[ -n ${JAVA_HOME:-} ]]; then
    java="$JAVA_HOME/bin/java"
else
    java=java
fi

args=("$verb" --home "$home")
if [[ -n $game ]]; then args+=(--game "$game"); fi
if ((no_sso)); then args+=(--no-sso); fi
if ((direct)); then args+=(--direct); fi
if (($#)); then args+=(-- "$@"); fi
exec "$java" -cp "$home/agent.jar" ssoptimizer.standalone.launch.Main "${args[@]}"
