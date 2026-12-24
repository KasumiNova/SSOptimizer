#!/usr/bin/env python3
"""
SSOptimizer 0.3.3 与社区主流优化方案自动化基准测试编排脚本。

在独立隔离的游戏基准目录中，以一致的模组集、JVM 堆/GC 参数、分辨率与
GraphicsLib 基准测试战役（gl_benchmark）依次评测最多 8 组方案：
  1. vanilla        : 原版 (Starsector 0.98a-RC8)
  2. fr             : FastRender v1.0.10
  3. fr_vopt        : FastRender v1.0.10 + VramOptimizer v1.0.51
  4. fr_vopt_hn     : FastRender + VramOptimizer + Hypernova v1.9.10
  5. starcore_only  : 星核引擎 v0.62.0 (独立)
  6. starcore_full  : 星核引擎 v0.62.0 满配整合 (StarCore + FR + VramOpt + Hypernova)
  7. sso            : SSOptimizer 0.3.3 (单一安装包，默认无损配置)
  8. sso_bc         : SSOptimizer 0.3.3 (开启后台 BC7 纹理压缩)

每组采集：
  - 离线预处理 / 后台自动烘焙耗时（如有）
  - 首次冷启动耗时、二次热启动耗时、启动期 CPU / 物理内存 (RSS) / 显存 (VRAM)
  - 战斗阶段预热后帧率 (Avg / P50 / 1% Low / 0.1% Low)、帧时间 (Avg / P95 / P99)
    与战斗期 CPU / RSS / VRAM 占用
"""

from __future__ import annotations

import argparse
import json
import os
import re
import shutil
import signal
import subprocess
import sys
import tempfile
import time
import zipfile
from datetime import datetime
from pathlib import Path
from typing import Any

REPO_ROOT = Path(__file__).resolve().parents[2]
BENCH_TOOLS_DIR = Path(__file__).resolve().parent
AGENT_JAR = BENCH_TOOLS_DIR / "build" / "bench-agent.jar"
SSO_STAGED_DIR = REPO_ROOT / "build" / "standalone" / "linux" / "obf" / "ssoptimizer"
SSO_MODS_STAGED_DIR = REPO_ROOT / "build" / "distributions" / "sso-mods"
DEFAULT_DEV_DIR = REPO_ROOT / ".dev"

ENV_BENCH_DIR = "SSO_BENCH_DIR"
ENV_SOURCE_GAME = "SSO_BENCH_SOURCE_GAME"
ENV_FR_BENCH = "SSO_BENCH_FR_DIR"
ENV_JAVA_BIN = "SSO_BENCH_JAVA"

def detect_sso_version() -> str:
    gradle_file = REPO_ROOT / "build.gradle.kts"
    if gradle_file.is_file():
        m = re.search(r'^\s*version\s*=\s*"([^"]+)"', gradle_file.read_text(encoding="utf-8"), re.M)
        if m:
            return m.group(1)
    return "0.4.1"


SSO_VERSION = detect_sso_version()

ALL_TARGETS = ["vanilla", "fr", "fr_vopt", "fr_vopt_hn", "starcore_only", "starcore_full", "sso", "sso_bc"]

TARGET_LABELS = {
    "vanilla": "原版 (Vanilla)",
    "fr": "FastRender v1.0.10",
    "fr_vopt": "FR + VramOptimizer",
    "fr_vopt_hn": "FR + VramOpt + Hypernova",
    "starcore_only": "星核引擎 v0.62.0 (独立)",
    "starcore_full": "星核引擎 v0.62.0 满配",
    "sso": f"SSOptimizer {SSO_VERSION} (默认)",
    "sso_bc": f"SSOptimizer {SSO_VERSION} (BC7)",
}

TARGET_EXTRA_MODS = {
    "vanilla": [],
    "fr": [],
    "fr_vopt": ["VramOptimizer"],
    "fr_vopt_hn": ["VramOptimizer", "hypernova_infinite_engine"],
    "starcore_only": ["galaxy_kernel"],
    "starcore_full": ["VramOptimizer", "hypernova_infinite_engine", "galaxy_kernel"],
    "sso": [],
    "sso_bc": [],
}

CLK_TCK = os.sysconf(os.sysconf_names["SC_CLK_TCK"])

COMMON_JVM_BASE_FLAGS = [
    "-Xms4g",
    "-Xmx12g",
    "-Xss4096k",
    "-XX:+UnlockDiagnosticVMOptions",
    "-XX:+UnlockExperimentalVMOptions",
    "-XX:+TieredCompilation",
    "-XX:+AlwaysPreTouch",
    "-XX:+ParallelRefProcEnabled",
    "-XX:ReservedCodeCacheSize=512m",
    "-XX:CompilerDirectivesFile=compiler_directives.txt",
    "-XX:-BytecodeVerificationLocal",
    "-XX:-BytecodeVerificationRemote",
    "-Djdk.xml.maxElementDepth=10000",
    "-Djava.library.path=native/linux",
    "-Djava.util.Arrays.useLegacyMergeSort=true",
    "--enable-preview",
    "--add-opens=java.base/sun.nio.ch=ALL-UNNAMED",
    "--add-opens=java.base/java.nio=ALL-UNNAMED",
    "--add-opens=java.base/java.nio.file=ALL-UNNAMED",
    "--add-opens=java.base/java.io=ALL-UNNAMED",
    "--add-opens=java.base/java.util=ALL-UNNAMED",
    "--add-opens=java.base/java.util.concurrent=ALL-UNNAMED",
    "--add-opens=java.base/java.util.concurrent.locks=ALL-UNNAMED",
    "--add-opens=java.base/jdk.internal.ref=ALL-UNNAMED",
    "--add-opens=java.base/java.lang.reflect=ALL-UNNAMED",
    "--add-opens=java.base/java.lang.ref=ALL-UNNAMED",
    "--add-opens=java.base/java.lang=ALL-UNNAMED",
    "--add-opens=java.base/java.text=ALL-UNNAMED",
    "--add-opens=java.desktop/java.awt.font=ALL-UNNAMED",
    "--add-opens=java.desktop/java.awt=ALL-UNNAMED",
    "--add-exports=java.base/jdk.internal.ref=ALL-UNNAMED",
    "--add-exports=java.base/jdk.internal.misc=ALL-UNNAMED",
    "--add-exports=java.base/sun.nio.ch=ALL-UNNAMED",
    "-Dcom.fs.starfarer.settings.paths.saves=../saves",
    "-Dcom.fs.starfarer.settings.paths.screenshots=../screenshots",
    "-Dcom.fs.starfarer.settings.paths.mods=../mods",
    "-Dcom.fs.starfarer.settings.paths.logs=../logs",
]

VANILLA_CLASSPATH = [
    "janino.jar",
    "commons-compiler.jar",
    "commons-compiler-jdk.jar",
    "starfarer.api.jar",
    "starfarer_obf.jar",
    "jogg-0.0.7.jar",
    "jorbis-0.0.15.jar",
    "json.jar",
    "lwjgl.jar",
    "jinput.jar",
    "log4j-1.2.9.jar",
    "lwjgl_util.jar",
    "fs.sound_obf.jar",
    "fs.common_obf.jar",
    "xstream-1.4.21.jar",
    "mxparser-1.2.2.jar",
    "xmlpull-1.1.3.1.jar",
    "txw2-3.0.2.jar",
    "jaxb-api-2.4.0-b180830.0359.jar",
    "webp-imageio-0.1.6.jar",
]

GC_FLAG_MAP = {
    "zgc": "-XX:+UseZGC",
    "shenandoah": "-XX:+UseShenandoahGC",
    "g1": "-XX:+UseG1GC",
}

DRM_SIZE_RE = re.compile(r"^\s*([0-9]+)\s*([KMG]?i?B)?\s*$", re.I)


def parse_drm_size_to_mb(raw: str) -> float:
    m = DRM_SIZE_RE.match(raw.strip())
    if not m:
        return 0.0
    val = float(m.group(1))
    unit = (m.group(2) or "B").lower()
    if unit in ("kib", "kb"):
        return val / 1024.0
    if unit in ("mib", "mb"):
        return val
    if unit in ("gib", "gb"):
        return val * 1024.0
    return val / (1024.0 * 1024.0)


def detect_primary_vram_sysfs() -> Path | None:
    best_path: Path | None = None
    best_total = 0
    for total_path in sorted(Path("/sys/class/drm").glob("card*/device/mem_info_vram_total")):
        try:
            total_bytes = int(total_path.read_text(encoding="utf-8").strip())
        except (OSError, ValueError):
            continue
        if total_bytes > best_total:
            used_path = total_path.with_name("mem_info_vram_used")
            if used_path.exists():
                best_total = total_bytes
                best_path = used_path
    return best_path


PRIMARY_VRAM_USED_SYSFS = detect_primary_vram_sysfs()


def read_sysfs_vram_mb() -> float | None:
    if PRIMARY_VRAM_USED_SYSFS is None:
        return None
    try:
        return int(PRIMARY_VRAM_USED_SYSFS.read_text(encoding="utf-8").strip()) / (1024.0 * 1024.0)
    except (OSError, ValueError):
        return None


def ensure_symlink(dst: Path, src: Path) -> None:
    if dst.is_symlink():
        if os.readlink(dst) == str(src):
            return
        dst.unlink()
    elif dst.exists():
        if dst.is_dir():
            shutil.rmtree(dst)
        else:
            dst.unlink()
    dst.symlink_to(src)


def reflink_copy_dir(src: Path, dst: Path) -> None:
    if dst.is_symlink():
        dst.unlink()
    elif dst.exists():
        shutil.rmtree(dst)
    subprocess.check_call(["cp", "-aL", "--reflink=auto", str(src), str(dst)])


