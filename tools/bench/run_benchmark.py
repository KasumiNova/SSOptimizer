#!/usr/bin/env python3
"""
SSOptimizer 与社区主流优化方案自动化基准测试编排脚本。

在独立隔离的游戏基准目录中，以一致的模组集、JVM 堆/GC 参数、分辨率与基准战役依次评测最多 8 组方案：
  1. vanilla        : 原版 (Starsector 0.98a-RC8)
  2. fr             : FastRender v1.0.10
  3. fr_vopt        : FastRender v1.0.10 + VramOptimizer v1.0.51
  4. fr_vopt_hn     : FastRender + VramOptimizer + Hypernova v1.9.10
  5. starcore_only  : 星核引擎 v0.62.0 (独立)
  6. starcore_full  : 星核引擎 v0.62.0 满配整合 (StarCore + FR + VramOpt + Hypernova)
  7. sso            : SSOptimizer (单一安装包，默认无损配置)
  8. sso_bc         : SSOptimizer (开启后台 BC7 纹理压缩)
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
from typing import Any, Callable

BENCH_TOOLS_DIR = Path(__file__).resolve().parent
if str(BENCH_TOOLS_DIR) not in sys.path:
    sys.path.insert(0, str(BENCH_TOOLS_DIR))

import bench_common as bc  # noqa: E402
from bench_common import (  # noqa: E402
    DEFAULT_DEV_DIR,
    ENV_BENCH_DIR,
    ENV_FR_BENCH,
    ENV_JAVA_BIN,
    ENV_SOURCE_GAME,
    GC_FLAG_MAP,
    REPO_ROOT,
    collect_environment,
    detect_sso_version,
    env_path,
    load_prep_metrics,
    parse_events,
    parse_graphicslib_stats,
    read_sysfs_vram_mb,
    resolve_java_bin,
    sample_tree,
    save_prep_metrics,
    slice_sys_metrics,
)

AGENT_JAR = BENCH_TOOLS_DIR / "build" / "bench-agent.jar"
SSO_STAGED_DIR = REPO_ROOT / "build" / "standalone" / "linux" / "obf" / "ssoptimizer"
SSO_MODS_STAGED_DIR = REPO_ROOT / "build" / "distributions" / "sso-mods"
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

COMMON_JVM_BASE_FLAGS = [
    "-Xms4g", "-Xmx12g", "-Xss4096k",
    "-XX:+UnlockDiagnosticVMOptions", "-XX:+UnlockExperimentalVMOptions",
    "-XX:+TieredCompilation", "-XX:+AlwaysPreTouch", "-XX:+ParallelRefProcEnabled",
    "-XX:ReservedCodeCacheSize=512m", "-XX:CompilerDirectivesFile=compiler_directives.txt",
    "-XX:-BytecodeVerificationLocal", "-XX:-BytecodeVerificationRemote",
    "-Djdk.xml.maxElementDepth=10000", "-Djava.library.path=native/linux",
    "-Djava.util.Arrays.useLegacyMergeSort=true", "--enable-preview",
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
    "janino.jar", "commons-compiler.jar", "commons-compiler-jdk.jar",
    "starfarer.api.jar", "starfarer_obf.jar", "jogg-0.0.7.jar", "jorbis-0.0.15.jar",
    "json.jar", "lwjgl.jar", "jinput.jar", "log4j-1.2.9.jar", "lwjgl_util.jar",
    "fs.sound_obf.jar", "fs.common_obf.jar", "xstream-1.4.21.jar",
    "mxparser-1.2.2.jar", "xmlpull-1.1.3.1.jar", "txw2-3.0.2.jar",
    "jaxb-api-2.4.0-b180830.0359.jar", "webp-imageio-0.1.6.jar",
]

CORE_FILES = [
    *VANILLA_CLASSPATH,
    "compiler_directives.txt",
    "log4j.properties",
    "native",
]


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
                    jar_index[full.relative_to(mod_dir).as_posix().lower()] = full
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


def sync_enabled_mods(target: str, bench_dir: Path) -> list[str]:
    mods_dir = bench_dir / "mods"
    base_path = mods_dir / "enabled_mods.base.json"
    enabled_path = mods_dir / "enabled_mods.json"
    if not base_path.exists():
        shutil.copy2(enabled_path, base_path)

    dds_live = mods_dir / "DDSCache"
    dds_stash = bench_dir / ".DDSCache_stash"
    need_dds = "VramOptimizer" in TARGET_EXTRA_MODS.get(target, [])
    if need_dds and not dds_live.exists() and dds_stash.exists():
        dds_stash.rename(dds_live)
    elif not need_dds and dds_live.exists() and not dds_stash.exists():
        dds_live.rename(dds_stash)

    base_mods = list(json.loads(base_path.read_text(encoding="utf-8")).get("enabledMods", []))
    merged = list(base_mods)
    for mod_id in TARGET_EXTRA_MODS.get(target, []):
        if mod_id not in merged:
            merged.append(mod_id)
    enabled_path.write_text(json.dumps({"enabledMods": merged}, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    return merged


def install_competitor_packages(bench_dir: Path, dev_dir: Path, java_bin: Path) -> dict[str, Any]:
    metrics = load_prep_metrics(bench_dir)
    mods_dir = bench_dir / "mods"
    core_dir = bench_dir / "starsector-core"
    comp_dir = bench_dir / "competitors"
    comp_dir.mkdir(parents=True, exist_ok=True)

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
            shutil.copy2((core_dir / "starfarer_obf.jar").resolve(), patched_jar)
            print("[setup] running StarCore galaxy-converter.jar patch --profile all")
            t0 = time.monotonic()
            proc = subprocess.run(
                [str(java_bin), "-jar", str(converter_jar), "patch", "--jar", str(patched_jar), "--profile", "all"],
                capture_output=True, text=True,
            )
            elapsed = round(time.monotonic() - t0, 3)
            if proc.returncode != 0:
                print(proc.stdout)
                print(proc.stderr, file=sys.stderr)
                raise RuntimeError(f"StarCore converter failed with rc={proc.returncode}")
            print(proc.stdout.strip())
            metrics["starcoreJarConvertSec"] = elapsed

    manifest_probe_marker = bench_dir / ".hypernova_manifest_done"
    if hn_dst.exists() and not manifest_probe_marker.exists():
        sync_enabled_mods("vanilla", bench_dir)
        print("[setup] running Hypernova generate-manifest.sh for current mod list")
        t0 = time.monotonic()
        proc = subprocess.run(
            ["bash", str(hn_dst / "hypernova-tools" / "generate-manifest.sh")],
            cwd=str(hn_dst / "hypernova-tools"), capture_output=True, text=True,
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
    for d in (bench_dir, core_dir, mods_dir, bench_dir / "logs", bench_dir / "saves", bench_dir / "screenshots"):
        d.mkdir(parents=True, exist_ok=True)

    fr_core = fr_bench / "starsector-core"
    game_lib_dir = sso_staged / "game-lib"
    for name in CORE_FILES:
        target = None
        for base in (source_game, game_lib_dir, fr_core):
            candidate = base / name
            if candidate.exists() and candidate.resolve().exists():
                target = candidate.resolve()
                break
        if target is None:
            raise FileNotFoundError(f"Missing required core asset: {name}")
        ensure_symlink(core_dir / name, target)

    fr_jar_src = fr_core / "fr.jar"
    if not fr_jar_src.exists():
        raise FileNotFoundError(f"Missing fr.jar at {fr_jar_src}")
    shutil.copy2(fr_jar_src, core_dir / "fr.jar")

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
            internal_bs = battle_size + 200
            mtxt = gl_mission.read_text(encoding="utf-8")
            mtxt_new = re.sub(
                r"private\s+int\s+battleSize\s*=\s*\d+;",
                f"private int battleSize = {internal_bs};",
                mtxt, count=1,
            )
            if mtxt_new == mtxt:
                raise RuntimeError(f"Failed to patch battleSize in {gl_mission}")
            gl_mission.write_text(mtxt_new, encoding="utf-8")
            gl_jar = gl_dir / "jars" / "Graphics.jar"
            javac_bin = java_bin.with_name("javac")
            jar_bin = java_bin.with_name("jar")
            if gl_jar.is_file() and javac_bin.is_file() and jar_bin.is_file():
                cp_jars = [str(p) for p in core_dir.glob("*.jar")] + [str(p) for p in mods_dir.glob("*/jars/*.jar")]
                with tempfile.TemporaryDirectory(prefix="sso-gl-mission-") as tmp_dir:
                    subprocess.check_call([
                        str(javac_bin), "--release", "8", "-cp", ":".join(cp_jars), "-d", tmp_dir, str(gl_mission),
                    ])
                    subprocess.check_call([str(jar_bin), "uf", str(gl_jar), "-C", tmp_dir, "data/missions/gl_benchmark"])
            print(f"[setup] patched gl_benchmark initial battleSize={internal_bs} (display={battle_size})")

    alias_count = fix_linux_case_aliases(bench_dir)
    print(f"[setup] created {alias_count} Linux case-compatibility file aliases in bench mods")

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

    install_competitor_packages(bench_dir, dev_dir, java_bin)
    print("[setup] benchmark environment ready")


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
    bc.write_sso_jvm_args(
        work_dir,
        run_out_dir,
        mission,
        resolution,
        warmup_sec,
        duration_sec,
        gc_flags=(GC_FLAG_MAP[gc_name], "-XX:+ExplicitGCInvokesConcurrent"),
        startup_only=startup_only,
        exit_when_done=exit_when_done,
    )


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
        sso_cfg = {"schemaVersion": 2, "values": {"loading.texCompress": target == "sso_bc"}}
        (work_dir / "ssoptimizer.json").write_text(json.dumps(sso_cfg, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        write_sso_jvm_args(work_dir, run_out_dir, mission, resolution, warmup_sec, duration_sec, startup_only, exit_when_done, gc_name)
        return [str(sso_home / "launch.sh"), "--game", str(bench_dir)], bench_dir, env

    if target not in ("vanilla", "fr", "fr_vopt", "fr_vopt_hn", "starcore_only", "starcore_full"):
        raise ValueError(f"Unknown target: {target}")

    cmd = [str(java_bin), *COMMON_JVM_BASE_FLAGS, GC_FLAG_MAP[gc_name]]
    use_fr = target in ("fr", "fr_vopt", "fr_vopt_hn", "starcore_full")
    use_hn = target in ("fr_vopt_hn", "starcore_full")
    use_sc = target in ("starcore_only", "starcore_full")

    if use_sc:
        sc_agent = bench_dir / "mods" / "galaxy-kernel" / "agent" / "galaxy-kernel-agent.jar"
        sc_cfg = bench_dir / "mods" / "galaxy-kernel" / "config" / "combat_turbo.properties"
        cmd.append(f"-javaagent:{sc_agent}={sc_cfg}")
    if use_hn:
        hn_agent = bench_dir / "mods" / "hypernova_infinite_engine" / "jars" / "hypernova.agent.jar"
        cmd.extend(["-Dhypernova.fontHd=false", f"-javaagent:{hn_agent}"])
    if use_fr:
        cmd.extend(["-Dcom.genir.renderer.watchdog=0", f"-javaagent:{core_dir / 'fr.jar'}"])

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
        "-classpath", ":".join(cp),
        "com.fs.starfarer.StarfarerLauncher",
    ])
    return cmd, core_dir, env


def scan_dir_stats(directory: Path) -> tuple[int, int]:
    if not directory.is_dir():
        return 0, 0
    file_count = total_bytes = 0
    for root, _dirs, files in os.walk(directory):
        for fn in files:
            try:
                st = (Path(root) / fn).stat()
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
    print(
        f"\n[ERROR] target={res.get('target', '?')} phase={res.get('phase', '?')} "
        f"FAILED (rc={res.get('exitCode')}, timedOut={res.get('timedOut')})",
        file=sys.stderr,
    )
    for log_name in ("starsector.log", "process.log"):
        log_path = run_out_dir / log_name
        if not log_path.is_file():
            continue
        lines = log_path.read_text(encoding="utf-8", errors="replace").splitlines()
        err_idx = next(
            (i for i, line in enumerate(lines)
             if any(tok in line for tok in ("Exception", "Caused by:", " ERROR ", "FATAL", "VerifyError", "NoClassDefFoundError"))),
            None,
        )
        print(f"--- {log_path} ---", file=sys.stderr)
        snippet = lines[max(0, err_idx - 2) : min(len(lines), err_idx + 35)] if err_idx is not None else lines[-30:]
        print("\n".join(snippet), file=sys.stderr)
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
        target, bench_dir, java_bin, run_out_dir, mission, resolution,
        warmup_sec, duration_sec, startup_only, True, gc_name,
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
        proc = subprocess.Popen(cmd, cwd=str(cwd), env=env, stdout=log_fh, stderr=subprocess.STDOUT, start_new_session=True)
        ACTIVE_CHILD_PGID = proc.pid
        timed_out = False
        try:
            while True:
                now_ms = int(time.time() * 1000)
                tree_cpu, tree_rss, tree_vram, tree_gtt, snap = sample_tree(proc.pid, per_pid_max_cpu)
                samples.append({
                    "wallMs": now_ms,
                    "treeCpuSec": tree_cpu, "treeRssMb": tree_rss, "treeVramMb": tree_vram, "treeGttMb": tree_gtt,
                    "perPidRss": {pid: vals[1] for pid, vals in snap.items()},
                    "perPidVram": {pid: vals[2] for pid, vals in snap.items()},
                    "perPidGtt": {pid: vals[3] for pid, vals in snap.items()},
                })
                if proc.poll() is not None:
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
    game_pid = summary.get("pid") or (events["TITLE_READY"].get("pid") if "TITLE_READY" in events else None)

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
        result["startup"] = slice_sys_metrics(samples, spawn_wall_ms, int(events["TITLE_READY"]["wallMs"]), game_pid)
    if not startup_only and "COMBAT_MEASURE_START" in events and "COMBAT_END" in events:
        c_start = int(events["COMBAT_MEASURE_START"]["wallMs"])
        c_end = int(events["COMBAT_END"]["wallMs"])
        result["combatSys"] = slice_sys_metrics(samples, c_start, c_end, game_pid)
        result["graphicsLibStats"] = parse_graphicslib_stats(game_log_text)
        sb_data = collect_sectorbench_report(bench_dir, mission, spawn_wall_ms, run_out_dir)
        if sb_data is not None:
            result["sectorBench"] = sb_data

    (run_out_dir / "run-result.json").write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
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
    run_out_dir.mkdir(parents=True, exist_ok=True)
    sync_enabled_mods(target, bench_dir)
    for stale_name in ("events.jsonl", "bench-summary.json", "run-result.json", "starsector.log"):
        stale = run_out_dir / stale_name
        if stale.exists():
            stale.unlink()
    log_file = bench_dir / "logs" / "starsector.log"
    if log_file.exists():
        log_file.unlink()

    cmd, cwd, env = build_command(target, bench_dir, java_bin, run_out_dir, mission, resolution, 20, 80, True, False, gc_name)
    stdout_path = run_out_dir / "process.log"
    bc_dir = bench_dir / "ssoptimizer" / "work" / "cache" / "textures-bc"
    print(f"\n[run] target={target} phase=bake (waiting for background BC7 texture + atlas compression)")

    spawn_mono = time.monotonic()
    title_ready_mono: float | None = None
    last_activity_mono: float | None = None
    last_bc_stats = (0, 0)
    expected_atlas_pages = upgraded_atlas_pages = 0
    per_pid_max_cpu: dict[int, float] = {}
    prev_cpu_sec = 0.0
    prev_cpu_mono = spawn_mono
    recent_cores: list[float] = []
    timed_out = False

    atlas_queued_re = re.compile(r"舰船/武器图集页后台 BC7 压缩入队：(\d+)")
    atlas_upgraded_re = re.compile(r"图集页已原地升级为 BC7 压缩纹理")

    global ACTIVE_CHILD_PGID
    with open(stdout_path, "wb") as log_fh:
        proc = subprocess.Popen(cmd, cwd=str(cwd), env=env, stdout=log_fh, stderr=subprocess.STDOUT, start_new_session=True)
        ACTIVE_CHILD_PGID = proc.pid
        try:
            while True:
                now_mono = time.monotonic()
                tree_cpu, _rss, _vram, _gtt, _snap = sample_tree(proc.pid, per_pid_max_cpu)
                inst_cores = max(0.0, (tree_cpu - prev_cpu_sec) / max(0.05, now_mono - prev_cpu_mono))
                prev_cpu_sec, prev_cpu_mono = tree_cpu, now_mono
                recent_cores.append(inst_cores)
                if len(recent_cores) > 5:
                    recent_cores.pop(0)

                if title_ready_mono is None and "TITLE_READY" in parse_events(run_out_dir / "events.jsonl"):
                    title_ready_mono = last_activity_mono = now_mono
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
    (run_out_dir / "run-result.json").write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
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
    candidates = sorted(common_dir.glob(f"sectorbench_{mission}_*.json.data"), key=lambda p: p.stat().st_mtime, reverse=True)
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
            return {k: parsed.get(k) for k in ("reportId", "missionId", "rosterPoolSize", "overallFrames", "overallEntities", "resources", "validity")}
        except (OSError, json.JSONDecodeError) as exc:
            print(f"[warn] 读取 SectorBench 报告 {json_file} 失败: {exc}", file=sys.stderr)
    return None


def format_markdown_report(
    env: dict[str, Any],
    results: dict[str, dict[str, Any]],
    targets_order: list[str],
) -> str:
    threads = max(1, int(env["logicalThreads"]))
    active_targets = [t for t in targets_order if t in results]
    headers = [TARGET_LABELS.get(t, t) for t in active_targets]

    def g(target: str, phase: str, *keys: str, default: Any = None) -> Any:
        return bc.nested_get(results.get(target, {}).get(phase, {}), *keys, default=default)

    rows = [
        ("首次启动耗时（冷缓存）", lambda t: bc.fmt_s(g(t, "cold", "startup", "wallSec"))),
        ("二次启动耗时（热缓存）", lambda t: bc.fmt_s(g(t, "warm", "startup", "wallSec"))),
        ("启动期峰值物理内存 (RSS)", lambda t: bc.fmt_gib(g(t, "warm", "startup", "peakRssMb"))),
        ("启动期峰值显存 (VRAM)", lambda t: bc.fmt_mib_or_gib(g(t, "warm", "startup", "peakVramMb"))),
        ("战斗平均帧率 (Avg)", lambda t: bc.fmt_fps(g(t, "warm", "summary", "avgFps"))),
        ("战斗中位帧率 (P50)", lambda t: bc.fmt_fps(g(t, "warm", "summary", "medianFps"))),
        ("战斗 1% Low 帧率", lambda t: bc.fmt_fps(g(t, "warm", "summary", "p1LowFps"))),
        ("战斗 0.1% Low 帧率", lambda t: bc.fmt_fps(g(t, "warm", "summary", "p01LowFps"))),
        ("战斗平均帧时间", lambda t: bc.fmt_ms(g(t, "warm", "summary", "avgFrameMs"))),
        ("战斗 P95 / P99 帧时间", lambda t: bc.fmt_pair_ms(g(t, "warm", "summary", "p95FrameMs"), g(t, "warm", "summary", "p99FrameMs"))),
        ("战斗期 CPU 占用（均核）", lambda t: bc.fmt_cpu(g(t, "warm", "combatSys", "avgCores"), threads)),
        ("战斗期峰值物理内存 (RSS)", lambda t: bc.fmt_gib(g(t, "warm", "combatSys", "peakRssMb"))),
        ("战斗期峰值显存 (VRAM)", lambda t: bc.fmt_mib_or_gib(g(t, "warm", "combatSys", "peakVramMb"))),
        ("战斗期峰值 GTT", lambda t: bc.fmt_mib_or_gib(g(t, "warm", "combatSys", "peakGttMb"))),
    ]

    lines = bc.format_env_section(
        f"Starsector 0.98a-RC8 综合性能基准测试报告（SSOptimizer {SSO_VERSION} 对比社区主流方案）",
        env,
        f"统一 `{env['jvmHeapGc']}`",
    )
    lines.extend(bc.format_metrics_table(headers, active_targets, rows))

    prep = env.get("prepMetrics") or {}
    sso_bake = results.get("sso_bc", {}).get("bake") or results.get("sso", {}).get("bake")
    if prep or sso_bake:
        lines.extend(["", "## 前置预处理与后台烘焙耗时", ""])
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

    lines.extend(["", "## GraphicsLib 内置统计交叉核对（末条记录）", ""])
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


def parse_gc_overrides(items: list[str]) -> dict[str, str]:
    overrides: dict[str, str] = {}
    for item in items:
        if "=" not in item:
            raise SystemExit(f"--gc-override 格式应为 target=gc（如 starcore_full=shenandoah），收到: {item}")
        target, gc = (s.strip() for s in item.split("=", 1))
        gc = gc.lower()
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
            args.bench_dir, args.source_game, args.fr_bench, args.sso_staged, args.dev_dir, java_bin,
            only_mods=args.only_mods, battle_size=args.battle_size, sso_mods_staged=args.sso_mods_staged,
        )
    elif args.fix_case:
        alias_count = fix_linux_case_aliases(args.bench_dir)
        print(f"[setup] created {alias_count} additional Linux case-compatibility aliases")
    if args.setup_only:
        return 0

    out_root = (args.out_dir or (REPO_ROOT / ".dev" / "bench-results" / datetime.now().strftime("%Y%m%d_%H%M%S"))).resolve()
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
        (out_root / "report.json").write_text(
            json.dumps({"environment": env_info, "results": all_results}, ensure_ascii=False, indent=2) + "\n",
            encoding="utf-8",
        )

    had_failure = False

    def execute_phase(target: str, phase: str, target_res: dict[str, Any], runner: Callable[[Path], dict[str, Any]]) -> str:
        nonlocal had_failure
        if args.resume and is_phase_success(phase, target_res.get(phase)):
            print(f"[skip] target={target} phase={phase} already succeeded")
            return "ok"
        phase_dir = out_root / target / phase
        target_res[phase] = runner(phase_dir)
        all_results[target] = target_res
        save_checkpoint()
        if not is_phase_success(phase, target_res[phase]):
            had_failure = True
            print_failure_diagnostics(phase_dir, target_res[phase])
            if not args.continue_on_error:
                print(
                    f"[abort] 检测到 {target}/{phase} 失败并已保存断点到 {out_root / 'report.json'}，修复后可用 --resume 继续",
                    file=sys.stderr,
                )
                return "abort"
            return "failed"
        time.sleep(2)
        return "ok"

    for target in args.targets:
        prev = all_results.get(target, {})
        target_res: dict[str, Any] = dict(prev) if (args.resume and isinstance(prev, dict)) else {}
        gc_name = gc_overrides.get(target, "zgc")

        if args.skip_cold:
            print(f"[skip] target={target} phase=cold skipped (--skip-cold)")
        else:
            status = execute_phase(target, "cold", target_res, lambda d: run_single(
                target=target, phase_name="cold", bench_dir=args.bench_dir, java_bin=java_bin,
                run_out_dir=d, mission=args.mission, resolution=args.res, warmup_sec=args.warmup_sec,
                duration_sec=duration_sec, startup_only=True, timeout_sec=args.timeout_sec,
                clear_cache=True, gc_name=gc_name,
            ))
            if status == "abort":
                return 1
            if status == "failed":
                continue

        if target == "sso_bc" and not args.skip_sso_bake and not args.skip_cold:
            status = execute_phase(target, "bake", target_res, lambda d: run_sso_background_bake(
                target=target, bench_dir=args.bench_dir, java_bin=java_bin, run_out_dir=d,
                mission=args.mission, resolution=args.res, timeout_sec=args.bake_timeout_sec, gc_name=gc_name,
            ))
            if status == "abort":
                return 1
            if status == "failed":
                continue

        status = execute_phase(target, "warm", target_res, lambda d: run_single(
            target=target, phase_name="warm", bench_dir=args.bench_dir, java_bin=java_bin,
            run_out_dir=d, mission=args.mission, resolution=args.res, warmup_sec=args.warmup_sec,
            duration_sec=duration_sec, startup_only=False, timeout_sec=args.timeout_sec,
            clear_cache=False, gc_name=gc_name,
        ))
        if status == "abort":
            return 1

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