def fix_linux_case_aliases(bench_dir: Path) -> int:
    """扫描 bench mods 中的资源引用，为 Linux 大小写失配的贴图/音频自动建立零拷贝别名。"""
    mods_dir = bench_dir / "mods"
    core_dir = bench_dir / "starsector-core"
    mod_files: dict[str, list[tuple[Path, Path]]] = {}
    all_exact: set[str] = set()
    for base in (core_dir, *sorted(p for p in mods_dir.iterdir() if p.is_dir())):
        for sub in ("graphics", "sounds", "data"):
            sub_dir = base / sub
            if not sub_dir.is_dir():
                continue
            for root, _dirs, files in os.walk(sub_dir):
                for fn in files:
                    full = Path(root) / fn
                    rel = full.relative_to(base).as_posix()
                    all_exact.add(rel)
                    if base != core_dir:
                        mod_files.setdefault(rel.lower(), []).append((base, full))

    path_re = re.compile(r'"((?:graphics|sounds)/[^"\r\n\\]+\.(?:png|jpg|jpeg|ogg|wav|fnt))"')
    csv_re = re.compile(r'(?:^|[,;\s])((?:graphics|sounds)/[^\s,;"\r\n\\]+\.(?:png|jpg|jpeg|ogg|wav|fnt))')
    bs_path_re = re.compile(r'((?:graphics|sounds)(?:\\\\|\\)[^"\r\n,;\s]+\.(?:png|jpg|jpeg|ogg|wav|fnt))')
    referenced: set[str] = set()
    scan_exts = {".json", ".ship", ".wpn", ".skin", ".csv", ".variant", ".faction", ".skill", ".system", ".proj"}

    for mod_dir in sorted(p for p in mods_dir.iterdir() if p.is_dir()):
        for root, _dirs, files in os.walk(mod_dir):
            for fn in files:
                if Path(fn).suffix.lower() not in scan_exts:
                    continue
                fp = Path(root) / fn
                try:
                    text = fp.read_text(encoding="utf-8", errors="ignore")
                except OSError:
                    continue
                if "\\" in text and bs_path_re.search(text):
                    fixed_text = bs_path_re.sub(
                        lambda m: m.group(1).replace("\\\\", "/").replace("\\", "/"),
                        text,
                    )
                    if fixed_text != text:
                        fp.write_text(fixed_text, encoding="utf-8")
                        text = fixed_text
                for m in path_re.finditer(text):
                    referenced.add(m.group(1))
                if fn.lower().endswith(".csv"):
                    for m in csv_re.finditer(text):
                        referenced.add(m.group(1))

    created = 0
    expanded: set[str] = set(referenced)
    frame_re = re.compile(r"^(.*?)00(\.[A-Za-z0-9]+)$")
    for req in referenced:
        fm = frame_re.match(req)
        if fm:
            prefix, ext = fm.group(1), fm.group(2)
            for idx in range(1, 32):
                cand = f"{prefix}{idx:02d}{ext}"
                if cand.lower() in mod_files:
                    expanded.add(cand)

    for req in sorted(expanded):
        if req in all_exact:
            continue
        hits = mod_files.get(req.lower())
        if not hits:
            continue
        mod_root, real_file = hits[0]
        alias_path = mod_root / req
        if alias_path.exists():
            continue
        alias_path.parent.mkdir(parents=True, exist_ok=True)
        subprocess.check_call(["cp", "--reflink=auto", str(real_file), str(alias_path)])
        all_exact.add(req)
        created += 1

    # 补充扫描每个模组 mod_info.json 中声明的 jars 路径大小写失配
    jar_ref_re = re.compile(r'"([^"\r\n]+\.jar)"', re.I)
    for mod_dir in sorted(p for p in mods_dir.iterdir() if p.is_dir()):
        mod_info = mod_dir / "mod_info.json"
        if not mod_info.is_file():
            continue
        try:
            text = mod_info.read_text(encoding="utf-8", errors="ignore")
        except OSError:
            continue
        jar_index: dict[str, Path] = {}
        for root, _dirs, files in os.walk(mod_dir):
            for fn in files:
                if fn.lower().endswith(".jar"):
                    full = Path(root) / fn
                    rel = full.relative_to(mod_dir).as_posix()
                    jar_index[rel.lower()] = full
        for m in jar_ref_re.finditer(text):
            req_jar = m.group(1).replace("\\", "/")
            target_path = mod_dir / req_jar
            if target_path.exists():
                continue
            real_jar = jar_index.get(req_jar.lower())
            if real_jar is None:
                continue
            target_path.parent.mkdir(parents=True, exist_ok=True)
            subprocess.check_call(["cp", "--reflink=auto", str(real_jar), str(target_path)])
            created += 1

    return created


def load_prep_metrics(bench_dir: Path) -> dict[str, Any]:
    path = bench_dir / "prep_metrics.json"
    if not path.exists():
        return {}
    try:
        return json.loads(path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as exc:
        print(f"[warn] 无法读取 {path}: {exc}", file=sys.stderr)
        return {}


def save_prep_metrics(bench_dir: Path, metrics: dict[str, Any]) -> None:
    path = bench_dir / "prep_metrics.json"
    path.write_text(json.dumps(metrics, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def sync_enabled_mods(target: str, bench_dir: Path) -> list[str]:
    mods_dir = bench_dir / "mods"
    base_path = mods_dir / "enabled_mods.base.json"
    enabled_path = mods_dir / "enabled_mods.json"
    if not base_path.exists():
        shutil.copy2(enabled_path, base_path)

    # 隔离 VramOptimizer 的 DDSCache（近 3 万文件），避免拖慢未启用该模组目标的目录扫描
    dds_live = mods_dir / "DDSCache"
    dds_stash = bench_dir / ".DDSCache_stash"
    need_dds = "VramOptimizer" in TARGET_EXTRA_MODS.get(target, [])
    if need_dds and not dds_live.exists() and dds_stash.exists():
        dds_stash.rename(dds_live)
    elif not need_dds and dds_live.exists() and not dds_stash.exists():
        dds_live.rename(dds_stash)

    base_mods = list(json.loads(base_path.read_text(encoding="utf-8")).get("enabledMods", []))
    extra = TARGET_EXTRA_MODS.get(target, [])
    merged = list(base_mods)
    for mod_id in extra:
        if mod_id not in merged:
            merged.append(mod_id)
    enabled_path.write_text(
        json.dumps({"enabledMods": merged}, ensure_ascii=False, indent=2) + "\n",
        encoding="utf-8",
    )
    return merged


def install_competitor_packages(
    bench_dir: Path,
    dev_dir: Path,
    java_bin: Path,
) -> dict[str, Any]:
    metrics = load_prep_metrics(bench_dir)
    mods_dir = bench_dir / "mods"
    core_dir = bench_dir / "starsector-core"
    comp_dir = bench_dir / "competitors"
    comp_dir.mkdir(parents=True, exist_ok=True)

    # 1. VramOptimizer
    vopt_zip = dev_dir / "VramOptimizer-linux-x64-sc.zip"
    vopt_dst = mods_dir / "VramOptimizer"
    if vopt_zip.exists():
        if not vopt_dst.exists():
            print(f"[setup] extracting {vopt_zip.name}")
            with zipfile.ZipFile(vopt_zip) as zf:
                zf.extractall(mods_dir)
        dds_creator = vopt_dst / "bin" / "DDSCreator"
        if dds_creator.exists():
            dds_creator.chmod(0o755)
        metrics["vramOptimizerVersion"] = (vopt_dst / "VOpt_VERSION.txt").read_text(encoding="utf-8").strip()

    # 2. Hypernova
    hn_zip = dev_dir / "hypernova-1.9.10.zip"
    hn_dst = mods_dir / "hypernova_infinite_engine"
    if hn_zip.exists():
        if not hn_dst.exists():
            print(f"[setup] extracting {hn_zip.name}")
            with zipfile.ZipFile(hn_zip) as zf:
                zf.extractall(mods_dir)
        gen_sh = hn_dst / "hypernova-tools" / "generate-manifest.sh"
        if gen_sh.exists():
            gen_sh.write_bytes(gen_sh.read_bytes().replace(b"\r\n", b"\n"))
            gen_sh.chmod(0o755)
        metrics["hypernovaVersion"] = "1.9.10"

    # 3. StarCore Engine
    sc_zip = dev_dir / "StarCore-Engine-v0.62.0-final.zip"
    sc_root = comp_dir / "starcore"
    sc_mod_dst = mods_dir / "galaxy-kernel"
    if sc_zip.exists():
        if not sc_root.exists():
            print(f"[setup] extracting {sc_zip.name}")
            sc_root.mkdir(parents=True, exist_ok=True)
            with zipfile.ZipFile(sc_zip) as zf:
                zf.extractall(sc_root)
        if not sc_mod_dst.exists():
            shutil.copytree(sc_root / "mod" / "galaxy-kernel", sc_mod_dst)
        metrics["starcoreVersion"] = (sc_root / "config" / "engine-version.txt").read_text(encoding="utf-8").strip()

        patched_jar = core_dir / "starfarer_obf.starcore.jar"
        converter_jar = sc_root / "dist" / "galaxy-converter.jar"
        if not patched_jar.exists():
            orig_jar = (core_dir / "starfarer_obf.jar").resolve()
            shutil.copy2(orig_jar, patched_jar)
            print("[setup] running StarCore galaxy-converter.jar patch --profile all")
            t0 = time.monotonic()
            proc = subprocess.run(
                [str(java_bin), "-jar", str(converter_jar), "patch", "--jar", str(patched_jar), "--profile", "all"],
                capture_output=True,
                text=True,
            )
            elapsed = round(time.monotonic() - t0, 3)
            if proc.returncode != 0:
                print(proc.stdout)
                print(proc.stderr, file=sys.stderr)
                raise RuntimeError(f"StarCore converter failed with rc={proc.returncode}")
            print(proc.stdout.strip())
            metrics["starcoreJarConvertSec"] = elapsed

    # 4. 为当前 98 个模组生成 Hypernova manifest（跳过已生成）
    manifest_probe_marker = bench_dir / ".hypernova_manifest_done"
    if hn_dst.exists() and not manifest_probe_marker.exists():
        sync_enabled_mods("vanilla", bench_dir)
        print("[setup] running Hypernova generate-manifest.sh for current mod list")
        t0 = time.monotonic()
        proc = subprocess.run(
            ["bash", str(hn_dst / "hypernova-tools" / "generate-manifest.sh")],
            cwd=str(hn_dst / "hypernova-tools"),
            capture_output=True,
            text=True,
        )
        elapsed = round(time.monotonic() - t0, 3)
        if proc.returncode != 0:
            print(proc.stdout)
            print(proc.stderr, file=sys.stderr)
            raise RuntimeError(f"Hypernova generate-manifest.sh failed with rc={proc.returncode}")
        print(f"[setup] Hypernova manifest generated in {elapsed:.2f}s")
        metrics["hypernovaManifestSec"] = elapsed
        manifest_probe_marker.write_text(f"{elapsed}\n", encoding="utf-8")

    save_prep_metrics(bench_dir, metrics)
    return metrics


def setup_bench_env(
    bench_dir: Path,
    source_game: Path,
    fr_bench: Path,
    sso_staged: Path,
    dev_dir: Path,
    java_bin: Path,
    only_mods: list[str] | None = None,
    battle_size: int | None = None,
    sso_mods_staged: Path | None = None,
) -> None:
    print(f"[setup] preparing isolated benchmark dir: {bench_dir}")
    core_dir = bench_dir / "starsector-core"
    mods_dir = bench_dir / "mods"
    logs_dir = bench_dir / "logs"
    saves_dir = bench_dir / "saves"
    screenshots_dir = bench_dir / "screenshots"
    for d in (bench_dir, core_dir, mods_dir, logs_dir, saves_dir, screenshots_dir):
        d.mkdir(parents=True, exist_ok=True)

    # 1. Core jars & config files
    fr_core = fr_bench / "starsector-core"
    core_files = [
        "commons-compiler.jar",
        "commons-compiler-jdk.jar",
        "compiler_directives.txt",
        "fs.common_obf.jar",
        "fs.sound_obf.jar",
        "janino.jar",
        "jaxb-api-2.4.0-b180830.0359.jar",
        "jinput.jar",
        "jogg-0.0.7.jar",
        "jorbis-0.0.15.jar",
        "json.jar",
        "log4j-1.2.9.jar",
        "log4j.properties",
        "lwjgl.jar",
        "lwjgl_util.jar",
        "mxparser-1.2.2.jar",
        "native",
        "starfarer.api.jar",
        "starfarer_obf.jar",
        "txw2-3.0.2.jar",
        "webp-imageio-0.1.6.jar",
        "xmlpull-1.1.3.1.jar",
        "xstream-1.4.21.jar",
    ]
    game_lib_dir = sso_staged / "game-lib"
    for name in core_files:
        target = None
        for base in (source_game, game_lib_dir, fr_core):
            candidate = base / name
            if candidate.exists():
                resolved = candidate.resolve()
                if resolved.exists():
                    target = resolved
                    break
        if target is None:
            raise FileNotFoundError(f"Missing required core asset: {name}")
        ensure_symlink(core_dir / name, target)

    # Copy fr.jar
    fr_jar_src = fr_core / "fr.jar"
    if not fr_jar_src.exists():
        raise FileNotFoundError(f"Missing fr.jar at {fr_jar_src}")
    shutil.copy2(fr_jar_src, core_dir / "fr.jar")

    # 2. Real btrfs-reflink copies of data/, graphics/, sounds/
    for res_dir_name in ("data", "graphics", "sounds"):
        reflink_copy_dir(source_game / res_dir_name, core_dir / res_dir_name)

    settings_path = core_dir / "data" / "config" / "settings.json"
    settings_text = settings_path.read_text(encoding="utf-8")
    settings_text = re.sub(r'"vsync"\s*:\s*(true|false)', '"vsync":false', settings_text, count=1)
    settings_text = re.sub(r'"fps"\s*:\s*\d+', '"fps":1000', settings_text, count=1)
    if battle_size is not None and battle_size > 0:
        settings_text = re.sub(r'"minBattleSize"\s*:\s*\d+', f'"minBattleSize":{battle_size}', settings_text, count=1)
        settings_text = re.sub(r'"defaultBattleSize"\s*:\s*\d+', f'"defaultBattleSize":{battle_size}', settings_text, count=1)
    settings_path.write_text(settings_text, encoding="utf-8")

    # 3. Mods: real btrfs-reflink copy of all mods or selected subset from source_game/mods
    src_mods = source_game / "mods"
    if not src_mods.is_dir():
        raise FileNotFoundError(f"Missing source mods dir: {src_mods}")
    if only_mods:
        want_ids = set(only_mods)
        if mods_dir.exists():
            shutil.rmtree(mods_dir)
        mods_dir.mkdir(parents=True, exist_ok=True)
        matched_ids: list[str] = []
        id_re = re.compile(r'"id"\s*:\s*"([^"]+)"')
        for mod_sub in sorted(p for p in src_mods.iterdir() if p.is_dir()):
            mi = mod_sub / "mod_info.json"
            if not mi.is_file():
                continue
            m = id_re.search(mi.read_text(encoding="utf-8", errors="ignore"))
            if m and m.group(1) in want_ids:
                reflink_copy_dir(mod_sub, mods_dir / mod_sub.name)
                matched_ids.append(m.group(1))
        missing = [mid for mid in only_mods if mid not in matched_ids]
        if missing:
            raise FileNotFoundError(f"Requested --only-mods not found in {src_mods}: {missing}")
        ordered_ids = [mid for mid in only_mods if mid in matched_ids]
        base_json = json.dumps({"enabledMods": ordered_ids}, ensure_ascii=False, indent=2) + "\n"
        (mods_dir / "enabled_mods.json").write_text(base_json, encoding="utf-8")
        (mods_dir / "enabled_mods.base.json").write_text(base_json, encoding="utf-8")
        print(f"[setup] copied {len(ordered_ids)} selected mods: {ordered_ids}")
    else:
        reflink_copy_dir(src_mods, mods_dir)
        shutil.copy2(mods_dir / "enabled_mods.json", mods_dir / "enabled_mods.base.json")

    if battle_size is not None and battle_size > 0:
        gl_dir = mods_dir / "GraphicsLib"
        gl_mission = gl_dir / "data" / "missions" / "gl_benchmark" / "MissionDefinition.java"
        if gl_mission.is_file():
            # gl_benchmark 以 (battleSize - 200) 作为显示的战场规模，双方各同时部署 battleSize / 2 DP
            internal_bs = battle_size + 200
            mtxt = gl_mission.read_text(encoding="utf-8")
            mtxt_new = re.sub(
                r"private\s+int\s+battleSize\s*=\s*\d+;",
                f"private int battleSize = {internal_bs};",
                mtxt,
                count=1,
            )
            if mtxt_new == mtxt:
                raise RuntimeError(f"Failed to patch battleSize in {gl_mission}")
            gl_mission.write_text(mtxt_new, encoding="utf-8")
            # Graphics.jar 内含预编译 MissionDefinition*.class（优先级高于 .java），需在隔离副本中同步重编
            gl_jar = gl_dir / "jars" / "Graphics.jar"
            javac_bin = java_bin.with_name("javac")
            jar_bin = java_bin.with_name("jar")
            if gl_jar.is_file() and javac_bin.is_file() and jar_bin.is_file():
                cp_jars = [str(p) for p in core_dir.glob("*.jar")] + [str(p) for p in mods_dir.glob("*/jars/*.jar")]
                with tempfile.TemporaryDirectory(prefix="sso-gl-mission-") as tmp_dir:
                    subprocess.check_call([
                        str(javac_bin), "--release", "8",
                        "-cp", ":".join(cp_jars),
                        "-d", tmp_dir,
                        str(gl_mission),
                    ])
                    subprocess.check_call([
                        str(jar_bin), "uf", str(gl_jar),
                        "-C", tmp_dir, "data/missions/gl_benchmark",
                    ])
            print(f"[setup] patched gl_benchmark initial battleSize={internal_bs} (display={battle_size})")

    alias_count = fix_linux_case_aliases(bench_dir)
    print(f"[setup] created {alias_count} Linux case-compatibility file aliases in bench mods")

    # 4. Stage latest SSOptimizer obf into bench_dir/ssoptimizer/
    if not sso_staged.is_dir():
        raise FileNotFoundError(f"Missing staged SSO dir: {sso_staged}. Run :stageStandaloneLinuxObf first.")
    sso_dst = bench_dir / "ssoptimizer"
    sso_dst.mkdir(exist_ok=True)
    subprocess.check_call([
        "rsync", "-a", "--delete", "--exclude=work/", "--exclude=mods/",
        f"{sso_staged}/", f"{sso_dst}/",
    ])
    sso_mods_dst = sso_dst / "mods"
    if sso_mods_dst.exists():
        shutil.rmtree(sso_mods_dst)
    sso_mods_dst.mkdir(parents=True, exist_ok=True)
    mods_sources: list[Path] = []
    if sso_mods_staged is not None and sso_mods_staged.is_dir():
        mods_sources.append(sso_mods_staged)
    source_sso_mods = source_game / "ssoptimizer" / "mods"
    if not mods_sources and source_sso_mods.is_dir():
        mods_sources.append(source_sso_mods)
    copied_sso_mods: list[str] = []
    for src_dir in mods_sources:
        for jar in sorted(src_dir.glob("*.jar")):
            shutil.copy2(jar, sso_mods_dst / jar.name)
            copied_sso_mods.append(jar.name)
    if copied_sso_mods:
        print(f"[setup] staged SSOMods into {sso_mods_dst}: {copied_sso_mods}")

    # 5. Extract & prepare competitors (VramOptimizer, Hypernova, StarCore)
    install_competitor_packages(bench_dir, dev_dir, java_bin)
    print("[setup] benchmark environment ready")


def list_descendant_pids(root_pid: int) -> list[int]:
    """Return [root_pid] + all live descendant PIDs by scanning /proc."""
    children_map: dict[int, list[int]] = {}
    for entry in os.listdir("/proc"):
        if not entry.isdigit():
            continue
        pid = int(entry)
        try:
            with open(f"/proc/{pid}/stat", "r", encoding="utf-8") as f:
                stat_text = f.read()
            rparen = stat_text.rfind(")")
            if rparen < 0:
                continue
            fields = stat_text[rparen + 2 :].split()
            ppid = int(fields[1])
            children_map.setdefault(ppid, []).append(pid)
        except OSError:
            continue

    result: list[int] = []
    stack = [root_pid]
    seen: set[int] = set()
    while stack:
        p = stack.pop()
        if p in seen:
            continue
        seen.add(p)
        if os.path.exists(f"/proc/{p}/stat"):
            result.append(p)
            stack.extend(children_map.get(p, []))
    return result


def read_pid_drm_memory(pid: int) -> tuple[float, float]:
    """读取进程经 amdgpu fdinfo 报告的去重 VRAM 与 GTT 占用（MiB）。"""
    fdinfo_dir = f"/proc/{pid}/fdinfo"
    try:
        entries = os.listdir(fdinfo_dir)
    except OSError:
        return 0.0, 0.0

    clients_vram: dict[str, float] = {}
    clients_gtt: dict[str, float] = {}
    for fd_name in entries:
        try:
            with open(f"{fdinfo_dir}/{fd_name}", "r", encoding="utf-8") as f:
                text = f.read()
        except OSError:
            continue
        if "drm-driver:" not in text:
            continue
        client_id = fd_name
        vram_res = None
        vram_mem = None
        gtt_res = None
        gtt_mem = None
        is_amdgpu = False
        for line in text.splitlines():
            if line.startswith("drm-driver:"):
                is_amdgpu = "amdgpu" in line
            elif line.startswith("drm-client-id:"):
                client_id = line.split(":", 1)[1].strip()
            elif line.startswith("drm-resident-vram:"):
                vram_res = parse_drm_size_to_mb(line.split(":", 1)[1])
            elif line.startswith("drm-memory-vram:"):
                vram_mem = parse_drm_size_to_mb(line.split(":", 1)[1])
            elif line.startswith("drm-resident-gtt:"):
                gtt_res = parse_drm_size_to_mb(line.split(":", 1)[1])
            elif line.startswith("drm-memory-gtt:"):
                gtt_mem = parse_drm_size_to_mb(line.split(":", 1)[1])
        if not is_amdgpu:
            continue
        vram = vram_res if vram_res is not None else (vram_mem or 0.0)
        gtt = gtt_res if gtt_res is not None else (gtt_mem or 0.0)
        if vram > clients_vram.get(client_id, 0.0):
            clients_vram[client_id] = vram
        if gtt > clients_gtt.get(client_id, 0.0):
            clients_gtt[client_id] = gtt

    return sum(clients_vram.values()), sum(clients_gtt.values())


def read_pid_metrics(pid: int) -> tuple[float, float, float, float] | None:
    """Return (cpu_seconds, rss_mb, vram_mb, gtt_mb) for a single PID, or None if exited."""
    try:
        with open(f"/proc/{pid}/stat", "r", encoding="utf-8") as f:
            stat_text = f.read()
        rparen = stat_text.rfind(")")
        if rparen < 0:
            return None
        fields = stat_text[rparen + 2 :].split()
        utime = int(fields[11])
        stime = int(fields[12])
        cpu_s = (utime + stime) / CLK_TCK

        rss_kb = 0
        with open(f"/proc/{pid}/status", "r", encoding="utf-8") as f:
            for line in f:
                if line.startswith("VmRSS:"):
                    rss_kb = int(line.split()[1])
                    break
        vram_mb, gtt_mb = read_pid_drm_memory(pid)
        return cpu_s, rss_kb / 1024.0, vram_mb, gtt_mb
    except (OSError, IndexError, ValueError):
        return None


def sample_tree(
    root_pid: int,
    per_pid_max_cpu: dict[int, float],
) -> tuple[float, float, float, float, dict[int, tuple[float, float, float, float]]]:
    """Sample all live processes in root_pid's tree."""
    pids = list_descendant_pids(root_pid)
    snapshot: dict[int, tuple[float, float, float, float]] = {}
    total_rss = 0.0
    total_vram = 0.0
    total_gtt = 0.0
    for pid in pids:
        m = read_pid_metrics(pid)
        if m is None:
            continue
        cpu_s, rss_mb, vram_mb, gtt_mb = m
        snapshot[pid] = (cpu_s, rss_mb, vram_mb, gtt_mb)
        if cpu_s > per_pid_max_cpu.get(pid, 0.0):
            per_pid_max_cpu[pid] = cpu_s
        total_rss += rss_mb
        total_vram += vram_mb
        total_gtt += gtt_mb
    total_cpu = sum(per_pid_max_cpu.values())
    return total_cpu, total_rss, total_vram, total_gtt, snapshot


def parse_events(events_path: Path) -> dict[str, dict[str, Any]]:
    events: dict[str, dict[str, Any]] = {}
    if not events_path.exists():
        return events
    for line in events_path.read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if not line:
            continue
        try:
            obj = json.loads(line)
            events[obj["event"]] = obj
        except json.JSONDecodeError:
            continue
    return events


def parse_graphicslib_stats(log_text: str) -> list[dict[str, Any]]:
    """Extract GraphicsLib gl_benchmark periodic stats from log as cross-check."""
    entries: list[dict[str, Any]] = []
    block_re = re.compile(
        r"基准测试统计数据 \[([^\]]+)\] \(进度: (\d+)%\):\s*"
        r".*?平均帧率:\s*([\d.]+)\s*"
        r".*?最低帧率:\s*([\d.]+)\s*"
        r".*?帧时间波动:\s*([\d.]+)ms\s*"
        r".*?平均帧时间波动:\s*([\d.]+)ms\s*"
        r".*?平均内存占用:\s*([\d.]+)GB\s*"
        r".*?游戏速度:\s*([\d.]+)%\s*"
        r".*?战场规模:\s*(\d+)",
        re.S,
    )
    for m in block_re.finditer(log_text):
        entries.append({
            "time": m.group(1),
            "progressPct": int(m.group(2)),
            "glAvgFps": float(m.group(3)),
            "glMinFps": float(m.group(4)),
            "glStdevMs": float(m.group(5)),
            "glAvgStdevMs": float(m.group(6)),
            "glMemGb": float(m.group(7)),
            "glGameSpeedPct": float(m.group(8)),
            "glBattleSize": int(m.group(9)),
        })
    return entries


def slice_sys_metrics(
    samples: list[dict[str, Any]],
    start_ms: int,
    end_ms: int,
    game_pid: int | None,
) -> dict[str, float]:
    """Compute CPU, RSS, VRAM and GTT stats across [start_ms, end_ms]."""
    if not samples or end_ms <= start_ms:
        return {
            "wallSec": 0.0,
            "cpuSec": 0.0,
            "avgCores": 0.0,
            "avgRssMb": 0.0,
            "peakRssMb": 0.0,
            "avgVramMb": 0.0,
            "peakVramMb": 0.0,
            "avgGttMb": 0.0,
            "peakGttMb": 0.0,
        }

    def interp_cpu(target_ms: int) -> float:
        if target_ms <= samples[0]["wallMs"]:
            return samples[0]["treeCpuSec"]
        if target_ms >= samples[-1]["wallMs"]:
            return samples[-1]["treeCpuSec"]
        for i in range(1, len(samples)):
            if samples[i]["wallMs"] >= target_ms:
                a, b = samples[i - 1], samples[i]
                span = max(1, b["wallMs"] - a["wallMs"])
                frac = (target_ms - a["wallMs"]) / span
                return a["treeCpuSec"] + (b["treeCpuSec"] - a["treeCpuSec"]) * frac
        return samples[-1]["treeCpuSec"]

    cpu_start = interp_cpu(start_ms)
    cpu_end = interp_cpu(end_ms)
    cpu_sec = max(0.0, cpu_end - cpu_start)
    wall_sec = (end_ms - start_ms) / 1000.0

    rss_vals: list[float] = []
    vram_vals: list[float] = []
    gtt_vals: list[float] = []
    for s in samples:
        if start_ms <= s["wallMs"] <= end_ms:
            if game_pid is not None and game_pid in s["perPidRss"]:
                rss_vals.append(s["perPidRss"][game_pid])
                vram_vals.append(s["perPidVram"].get(game_pid, s["treeVramMb"]))
                gtt_vals.append(s["perPidGtt"].get(game_pid, s["treeGttMb"]))
            else:
                rss_vals.append(s["treeRssMb"])
                vram_vals.append(s["treeVramMb"])
                gtt_vals.append(s["treeGttMb"])
    if not rss_vals:
        rss_vals = [samples[-1]["treeRssMb"]]
        vram_vals = [samples[-1]["treeVramMb"]]
        gtt_vals = [samples[-1]["treeGttMb"]]

    return {
        "wallSec": round(wall_sec, 3),
        "cpuSec": round(cpu_sec, 3),
        "avgCores": round(cpu_sec / wall_sec, 3) if wall_sec > 0 else 0.0,
        "avgRssMb": round(sum(rss_vals) / len(rss_vals), 1),
        "peakRssMb": round(max(rss_vals), 1),
        "avgVramMb": round(sum(vram_vals) / len(vram_vals), 1),
        "peakVramMb": round(max(vram_vals), 1),
        "avgGttMb": round(sum(gtt_vals) / len(gtt_vals), 1),
        "peakGttMb": round(max(gtt_vals), 1),
    }


def write_sso_jvm_args(
    work_dir: Path,
    run_out_dir: Path,
    mission: str,
    resolution: str,
    warmup_sec: int,
    duration_sec: int,
    startup_only: bool,
    exit_when_done: bool,
    gc_name: str,
) -> None:
    work_dir.mkdir(parents=True, exist_ok=True)
    directives_path = work_dir / "compiler-directives.json"
    if not directives_path.exists():
        directives_path.write_text(
            json.dumps(
                [
                    {
                        "match": [
                            "com/fs/starfarer/combat/entities/Ship.advance",
                            "com/fs/starfarer/combat/entities/Ship.render",
                            "com/fs/starfarer/combat/entities/terrain/Planet.render3d",
                            "com/fs/starfarer/campaign/ai/TacticalModule.advance",
                            "org/dark/shaders/light/LightShader.*",
                            "org/dark/shaders/util/ShaderLib.renderForeground",
                            "org/dark/graphics/plugins/ShipDestructionEffects.advance",
                        ],
                        "c2": {"Inline": ["-*.*"]},
                    }
                ],
                indent=2,
            )
            + "\n",
            encoding="utf-8",
        )

    gc_flag = GC_FLAG_MAP[gc_name]
    lines = [
        "-Xms4g",
        "-Xmx12g",
        "-Xss4096k",
        "-XX:+UnlockDiagnosticVMOptions",
        "-XX:+PrintCommandLineFlags",
        "-XX:+TieredCompilation",
        "-XX:+AlwaysPreTouch",
        "-XX:+ParallelRefProcEnabled",
        gc_flag,
        "-XX:+ExplicitGCInvokesConcurrent",
        "-XX:ReservedCodeCacheSize=512m",
        "-XX:LiveNodeCountInliningCutoff=12000",
        "-XX:CompilerDirectivesFile=${compilerDirectives}",
        "-Djdk.xml.maxElementDepth=10000",
        "-Djava.util.Arrays.useLegacyMergeSort=true",
        "--enable-preview",
        "-Dssoptimizer.launcher.autostart=true",
        f"-Dssoptimizer.launcher.autostart.res={resolution}",
        "-Dssoptimizer.launcher.autostart.fullscreen=false",
        "-Dssoptimizer.launcher.autostart.sound=false",
        "-Dssoptimizer.bench.enabled=true",
        f"-Dssoptimizer.bench.mission={mission}",
        f"-Dssoptimizer.bench.warmupSec={warmup_sec}",
        f"-Dssoptimizer.bench.durationSec={duration_sec}",
        "-Dssoptimizer.bench.screenshotIntervalSec=0",
        "-Dssoptimizer.bench.profiler.enabled=false",
        f"-Dssoptimizer.bench.outputDir={run_out_dir}",
        f"-Dssoptimizer.bench.exit={'true' if exit_when_done else 'false'}",
        f"-Dssoptimizer.bench.startupOnly={'true' if startup_only else 'false'}",
        "--",
    ]
    (work_dir / "jvm.args").write_text("\n".join(lines) + "\n", encoding="utf-8")


def clear_target_cache(target: str, bench_dir: Path) -> None:
    if target in ("sso", "sso_bc"):
        cache_dir = bench_dir / "ssoptimizer" / "work" / "cache"
        if cache_dir.exists():
            shutil.rmtree(cache_dir)
        glib_idx = bench_dir / "ssoptimizer" / "work" / "mods" / "sso-graphicslib" / "normal-cache-index.tsv"
        if glib_idx.exists():
            glib_idx.unlink()
    if target in ("fr_vopt_hn", "starcore_full"):
        hn_save_cache = bench_dir / "saves" / "hypernova"
        if hn_save_cache.exists():
            shutil.rmtree(hn_save_cache)
    if target in ("starcore_only", "starcore_full"):
        sc_log = bench_dir / "mods" / "galaxy-kernel" / "logs"
        if sc_log.exists():
            shutil.rmtree(sc_log)
    log_file = bench_dir / "logs" / "starsector.log"
    if log_file.exists():
        log_file.unlink()


def build_command(
    target: str,
    bench_dir: Path,
    java_bin: Path,
    run_out_dir: Path,
    mission: str,
    resolution: str,
    warmup_sec: int,
    duration_sec: int,
    startup_only: bool,
    exit_when_done: bool,
    gc_name: str,
) -> tuple[list[str], Path, dict[str, str]]:
    env = os.environ.copy()
    env["JAVA_HOME"] = str(java_bin.parent.parent)
    core_dir = bench_dir / "starsector-core"

    if target in ("sso", "sso_bc"):
        sso_home = bench_dir / "ssoptimizer"
        work_dir = sso_home / "work"
        work_dir.mkdir(parents=True, exist_ok=True)
        sso_cfg_path = work_dir / "ssoptimizer.json"
        sso_cfg = {
            "schemaVersion": 2,
            "values": {
                "loading.texCompress": target == "sso_bc",
            },
        }
        sso_cfg_path.write_text(json.dumps(sso_cfg, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        write_sso_jvm_args(
            work_dir,
            run_out_dir,
            mission,
            resolution,
            warmup_sec,
            duration_sec,
            startup_only,
            exit_when_done,
            gc_name,
        )
        cmd = [str(sso_home / "launch.sh"), "--game", str(bench_dir)]
        return cmd, bench_dir, env

    if target not in ("vanilla", "fr", "fr_vopt", "fr_vopt_hn", "starcore_only", "starcore_full"):
        raise ValueError(f"Unknown target: {target}")

    cmd = [str(java_bin), *COMMON_JVM_BASE_FLAGS, GC_FLAG_MAP[gc_name]]
    use_fr = target in ("fr", "fr_vopt", "fr_vopt_hn", "starcore_full")
    use_hn = target in ("fr_vopt_hn", "starcore_full")
    use_sc = target in ("starcore_only", "starcore_full")

    # 按官方安装脚本顺序挂载 Java Agents: StarCore -> Hypernova -> FastRender -> BenchAgent
    if use_sc:
        sc_agent = bench_dir / "mods" / "galaxy-kernel" / "agent" / "galaxy-kernel-agent.jar"
        sc_cfg = bench_dir / "mods" / "galaxy-kernel" / "config" / "combat_turbo.properties"
        cmd.append(f"-javaagent:{sc_agent}={sc_cfg}")
    if use_hn:
        hn_agent = bench_dir / "mods" / "hypernova_infinite_engine" / "jars" / "hypernova.agent.jar"
        cmd.append("-Dhypernova.fontHd=false")
        cmd.append(f"-javaagent:{hn_agent}")
    if use_fr:
        cmd.append("-Dcom.genir.renderer.watchdog=0")
        cmd.append(f"-javaagent:{core_dir / 'fr.jar'}")

    cp = list(VANILLA_CLASSPATH)
    if use_sc:
        cp = ["starfarer_obf.starcore.jar" if x == "starfarer_obf.jar" else x for x in cp]
    if use_fr:
        cp = ["fr.jar", *cp]
        sanitize_illegal = "false"
    else:
        sanitize_illegal = "true"

    cmd.extend([
        f"-javaagent:{AGENT_JAR}",
        "-Dbench.enabled=true",
        f"-Dbench.sanitizeIllegalNames={sanitize_illegal}",
        f"-Dbench.mission={mission}",
        f"-Dbench.warmupSec={warmup_sec}",
        f"-Dbench.durationSec={duration_sec}",
        f"-Dbench.startupOnly={'true' if startup_only else 'false'}",
        f"-Dbench.exit={'true' if exit_when_done else 'false'}",
        f"-Dbench.res={resolution}",
        "-Dbench.fullscreen=false",
        "-Dbench.sound=false",
        f"-Dbench.outputDir={run_out_dir}",
        "-classpath",
        ":".join(cp),
        "com.fs.starfarer.StarfarerLauncher",
    ])
    return cmd, core_dir, env


def scan_dir_stats(directory: Path) -> tuple[int, int]:
    if not directory.is_dir():
        return 0, 0
    file_count = 0
    total_bytes = 0
    for root, _dirs, files in os.walk(directory):
        for fn in files:
            fp = Path(root) / fn
            try:
                st = fp.stat()
            except OSError:
                continue
            file_count += 1
            total_bytes += st.st_size
    return file_count, total_bytes


ACTIVE_CHILD_PGID: int | None = None


def _handle_termination_signal(signum: int, _frame: Any) -> None:
    pgid = ACTIVE_CHILD_PGID
    if pgid is not None:
        try:
            os.killpg(pgid, signal.SIGTERM)
        except OSError:
            pass
    raise SystemExit(128 + signum)


def is_phase_success(phase_name: str, res: dict[str, Any] | None) -> bool:
    if not isinstance(res, dict) or res.get("timedOut"):
        return False
    if phase_name == "cold":
        return res.get("exitCode") == 0 and "TITLE_READY" in (res.get("events") or {})
    if phase_name == "bake":
        return res.get("bakeWallSec") is not None
    if phase_name == "warm":
        summary = res.get("summary") or {}
        return res.get("exitCode") == 0 and float(summary.get("avgFps") or 0.0) > 0.0
    return res.get("exitCode") == 0


def print_failure_diagnostics(run_out_dir: Path, res: dict[str, Any]) -> None:
    target = res.get("target", "?")
    phase = res.get("phase", "?")
    rc = res.get("exitCode")
    timed_out = res.get("timedOut")
    print(f"\n[ERROR] target={target} phase={phase} FAILED (rc={rc}, timedOut={timed_out})", file=sys.stderr)
    for log_name in ("starsector.log", "process.log"):
        log_path = run_out_dir / log_name
        if not log_path.is_file():
            continue
        text = log_path.read_text(encoding="utf-8", errors="replace")
        lines = text.splitlines()
        err_idx = None
        for i, line in enumerate(lines):
            if any(tok in line for tok in ("Exception", "Caused by:", " ERROR ", "FATAL", "VerifyError", "NoClassDefFoundError")):
                err_idx = i
                break
        print(f"--- {log_path} ---", file=sys.stderr)
        if err_idx is not None:
            start = max(0, err_idx - 2)
            end = min(len(lines), err_idx + 35)
            print("\n".join(lines[start:end]), file=sys.stderr)
        else:
            print("\n".join(lines[-30:]), file=sys.stderr)
        break


def run_single(
    target: str,
    phase_name: str,
    bench_dir: Path,
    java_bin: Path,
    run_out_dir: Path,
    mission: str,
    resolution: str,
    warmup_sec: int,
    duration_sec: int,
    startup_only: bool,
    timeout_sec: int,
    clear_cache: bool,
    gc_name: str,
) -> dict[str, Any]:
    run_out_dir.mkdir(parents=True, exist_ok=True)
    sync_enabled_mods(target, bench_dir)
    for stale_name in ("events.jsonl", "bench-summary.json", "frametimes.csv", "run-result.json", "starsector.log"):
        stale = run_out_dir / stale_name
        if stale.exists():
            stale.unlink()
    if clear_cache:
        clear_target_cache(target, bench_dir)
    else:
        log_file = bench_dir / "logs" / "starsector.log"
        if log_file.exists():
            log_file.unlink()

    cmd, cwd, env = build_command(
        target,
        bench_dir,
        java_bin,
        run_out_dir,
        mission,
        resolution,
        warmup_sec,
        duration_sec,
        startup_only,
        True,
        gc_name,
    )
    stdout_path = run_out_dir / "process.log"
    print(f"\n[run] target={target} phase={phase_name} gc={gc_name} startupOnly={startup_only} clearCache={clear_cache}")

    spawn_wall_ms = int(time.time() * 1000)
    spawn_mono = time.monotonic()
    samples: list[dict[str, Any]] = []
    per_pid_max_cpu: dict[int, float] = {}
    base_sys_vram_mb = read_sysfs_vram_mb()

    global ACTIVE_CHILD_PGID
    with open(stdout_path, "wb") as log_fh:
        proc = subprocess.Popen(
            cmd,
            cwd=str(cwd),
            env=env,
            stdout=log_fh,
            stderr=subprocess.STDOUT,
            start_new_session=True,
        )
        ACTIVE_CHILD_PGID = proc.pid
        timed_out = False
        try:
            while True:
                now_ms = int(time.time() * 1000)
                tree_cpu, tree_rss, tree_vram, tree_gtt, snap = sample_tree(proc.pid, per_pid_max_cpu)
                samples.append({
                    "wallMs": now_ms,
                    "treeCpuSec": tree_cpu,
                    "treeRssMb": tree_rss,
                    "treeVramMb": tree_vram,
                    "treeGttMb": tree_gtt,
                    "perPidRss": {pid: vals[1] for pid, vals in snap.items()},
                    "perPidVram": {pid: vals[2] for pid, vals in snap.items()},
                    "perPidGtt": {pid: vals[3] for pid, vals in snap.items()},
                })
                rc = proc.poll()
                if rc is not None:
                    break
                if time.monotonic() - spawn_mono > timeout_sec:
                    timed_out = True
                    os.killpg(proc.pid, signal.SIGTERM)
                    try:
                        proc.wait(timeout=10)
                    except subprocess.TimeoutExpired:
                        os.killpg(proc.pid, signal.SIGKILL)
                    break
                time.sleep(0.2)
        finally:
            ACTIVE_CHILD_PGID = None
            if proc.poll() is None:
                os.killpg(proc.pid, signal.SIGKILL)
                proc.wait()

    exit_code = proc.returncode
    total_wall_s = time.monotonic() - spawn_mono

    game_log_src = bench_dir / "logs" / "starsector.log"
    game_log_text = ""
    if game_log_src.exists():
        shutil.copy2(game_log_src, run_out_dir / "starsector.log")
        game_log_text = (run_out_dir / "starsector.log").read_text(encoding="utf-8", errors="replace")
    if "基准测试统计数据" not in game_log_text and stdout_path.exists():
        game_log_text = stdout_path.read_text(encoding="utf-8", errors="replace")

    events = parse_events(run_out_dir / "events.jsonl")
    summary_path = run_out_dir / "bench-summary.json"
    summary = json.loads(summary_path.read_text(encoding="utf-8")) if summary_path.exists() else {}

    game_pid = summary.get("pid")
    if game_pid is None and "TITLE_READY" in events:
        game_pid = events["TITLE_READY"].get("pid")

    result: dict[str, Any] = {
        "target": target,
        "phase": phase_name,
        "gc": gc_name,
        "exitCode": exit_code,
        "timedOut": timed_out,
        "spawnWallMs": spawn_wall_ms,
        "totalWallSec": round(total_wall_s, 3),
        "baseSysVramMb": round(base_sys_vram_mb, 1) if base_sys_vram_mb is not None else None,
        "events": events,
        "summary": summary,
    }

    if "TITLE_READY" in events:
        title_ms = int(events["TITLE_READY"]["wallMs"])
        result["startup"] = slice_sys_metrics(samples, spawn_wall_ms, title_ms, game_pid)

    if not startup_only and "COMBAT_MEASURE_START" in events and "COMBAT_END" in events:
        c_start = int(events["COMBAT_MEASURE_START"]["wallMs"])
        c_end = int(events["COMBAT_END"]["wallMs"])
        result["combatSys"] = slice_sys_metrics(samples, c_start, c_end, game_pid)
        result["graphicsLibStats"] = parse_graphicslib_stats(game_log_text)
        sb_data = collect_sectorbench_report(bench_dir, mission, spawn_wall_ms, run_out_dir)
        if sb_data is not None:
            result["sectorBench"] = sb_data

    (run_out_dir / "run-result.json").write_text(
        json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
    )
    print(
        f"[done] target={target} phase={phase_name} rc={exit_code} timedOut={timed_out} "
        f"startup={result.get('startup', {}).get('wallSec', 'N/A')}s "
        f"vram={result.get('combatSys', result.get('startup', {})).get('peakVramMb', 'N/A')}MiB "
        f"avgFps={summary.get('avgFps', 'N/A')} p1Low={summary.get('p1LowFps', 'N/A')}"
    )
    return result


def run_sso_background_bake(
    target: str,
    bench_dir: Path,
    java_bin: Path,
    run_out_dir: Path,
    mission: str,
    resolution: str,
    timeout_sec: int,
    gc_name: str,
) -> dict[str, Any]:
    """在主菜单静置等待 SSOptimizer 0.3.3 后台多线程 BC7 压缩与 8K 图集原地升级完成，并精确记录耗时。"""
    run_out_dir.mkdir(parents=True, exist_ok=True)
    sync_enabled_mods(target, bench_dir)
    for stale_name in ("events.jsonl", "bench-summary.json", "run-result.json", "starsector.log"):
        stale = run_out_dir / stale_name
        if stale.exists():
            stale.unlink()
    log_file = bench_dir / "logs" / "starsector.log"
    if log_file.exists():
        log_file.unlink()

    cmd, cwd, env = build_command(
        target,
        bench_dir,
        java_bin,
        run_out_dir,
        mission,
        resolution,
        20,
        80,
        True,
        False,
        gc_name,
    )
    stdout_path = run_out_dir / "process.log"
    bc_dir = bench_dir / "ssoptimizer" / "work" / "cache" / "textures-bc"
    print(f"\n[run] target={target} phase=bake (waiting for background BC7 texture + atlas compression)")

    spawn_mono = time.monotonic()
    title_ready_mono: float | None = None
    last_activity_mono: float | None = None
    last_bc_stats = (0, 0)
    expected_atlas_pages = 0
    upgraded_atlas_pages = 0
    per_pid_max_cpu: dict[int, float] = {}
    prev_cpu_sec = 0.0
    prev_cpu_mono = spawn_mono
    recent_cores: list[float] = []
    timed_out = False

    atlas_queued_re = re.compile(r"舰船/武器图集页后台 BC7 压缩入队：(\d+)")
    atlas_upgraded_re = re.compile(r"图集页已原地升级为 BC7 压缩纹理")

    global ACTIVE_CHILD_PGID
    with open(stdout_path, "wb") as log_fh:
        proc = subprocess.Popen(
            cmd,
            cwd=str(cwd),
            env=env,
            stdout=log_fh,
            stderr=subprocess.STDOUT,
            start_new_session=True,
        )
        ACTIVE_CHILD_PGID = proc.pid
        try:
            while True:
                now_mono = time.monotonic()
                tree_cpu, _rss, _vram, _gtt, _snap = sample_tree(proc.pid, per_pid_max_cpu)
                dt = max(0.05, now_mono - prev_cpu_mono)
                inst_cores = max(0.0, (tree_cpu - prev_cpu_sec) / dt)
                prev_cpu_sec = tree_cpu
                prev_cpu_mono = now_mono
                recent_cores.append(inst_cores)
                if len(recent_cores) > 5:
                    recent_cores.pop(0)

                if title_ready_mono is None:
                    ev = parse_events(run_out_dir / "events.jsonl")
                    if "TITLE_READY" in ev:
                        title_ready_mono = now_mono
                        last_activity_mono = now_mono
                        print(f"[bake] TITLE_READY reached at {now_mono - spawn_mono:.2f}s, monitoring BC7 compression...")

                if title_ready_mono is not None:
                    cur_bc_stats = scan_dir_stats(bc_dir)
                    if cur_bc_stats != last_bc_stats:
                        last_bc_stats = cur_bc_stats
                        last_activity_mono = now_mono

                    log_text = ""
                    if stdout_path.exists():
                        log_text = stdout_path.read_text(encoding="utf-8", errors="replace")
                    if log_file.exists():
                        log_text += "\n" + log_file.read_text(encoding="utf-8", errors="replace")
                    if log_text:
                        qm = atlas_queued_re.search(log_text)
                        if qm:
                            expected_atlas_pages = max(expected_atlas_pages, int(qm.group(1)))
                        cur_upgraded = len(atlas_upgraded_re.findall(log_text))
                        if cur_upgraded > upgraded_atlas_pages:
                            upgraded_atlas_pages = cur_upgraded
                            last_activity_mono = now_mono

                    since_title = now_mono - title_ready_mono
                    quiet_sec = now_mono - (last_activity_mono or title_ready_mono)
                    avg_recent_cores = sum(recent_cores) / len(recent_cores)
                    atlas_done = expected_atlas_pages == 0 or upgraded_atlas_pages >= expected_atlas_pages

                    if since_title >= 10.0 and quiet_sec >= 8.0 and atlas_done and avg_recent_cores < 2.0:
                        print(
                            f"[bake] completed: files={last_bc_stats[0]}, size={last_bc_stats[1] / (1024*1024):.1f} MiB, "
                            f"atlas={upgraded_atlas_pages}/{expected_atlas_pages}, "
                            f"bakeSec={((last_activity_mono or now_mono) - title_ready_mono):.2f}s"
                        )
                        os.killpg(proc.pid, signal.SIGTERM)
                        try:
                            proc.wait(timeout=15)
                        except subprocess.TimeoutExpired:
                            os.killpg(proc.pid, signal.SIGKILL)
                        break

                if proc.poll() is not None:
                    break
                if now_mono - spawn_mono > timeout_sec:
                    timed_out = True
                    os.killpg(proc.pid, signal.SIGTERM)
                    try:
                        proc.wait(timeout=10)
                    except subprocess.TimeoutExpired:
                        os.killpg(proc.pid, signal.SIGKILL)
                    break
                time.sleep(1.0)
        finally:
            ACTIVE_CHILD_PGID = None
            if proc.poll() is None:
                os.killpg(proc.pid, signal.SIGKILL)
                proc.wait()

    if log_file.exists():
        shutil.copy2(log_file, run_out_dir / "starsector.log")

    bake_sec = round((last_activity_mono - title_ready_mono), 3) if (title_ready_mono and last_activity_mono) else None
    result = {
        "target": target,
        "phase": "bake",
        "timedOut": timed_out,
        "bakeWallSec": bake_sec,
        "bcFileCount": last_bc_stats[0],
        "bcTotalMb": round(last_bc_stats[1] / (1024.0 * 1024.0), 1),
        "atlasPagesQueued": expected_atlas_pages,
        "atlasPagesUpgraded": upgraded_atlas_pages,
    }
    (run_out_dir / "run-result.json").write_text(
        json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
    )
    return result


def collect_sectorbench_report(
    bench_dir: Path,
    mission: str,
    spawn_wall_ms: int,
    run_out_dir: Path,
) -> dict[str, Any] | None:
    common_dir = bench_dir / "saves" / "common"
    if not common_dir.is_dir():
        return None
    pattern = f"sectorbench_{mission}_*.json.data"
    candidates = sorted(common_dir.glob(pattern), key=lambda p: p.stat().st_mtime, reverse=True)
    min_mtime = (spawn_wall_ms / 1000.0) - 5.0
    for json_file in candidates:
        try:
            if json_file.stat().st_mtime < min_mtime:
                continue
            shutil.copy2(json_file, run_out_dir / "sectorbench-report.json")
            txt_file = json_file.with_name(json_file.name.replace(".json.data", ".txt.data"))
            if txt_file.is_file():
                shutil.copy2(txt_file, run_out_dir / "sectorbench-report.txt")
            parsed = json.loads(json_file.read_text(encoding="utf-8"))
            return {
                "reportId": parsed.get("reportId"),
                "missionId": parsed.get("missionId"),
                "rosterPoolSize": parsed.get("rosterPoolSize"),
                "overallFrames": parsed.get("overallFrames"),
                "overallEntities": parsed.get("overallEntities"),
                "resources": parsed.get("resources"),
                "validity": parsed.get("validity"),
            }
        except (OSError, json.JSONDecodeError) as exc:
            print(f"[warn] 读取 SectorBench 报告 {json_file} 失败: {exc}", file=sys.stderr)
    return None


def collect_environment(
    java_bin: Path,
    bench_dir: Path,
    mission: str,
    resolution: str,
    warmup_sec: int,
    measure_sec: int,
    gc_overrides: dict[str, str],
) -> dict[str, Any]:
    def cmd_out(cmd: list[str]) -> str:
        try:
            return subprocess.check_output(cmd, stderr=subprocess.STDOUT, text=True).strip()
        except Exception:
            return "unknown"

    cpu_model = "unknown"
    cpu_cores = os.cpu_count() or 1
    lscpu_env = {**os.environ, "LC_ALL": "C"}
    try:
        lscpu = subprocess.check_output(["lscpu"], stderr=subprocess.STDOUT, text=True, env=lscpu_env).strip()
    except Exception:
        lscpu = ""
    for line in lscpu.splitlines():
        if "Model name" in line or "型号名称" in line:
            parts = re.split(r"[:：]", line, maxsplit=1)
            if len(parts) == 2:
                cpu_model = parts[1].strip()
            break

    mem_total_gb = 0.0
    try:
        for line in Path("/proc/meminfo").read_text(encoding="utf-8").splitlines():
            if line.startswith("MemTotal:"):
                mem_total_gb = round(int(line.split()[1]) / (1024.0 * 1024.0), 1)
                break
    except OSError:
        pass

    gpu_renderer = "unknown"
    gl_version = "unknown"
    glx = cmd_out(["glxinfo", "-B"])
    for line in glx.splitlines():
        if line.strip().startswith("OpenGL renderer string:"):
            gpu_renderer = line.split(":", 1)[1].strip()
        elif line.strip().startswith("OpenGL core profile version string:"):
            gl_version = line.split(":", 1)[1].strip()

    java_ver = (cmd_out([str(java_bin), "-version"]).splitlines() or ["unknown"])[0]
    os_name = "Linux"
    try:
        for line in Path("/etc/os-release").read_text(encoding="utf-8").splitlines():
            if line.startswith("PRETTY_NAME="):
                os_name = line.split("=", 1)[1].strip().strip('"')
                break
    except OSError:
        pass

    kernel = cmd_out(["uname", "-r"])
    base_mods_path = bench_dir / "mods" / "enabled_mods.base.json"
    if not base_mods_path.exists():
        base_mods_path = bench_dir / "mods" / "enabled_mods.json"
    enabled_mods = json.loads(base_mods_path.read_text(encoding="utf-8"))["enabledMods"]

    glib_version = "unknown"
    glib_info = bench_dir / "mods" / "GraphicsLib" / "mod_info.json"
    if glib_info.is_file():
        m_gl = re.search(r'"version"\s*:\s*"([^"]+)"', glib_info.read_text(encoding="utf-8", errors="ignore"))
        if m_gl:
            glib_version = m_gl.group(1)

    sso_mods_dir = bench_dir / "ssoptimizer" / "mods"
    sso_mods = sorted(p.name for p in sso_mods_dir.glob("*.jar")) if sso_mods_dir.is_dir() else []

    return {
        "timestamp": datetime.now().isoformat(timespec="seconds"),
        "cpu": f"{cpu_model} ({cpu_cores} logical threads)",
        "logicalThreads": cpu_cores,
        "memoryGiB": mem_total_gb,
        "gpu": gpu_renderer,
        "opengl": gl_version,
        "os": f"{os_name} (Linux {kernel})",
        "displaySession": os.environ.get("XDG_SESSION_TYPE", "unknown"),
        "jre": java_ver,
        "jvmHeapGc": "-Xms4g -Xmx12g, ZGC",
        "gcOverrides": gc_overrides,
        "gameVersion": "Starsector 0.98a-RC8",
        "modCount": len(enabled_mods),
        "graphicsLibVersion": glib_version,
        "ssoMods": sso_mods,
        "mission": mission,
        "resolution": f"{resolution}, 窗口化, vsync=false, fps上限=1000, sound=false",
        "combatWindow": f"预热 {warmup_sec}s + 采样 {measure_sec}s",
        "prepMetrics": load_prep_metrics(bench_dir),
    }


def format_markdown_report(
    env: dict[str, Any],
    results: dict[str, dict[str, Any]],
    targets_order: list[str],
) -> str:
    threads = max(1, int(env["logicalThreads"]))
    active_targets = [t for t in targets_order if t in results]
    header_cols = " | ".join(TARGET_LABELS.get(t, t) for t in active_targets)
    sep_cols = " | ".join("---:" for _ in active_targets)

    lines = [
        f"# Starsector 0.98a-RC8 综合性能基准测试报告（SSOptimizer {SSO_VERSION} 对比社区主流方案）",
        "",
        "## 测试环境",
        "",
        f"- **测试时间**：{env['timestamp']}",
        f"- **CPU**：{env['cpu']}",
        f"- **内存**：{env['memoryGiB']} GiB",
        f"- **显卡 / 驱动**：{env['gpu']}（{env['opengl']}）",
        f"- **操作系统**：{env['os']}（{env['displaySession']}）",
        f"- **Java 运行时**：{env['jre']}（统一 `{env['jvmHeapGc']}`）",
        f"- **游戏与模组**：{env['gameVersion']}，基础启用 **{env['modCount']}** 个模组（含 GraphicsLib {env.get('graphicsLibVersion', 'unknown')}）",
        f"- **场景与画面**：{env['mission']}，{env['resolution']}，{env['combatWindow']}",
        "",
        "## 核心指标对比",
        "",
        f"| 指标 | {header_cols} |",
        f"| --- | {sep_cols} |",
    ]

    def g(target: str, phase: str, *keys: str, default: Any = None) -> Any:
        cur: Any = results.get(target, {}).get(phase, {})
        for k in keys:
            if not isinstance(cur, dict):
                return default
            cur = cur.get(k)
        return default if cur is None else cur

    def fmt_s(v: Any) -> str:
        return f"{v:.2f} s" if isinstance(v, (int, float)) else "N/A"

    def fmt_fps(v: Any) -> str:
        return f"{v:.1f} FPS" if isinstance(v, (int, float)) else "N/A"

    def fmt_ms(v: Any) -> str:
        return f"{v:.2f} ms" if isinstance(v, (int, float)) else "N/A"

    def fmt_cpu(cores: Any) -> str:
        if not isinstance(cores, (int, float)):
            return "N/A"
        sys_pct = (cores / threads) * 100.0
        return f"{cores:.2f} 核 ({sys_pct:.1f}%)"

    def fmt_gib(v: Any) -> str:
        return f"{v / 1024.0:.2f} GiB" if isinstance(v, (int, float)) else "N/A"

    def fmt_mib_or_gib(v: Any) -> str:
        if not isinstance(v, (int, float)):
            return "N/A"
        return f"{v / 1024.0:.2f} GiB" if v >= 1024.0 else f"{v:.0f} MiB"

    rows = [
        ("首次启动耗时（冷缓存）", lambda t: fmt_s(g(t, "cold", "startup", "wallSec"))),
        ("二次启动耗时（热缓存）", lambda t: fmt_s(g(t, "warm", "startup", "wallSec"))),
        ("启动期峰值物理内存 (RSS)", lambda t: fmt_gib(g(t, "warm", "startup", "peakRssMb"))),
        ("启动期峰值显存 (VRAM)", lambda t: fmt_mib_or_gib(g(t, "warm", "startup", "peakVramMb"))),
        ("战斗平均帧率 (Avg)", lambda t: fmt_fps(g(t, "warm", "summary", "avgFps"))),
        ("战斗中位帧率 (P50)", lambda t: fmt_fps(g(t, "warm", "summary", "medianFps"))),
        ("战斗 1% Low 帧率", lambda t: fmt_fps(g(t, "warm", "summary", "p1LowFps"))),
        ("战斗 0.1% Low 帧率", lambda t: fmt_fps(g(t, "warm", "summary", "p01LowFps"))),
        ("战斗平均帧时间", lambda t: fmt_ms(g(t, "warm", "summary", "avgFrameMs"))),
        ("战斗 P95 / P99 帧时间", lambda t: (
            f"{g(t, 'warm', 'summary', 'p95FrameMs'):.2f} / {g(t, 'warm', 'summary', 'p99FrameMs'):.2f} ms"
            if isinstance(g(t, "warm", "summary", "p95FrameMs"), (int, float))
            and isinstance(g(t, "warm", "summary", "p99FrameMs"), (int, float))
            else "N/A"
        )),
        ("战斗期 CPU 占用（均核）", lambda t: fmt_cpu(g(t, "warm", "combatSys", "avgCores"))),
        ("战斗期峰值物理内存 (RSS)", lambda t: fmt_gib(g(t, "warm", "combatSys", "peakRssMb"))),
        ("战斗期峰值显存 (VRAM)", lambda t: fmt_mib_or_gib(g(t, "warm", "combatSys", "peakVramMb"))),
        ("战斗期峰值 GTT", lambda t: fmt_mib_or_gib(g(t, "warm", "combatSys", "peakGttMb"))),
    ]

    for label, fn in rows:
        vals = " | ".join(fn(t) for t in active_targets)
        lines.append(f"| {label} | {vals} |")

    prep = env.get("prepMetrics") or {}
    sso_bake = results.get("sso_bc", {}).get("bake") or results.get("sso", {}).get("bake")
    if prep or sso_bake:
        lines.append("")
        lines.append("## 前置预处理与后台烘焙耗时")
        lines.append("")
        if "vramOptimizerBakeSec" in prep:
            lines.append(
                f"- **VramOptimizer 离线 DDSCreator 烘焙**：{prep['vramOptimizerBakeSec']:.2f} s"
                f"（产物 {prep.get('vramOptimizerCacheMb', 'N/A')} MiB）"
            )
        if "hypernovaManifestSec" in prep:
            lines.append(f"- **Hypernova 离线生成 manifest**：{prep['hypernovaManifestSec']:.2f} s")
        if "starcoreJarConvertSec" in prep:
            lines.append(f"- **StarCore 离线改写 starfarer_obf.jar**：{prep['starcoreJarConvertSec']:.2f} s")
        if isinstance(sso_bake, dict) and sso_bake.get("bakeWallSec") is not None:
            lines.append(
                f"- **SSOptimizer {SSO_VERSION} 游戏内后台自动烘焙**：{sso_bake['bakeWallSec']:.2f} s"
                f"（不阻塞启动；生成 {sso_bake.get('bcFileCount', 0)} 份缓存，{sso_bake.get('bcTotalMb', 0)} MiB，"
                f"图集页原地升级 {sso_bake.get('atlasPagesUpgraded', 0)}/{sso_bake.get('atlasPagesQueued', 0)}）"
            )

    lines.append("")
    lines.append("## GraphicsLib 内置统计交叉核对（末条记录）")
    lines.append("")
    for t in active_targets:
        gl_list = g(t, "warm", "graphicsLibStats", default=[])
        if gl_list:
            last = gl_list[-1]
            lines.append(
                f"- **{TARGET_LABELS.get(t, t)}**：平均帧率 {last['glAvgFps']:.1f}，最低帧率 {last['glMinFps']:.1f}，"
                f"帧时间波动 {last['glStdevMs']:.2f}ms，游戏速度 {last['glGameSpeedPct']:.1f}%，战场规模 {last['glBattleSize']}"
            )
        else:
            lines.append(f"- **{TARGET_LABELS.get(t, t)}**：未捕获到 GraphicsLib 周期统计行")

    lines.append("")
    return "\n".join(lines)


def env_path(var_name: str) -> Path | None:
    value = os.environ.get(var_name, "").strip()
    return Path(value) if value else None


def resolve_java_bin(explicit: Path | None, source_game: Path | None, bench_dir: Path) -> Path:
    if explicit is not None:
        return explicit
    candidates: list[Path] = []
    if source_game is not None:
        candidates.append(source_game / "zulu25_linux" / "bin" / "java")
    candidates.append(bench_dir / "zulu25_linux" / "bin" / "java")
    java_home = os.environ.get("JAVA_HOME", "").strip()
    if java_home:
        candidates.append(Path(java_home) / "bin" / "java")
    which_java = shutil.which("java")
    if which_java:
        candidates.append(Path(which_java))
    for candidate in candidates:
        if candidate.is_file():
            return candidate
    raise SystemExit(f"未找到可用 Java 25 可执行文件，请通过 --java-bin 或环境变量 {ENV_JAVA_BIN} / JAVA_HOME 指定")


def parse_gc_overrides(items: list[str]) -> dict[str, str]:
    overrides: dict[str, str] = {}
    for item in items:
        if "=" not in item:
            raise SystemExit(f"--gc-override 格式应为 target=gc（如 starcore_full=shenandoah），收到: {item}")
        target, gc = item.split("=", 1)
        target = target.strip()
        gc = gc.strip().lower()
        if target not in ALL_TARGETS:
            raise SystemExit(f"未知目标: {target}")
        if gc not in GC_FLAG_MAP:
            raise SystemExit(f"不支持的 GC: {gc}（可选: {', '.join(GC_FLAG_MAP)}）")
        overrides[target] = gc
    return overrides


def main() -> int:
    parser = argparse.ArgumentParser(description="Run Starsector 6-way automated benchmark")
    parser.add_argument("--bench-dir", type=Path, default=env_path(ENV_BENCH_DIR))
    parser.add_argument("--source-game", type=Path, default=env_path(ENV_SOURCE_GAME))
    parser.add_argument("--fr-bench", type=Path, default=env_path(ENV_FR_BENCH))
    parser.add_argument("--dev-dir", type=Path, default=DEFAULT_DEV_DIR)
    parser.add_argument("--sso-staged", type=Path, default=SSO_STAGED_DIR)
    parser.add_argument("--sso-mods-staged", type=Path, default=SSO_MODS_STAGED_DIR)
    parser.add_argument("--java-bin", type=Path, default=env_path(ENV_JAVA_BIN))
    parser.add_argument("--targets", nargs="+", default=ALL_TARGETS, choices=ALL_TARGETS)
    parser.add_argument("--gc-override", action="append", default=[], help="单独覆盖某组 GC，如 starcore_full=shenandoah")
    parser.add_argument("--mission", default="gl_benchmark")
    parser.add_argument("--res", default="1920x1080")
    parser.add_argument("--warmup-sec", type=int, default=20)
    parser.add_argument("--measure-sec", type=int, default=60)
    parser.add_argument("--timeout-sec", type=int, default=480)
    parser.add_argument("--bake-timeout-sec", type=int, default=600)
    parser.add_argument("--out-dir", type=Path, default=None)
    parser.add_argument("--only-mods", nargs="+", default=None, help="仅拷贝并启用指定的基础模组 ID 列表")
    parser.add_argument("--battle-size", type=int, default=None, help="覆写隔离目录的 gl_benchmark 初始显示战场规模（如 1000）")
    parser.add_argument("--skip-setup", action="store_true")
    parser.add_argument("--skip-cold", action="store_true", help="跳过冷启动与后台烘焙阶段，仅采集战斗数据")
    parser.add_argument("--setup-only", action="store_true")
    parser.add_argument("--skip-sso-bake", action="store_true")
    parser.add_argument("--fix-case", action="store_true")
    parser.add_argument("--resume", action="store_true")
    parser.add_argument("--continue-on-error", action="store_true", help="某阶段报错后不中止，继续执行后续目标")
    args = parser.parse_args()

    signal.signal(signal.SIGTERM, _handle_termination_signal)
    signal.signal(signal.SIGINT, _handle_termination_signal)

    if args.bench_dir is None:
        parser.error(f"必须通过 --bench-dir 或环境变量 {ENV_BENCH_DIR} 指定基准游戏目录")
    if not args.skip_setup:
        if args.source_game is None:
            parser.error(f"未启用 --skip-setup 时必须指定 --source-game 或 {ENV_SOURCE_GAME}")
        if args.fr_bench is None:
            parser.error(f"未启用 --skip-setup 时必须指定 --fr-bench 或 {ENV_FR_BENCH}")

    gc_overrides = parse_gc_overrides(args.gc_override)
    java_bin = resolve_java_bin(args.java_bin, args.source_game, args.bench_dir)

    if not AGENT_JAR.exists():
        subprocess.check_call([str(BENCH_TOOLS_DIR / "build_agent.sh")])

    if not args.skip_setup:
        setup_bench_env(
            args.bench_dir,
            args.source_game,
            args.fr_bench,
            args.sso_staged,
            args.dev_dir,
            java_bin,
            only_mods=args.only_mods,
            battle_size=args.battle_size,
            sso_mods_staged=args.sso_mods_staged,
        )
    elif args.fix_case:
        alias_count = fix_linux_case_aliases(args.bench_dir)
        print(f"[setup] created {alias_count} additional Linux case-compatibility aliases")
    if args.setup_only:
        return 0

    run_stamp = datetime.now().strftime("%Y%m%d_%H%M%S")
    out_root = (args.out_dir or (REPO_ROOT / ".dev" / "bench-results" / run_stamp)).resolve()
    out_root.mkdir(parents=True, exist_ok=True)

    duration_sec = args.warmup_sec + args.measure_sec
    env_info = collect_environment(java_bin, args.bench_dir, args.mission, args.res, args.warmup_sec, args.measure_sec, gc_overrides)
    all_results: dict[str, dict[str, Any]] = {}
    existing_report_path = out_root / "report.json"
    if existing_report_path.exists():
        try:
            existing_report = json.loads(existing_report_path.read_text(encoding="utf-8"))
            if isinstance(existing_report.get("results"), dict):
                all_results.update(existing_report["results"])
        except (OSError, json.JSONDecodeError) as exc:
            print(f"[warn] 无法解析已有报告 {existing_report_path}: {exc}", file=sys.stderr)
            if args.resume:
                print("[error] --resume 模式下拒绝覆盖损坏的 report.json，请检查后重试", file=sys.stderr)
                return 1

    def save_checkpoint() -> None:
        env_info["prepMetrics"] = load_prep_metrics(args.bench_dir)
        report = {"environment": env_info, "results": all_results}
        (out_root / "report.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")

    had_failure = False
    for target in args.targets:
        prev = all_results.get(target, {})
        target_res: dict[str, Any] = dict(prev) if (args.resume and isinstance(prev, dict)) else {}
        gc_name = gc_overrides.get(target, "zgc")

        # Phase 1: Cold startup
        if args.skip_cold:
            print(f"[skip] target={target} phase=cold skipped (--skip-cold)")
        elif args.resume and is_phase_success("cold", target_res.get("cold")):
            print(f"[skip] target={target} phase=cold already succeeded")
        else:
            cold_dir = out_root / target / "cold"
            target_res["cold"] = run_single(
                target=target,
                phase_name="cold",
                bench_dir=args.bench_dir,
                java_bin=java_bin,
                run_out_dir=cold_dir,
                mission=args.mission,
                resolution=args.res,
                warmup_sec=args.warmup_sec,
                duration_sec=duration_sec,
                startup_only=True,
                timeout_sec=args.timeout_sec,
                clear_cache=True,
                gc_name=gc_name,
            )
            all_results[target] = target_res
            save_checkpoint()
            if not is_phase_success("cold", target_res["cold"]):
                had_failure = True
                print_failure_diagnostics(cold_dir, target_res["cold"])
                if not args.continue_on_error:
                    print(f"[abort] 检测到 {target}/cold 失败并已保存断点到 {out_root / 'report.json'}，修复后可用 --resume 继续", file=sys.stderr)
                    return 1
                continue
            time.sleep(2)

        # Phase 1.5 (SSO BC7): 等待后台多线程 BC7 压缩与 8K 图集页升级全部完成
        if target == "sso_bc" and not args.skip_sso_bake and not args.skip_cold:
            if args.resume and is_phase_success("bake", target_res.get("bake")):
                print(f"[skip] target={target} phase=bake already succeeded")
            else:
                bake_dir = out_root / target / "bake"
                target_res["bake"] = run_sso_background_bake(
                    target=target,
                    bench_dir=args.bench_dir,
                    java_bin=java_bin,
                    run_out_dir=bake_dir,
                    mission=args.mission,
                    resolution=args.res,
                    timeout_sec=args.bake_timeout_sec,
                    gc_name=gc_name,
                )
                all_results[target] = target_res
                save_checkpoint()
                if not is_phase_success("bake", target_res["bake"]):
                    had_failure = True
                    print_failure_diagnostics(bake_dir, target_res["bake"])
                    if not args.continue_on_error:
                        print(f"[abort] 检测到 {target}/bake 失败并已保存断点到 {out_root / 'report.json'}，修复后可用 --resume 继续", file=sys.stderr)
                        return 1
                    continue
                time.sleep(2)

        # Phase 2: Warm startup + Combat benchmark
        if args.resume and is_phase_success("warm", target_res.get("warm")):
            print(f"[skip] target={target} phase=warm already succeeded")
        else:
            warm_dir = out_root / target / "warm"
            target_res["warm"] = run_single(
                target=target,
                phase_name="warm",
                bench_dir=args.bench_dir,
                java_bin=java_bin,
                run_out_dir=warm_dir,
                mission=args.mission,
                resolution=args.res,
                warmup_sec=args.warmup_sec,
                duration_sec=duration_sec,
                startup_only=False,
                timeout_sec=args.timeout_sec,
                clear_cache=False,
                gc_name=gc_name,
            )
            all_results[target] = target_res
            save_checkpoint()
            if not is_phase_success("warm", target_res["warm"]):
                had_failure = True
                print_failure_diagnostics(warm_dir, target_res["warm"])
                if not args.continue_on_error:
                    print(f"[abort] 检测到 {target}/warm 失败并已保存断点到 {out_root / 'report.json'}，修复后可用 --resume 继续", file=sys.stderr)
                    return 1
            time.sleep(2)

    save_checkpoint()
    md = format_markdown_report(env_info, all_results, ALL_TARGETS)
    (out_root / "report.md").write_text(md, encoding="utf-8")

    print("\n" + "=" * 72)
    print(md)
    print("=" * 72)
    print(f"[report] saved to {out_root / 'report.md'}")
    return 1 if had_failure else 0


if __name__ == "__main__":
    sys.exit(main())
