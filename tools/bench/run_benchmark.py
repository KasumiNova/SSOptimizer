#!/usr/bin/env python3
"""
SSOptimizer 与社区主流优化方案自动化基准测试编排脚本（支持 Linux 与 Windows）。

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
import urllib.error
import urllib.request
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
    DEFAULT_HEAP_MAX,
    DEFAULT_HEAP_MIN,
    ENV_BENCH_DIR,
    ENV_FR_BENCH,
    ENV_JAVA_BIN,
    ENV_PACKAGES_DIR,
    ENV_SOURCE_GAME,
    GC_FLAG_MAP,
    REPO_ROOT,
    collect_environment,
    detect_host_interference,
    detect_sso_version,
    env_path,
    load_prep_metrics,
    parse_events,
    parse_graphicslib_stats,
    probe_java_major_version,
    read_sysfs_vram_mb,
    resolve_java_bin,
    sample_tree,
    save_prep_metrics,
    slice_sys_metrics,
    spawn_process_group,
    terminate_process_tree,
)

AGENT_JAR = BENCH_TOOLS_DIR / "build" / "bench-agent.jar"
SSO_STAGED_DIR = REPO_ROOT / "build" / "standalone" / ("windows" if bc.IS_WINDOWS else "linux") / "obf" / "ssoptimizer"
SSO_MODS_STAGED_DIR = REPO_ROOT / "build" / "distributions" / "sso-mods"
SSO_VERSION = detect_sso_version()

VOPT_DOWNLOAD_URLS = {
    "windows": "https://github.com/DeCEll-1/VramOptimizer/releases/latest/download/VramOptimizer-win-x64-sc.zip",
    "linux": "https://github.com/DeCEll-1/VramOptimizer/releases/latest/download/VramOptimizer-linux-x64-sc.zip",
}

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
    "native",
]

OPTIONAL_CORE_FILES = (
    "log4j.properties",
)

WIN_HARDLINK_EXTS = {
    ".png", ".jpg", ".jpeg", ".dds", ".ogg", ".wav", ".mp3", ".jar",
    ".fnt", ".ttf", ".otf", ".mp4", ".webm", ".bin", ".dll", ".so",
}

ACTIVE_CHILD_PROC: subprocess.Popen[Any] | None = None


def build_common_jvm_flags(heap_min: str = DEFAULT_HEAP_MIN, heap_max: str = DEFAULT_HEAP_MAX) -> list[str]:
    native_lib_dir = "native/windows" if bc.IS_WINDOWS else "native/linux"
    return [
        f"-Xms{heap_min}",
        f"-Xmx{heap_max}",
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
        f"-Djava.library.path={native_lib_dir}",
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


def parse_heap_size_gib(spec: str) -> float | None:
    m = re.match(r"^\s*(\d+(?:\.\d+)?)\s*([kmgKMG]?)\s*$", spec)
    if not m:
        return None
    val = float(m.group(1))
    unit = m.group(2).lower()
    if unit == "g":
        return val
    if unit == "m":
        return val / 1024.0
    if unit == "k":
        return val / (1024.0 * 1024.0)
    return val / (1024.0 ** 3)


def collect_search_dirs(packages_dir: Path | None, dev_dir: Path | None) -> list[Path]:
    raw = [
        packages_dir,
        BENCH_TOOLS_DIR / "packages",
        dev_dir,
        REPO_ROOT / "build" / "distributions",
    ]
    dirs: list[Path] = []
    seen: set[Path] = set()
    for p in raw:
        if p is None:
            continue
        rp = p.resolve()
        if rp.is_dir() and rp not in seen:
            seen.add(rp)
            dirs.append(rp)
    return dirs


def is_valid_zip(path: Path) -> bool:
    if not path.is_file():
        return False
    try:
        with zipfile.ZipFile(path) as zf:
            return len(zf.namelist()) > 0
    except (OSError, zipfile.BadZipFile):
        return False


def _package_sort_key(path: Path) -> tuple[tuple[int, ...], float]:
    nums = tuple(int(x) for x in re.findall(r"\d+", path.stem))
    try:
        mtime = path.stat().st_mtime
    except OSError:
        mtime = 0.0
    return nums, mtime


def find_latest_package(
    search_dirs: list[Path],
    patterns: list[str],
    *,
    require_valid_zip: bool = True,
) -> Path | None:
    for pattern in patterns:
        matches: list[Path] = []
        for directory in search_dirs:
            for item in directory.glob(pattern):
                if not item.is_file():
                    continue
                if require_valid_zip and not is_valid_zip(item):
                    continue
                matches.append(item)
        if matches:
            matches.sort(key=_package_sort_key, reverse=True)
            return matches[0]
    return None


def resolve_source_core_dir(source_game: Path) -> Path:
    nested = source_game / "starsector-core"
    if nested.is_dir():
        return nested
    return source_game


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


def _same_drive(a: Path, b: Path) -> bool:
    da = a.resolve().drive.lower()
    db = b.resolve().drive.lower()
    return bool(da) and da == db


def copy_dir_fast(src: Path, dst: Path) -> None:
    if dst.is_symlink():
        dst.unlink()
    elif dst.exists():
        shutil.rmtree(dst)

    if not bc.IS_WINDOWS:
        subprocess.check_call(["cp", "-aL", "--reflink=auto", str(src), str(dst)])
        return

    dst.mkdir(parents=True, exist_ok=True)
    same_vol = _same_drive(src, dst)
    for root, dirs, files in os.walk(src, followlinks=True):
        rel_root = Path(root).relative_to(src)
        dst_root = dst / rel_root
        dst_root.mkdir(parents=True, exist_ok=True)
        for d in dirs:
            (dst_root / d).mkdir(exist_ok=True)
        for fn in files:
            src_file = Path(root) / fn
            dst_file = dst_root / fn
            ext = src_file.suffix.lower()
            if same_vol and ext in WIN_HARDLINK_EXTS:
                try:
                    os.link(src_file, dst_file)
                    continue
                except OSError:
                    pass
            shutil.copy2(src_file, dst_file)


def place_core_asset(dst: Path, src: Path) -> None:
    if not bc.IS_WINDOWS:
        ensure_symlink(dst, src)
        return
    if src.is_dir():
        copy_dir_fast(src, dst)
        return
    if dst.is_symlink() or dst.is_file():
        dst.unlink()
    elif dst.is_dir():
        shutil.rmtree(dst)
    dst.parent.mkdir(parents=True, exist_ok=True)
    if _same_drive(src, dst.parent) and src.suffix.lower() in WIN_HARDLINK_EXTS:
        try:
            os.link(src, dst)
            return
        except OSError:
            pass
    shutil.copy2(src, dst)


def sync_dir_clean(src: Path, dst: Path, exclude_names: set[str] | None = None) -> None:
    excludes = exclude_names or set()
    dst.mkdir(parents=True, exist_ok=True)
    for item in list(dst.iterdir()):
        if item.name in excludes:
            continue
        if item.is_symlink() or item.is_file():
            item.unlink()
        elif item.is_dir():
            shutil.rmtree(item)
    for item in src.iterdir():
        if item.name in excludes:
            continue
        target = dst / item.name
        if item.is_dir():
            copy_dir_fast(item, target)
        else:
            shutil.copy2(item, target)


def fix_linux_case_aliases(bench_dir: Path) -> int:
    """扫描 bench mods 中的资源引用，为 Linux 大小写失配的贴图/音频自动建立零拷贝别名。"""
    if bc.IS_WINDOWS:
        return 0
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
        if enabled_path.exists():
            shutil.copy2(enabled_path, base_path)
        else:
            base_path.write_text(json.dumps({"enabledMods": []}, indent=2) + "\n", encoding="utf-8")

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


def _scan_installed_mod_ids(mods_dir: Path) -> dict[str, Path]:
    found: dict[str, Path] = {}
    if not mods_dir.is_dir():
        return found
    id_re = re.compile(r'"id"\s*:\s*"([^"]+)"')
    for sub in sorted(p for p in mods_dir.iterdir() if p.is_dir()):
        mi = sub / "mod_info.json"
        if not mi.is_file():
            continue
        m = id_re.search(mi.read_text(encoding="utf-8", errors="ignore"))
        if m:
            found[m.group(1)] = sub
    return found


def install_sso_runtime(
    bench_dir: Path,
    search_dirs: list[Path],
    sso_zip: Path | None,
    sso_staged: Path | None,
    sso_mods_staged: Path | None,
    source_game: Path | None,
) -> Path:
    sso_dst = bench_dir / "ssoptimizer"
    sso_dst.mkdir(parents=True, exist_ok=True)
    plat = "windows" if bc.IS_WINDOWS else "linux"

    chosen_zip = sso_zip
    if chosen_zip is None:
        chosen_zip = find_latest_package(
            search_dirs,
            [
                f"SSOptimizer-Standalone-*-{plat}-x64-obf-with-jdk.zip",
                f"SSOptimizer-Standalone-*-{plat}-x64-obf.zip",
            ],
        )

    bundled_mods_tmp: tempfile.TemporaryDirectory[str] | None = None
    bundled_mods_dir: Path | None = None
    try:
        if chosen_zip is not None and chosen_zip.is_file():
            print(f"[setup] 从发行包安装 SSOptimizer: {chosen_zip}")
            with tempfile.TemporaryDirectory(prefix="sso-extract-") as tmp_str:
                tmp_dir = Path(tmp_str)
                with zipfile.ZipFile(chosen_zip) as zf:
                    zf.extractall(tmp_dir)
                src_root = tmp_dir / "ssoptimizer" if (tmp_dir / "ssoptimizer").is_dir() else tmp_dir
                sync_dir_clean(src_root, sso_dst, exclude_names={"work", "mods"})
                zip_mods = src_root / "mods"
                if zip_mods.is_dir() and any(zip_mods.glob("*.jar")):
                    bundled_mods_tmp = tempfile.TemporaryDirectory(prefix="sso-bundled-mods-")
                    bundled_mods_dir = Path(bundled_mods_tmp.name)
                    for jar in sorted(zip_mods.glob("*.jar")):
                        shutil.copy2(jar, bundled_mods_dir / jar.name)
        elif sso_staged is not None and sso_staged.is_dir():
            print(f"[setup] 从本地 staged 目录同步 SSOptimizer: {sso_staged}")
            sync_dir_clean(sso_staged, sso_dst, exclude_names={"work", "mods"})
            staged_mods = sso_staged / "mods"
            if staged_mods.is_dir() and any(staged_mods.glob("*.jar")):
                bundled_mods_dir = staged_mods
        elif not (sso_dst / "agent.jar").is_file():
            raise FileNotFoundError(
                f"未找到可用 SSOptimizer 安装源，请通过 --sso-zip 指定 {plat} 发行包或放入 packages 目录"
            )

        if not bc.IS_WINDOWS:
            exec_candidates = [sso_dst / "launch.sh"]
            rt_bin = sso_dst / "runtime" / "bin"
            if rt_bin.is_dir():
                exec_candidates.extend(rt_bin.glob("*"))
            for exe in exec_candidates:
                if exe.is_file():
                    exe.chmod(0o755)

        mods_sources: list[Path] = []
        if sso_mods_staged is not None and sso_mods_staged.is_dir() and any(sso_mods_staged.glob("*.jar")):
            mods_sources.append(sso_mods_staged)
        for d in search_dirs:
            cand = d / "sso-mods"
            if cand.is_dir() and cand not in mods_sources and any(cand.glob("*.jar")):
                mods_sources.append(cand)
        if not mods_sources and bundled_mods_dir is not None and bundled_mods_dir.is_dir():
            mods_sources.append(bundled_mods_dir)
        if not mods_sources and source_game is not None:
            source_sso_mods = source_game / "ssoptimizer" / "mods"
            if source_sso_mods.is_dir() and any(source_sso_mods.glob("*.jar")):
                mods_sources.append(source_sso_mods)

        sso_mods_dst = sso_dst / "mods"
        if mods_sources:
            if sso_mods_dst.exists():
                shutil.rmtree(sso_mods_dst)
            sso_mods_dst.mkdir(parents=True, exist_ok=True)
            copied_sso_mods: list[str] = []
            seen_jar_names: set[str] = set()
            for src_dir in mods_sources:
                for jar in sorted(src_dir.glob("*.jar")):
                    if jar.name in seen_jar_names:
                        continue
                    shutil.copy2(jar, sso_mods_dst / jar.name)
                    seen_jar_names.add(jar.name)
                    copied_sso_mods.append(jar.name)
            if copied_sso_mods:
                print(f"[setup] 已安装 SSOMods 到 {sso_mods_dst}: {copied_sso_mods}")
        else:
            sso_mods_dst.mkdir(parents=True, exist_ok=True)
    finally:
        if bundled_mods_tmp is not None:
            bundled_mods_tmp.cleanup()

    return sso_dst


def _extract_fr_jar(src: Path, dst_jar: Path) -> bool:
    if src.is_file() and src.suffix.lower() == ".jar":
        shutil.copy2(src, dst_jar)
        return True
    if src.is_file() and src.suffix.lower() == ".zip" and is_valid_zip(src):
        with zipfile.ZipFile(src) as zf:
            for member in zf.namelist():
                if Path(member).name.lower() == "fr.jar":
                    dst_jar.write_bytes(zf.read(member))
                    return True
    return False


def install_fr_jar(
    core_dir: Path,
    source_core: Path,
    fr_jar: Path | None,
    fr_bench: Path | None,
    search_dirs: list[Path],
) -> bool:
    dst_jar = core_dir / "fr.jar"
    candidates: list[Path] = []
    if fr_jar is not None:
        candidates.append(fr_jar)
    if fr_bench is not None:
        candidates.append(fr_bench / "starsector-core" / "fr.jar")
        candidates.append(fr_bench / "fr.jar")
    for d in search_dirs:
        candidates.append(d / "fr.jar")
        for zp in sorted(d.glob("FastRender*.zip"), key=_package_sort_key, reverse=True):
            candidates.append(zp)
    candidates.append(source_core / "fr.jar")

    for cand in candidates:
        if cand.is_file() and _extract_fr_jar(cand, dst_jar):
            print(f"[setup] 已准备 FastRender: {cand} -> {dst_jar}")
            return True

    if dst_jar.is_file():
        print(f"[setup] 复用已有的 {dst_jar}")
        return True

    print("[warn] 未找到 FastRender (fr.jar)，如需评测 fr / fr_vopt / starcore_full 请通过 --fr-jar 或 packages/fr.jar 提供")
    return False


def _download_file(url: str, dst: Path) -> Path:
    dst.parent.mkdir(parents=True, exist_ok=True)
    tmp_path = dst.with_suffix(dst.suffix + ".part")
    print(f"[download] 正在下载 {url} -> {dst}")
    req = urllib.request.Request(url, headers={"User-Agent": "SSOptimizer-Bench/1.0"})
    try:
        with urllib.request.urlopen(req, timeout=60) as resp, open(tmp_path, "wb") as fh:
            total = int(resp.headers.get("Content-Length") or 0)
            downloaded = 0
            while True:
                chunk = resp.read(256 * 1024)
                if not chunk:
                    break
                fh.write(chunk)
                downloaded += len(chunk)
                if total > 0:
                    pct = downloaded * 100.0 / total
                    print(f"\r[download] {downloaded / (1024 * 1024):.1f} / {total / (1024 * 1024):.1f} MiB ({pct:.1f}%)", end="", flush=True)
        if total > 0:
            print()
        if not is_valid_zip(tmp_path):
            tmp_path.unlink(missing_ok=True)
            raise RuntimeError(f"下载的文件不是有效 ZIP: {url}")
        tmp_path.replace(dst)
        return dst
    except (OSError, urllib.error.URLError) as exc:
        tmp_path.unlink(missing_ok=True)
        raise RuntimeError(f"下载失败 ({url}): {exc}") from exc


def install_sectorbench_if_needed(
    bench_dir: Path,
    search_dirs: list[Path],
    sectorbench_zip: Path | None,
    mission: str,
) -> None:
    mods_dir = bench_dir / "mods"
    installed = _scan_installed_mod_ids(mods_dir)
    sb_installed = "sectorbench" in installed

    if not sb_installed:
        chosen = sectorbench_zip if (sectorbench_zip and sectorbench_zip.is_file()) else find_latest_package(
            search_dirs, ["SectorBench-*.zip", "sectorbench-*.zip"]
        )
        if chosen is not None:
            print(f"[setup] 自动安装 SectorBench: {chosen.name}")
            with zipfile.ZipFile(chosen) as zf:
                names = zf.namelist()
                has_root = any(n.startswith("SectorBench/") for n in names)
                zf.extractall(mods_dir if has_root else mods_dir / "SectorBench")
            sb_installed = True

    if sb_installed:
        for file_name in ("enabled_mods.base.json", "enabled_mods.json"):
            p = mods_dir / file_name
            if not p.is_file():
                continue
            data = json.loads(p.read_text(encoding="utf-8"))
            mods_list = list(data.get("enabledMods", []))
            if "sectorbench" not in mods_list:
                mods_list.append("sectorbench")
                p.write_text(json.dumps({"enabledMods": mods_list}, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
                print(f"[setup] 已将 sectorbench 写入 {p.name}")
    elif mission.startswith("sb_"):
        print(f"[warn] 任务 {mission} 需要 SectorBench 模组，但未在源游戏或 packages 目录中找到 SectorBench-*.zip")


def install_competitor_packages(
    bench_dir: Path,
    search_dirs: list[Path],
    java_bin: Path,
    *,
    download_missing: bool = False,
    skip_vopt_bake: bool = False,
) -> dict[str, Any]:
    metrics = load_prep_metrics(bench_dir)
    mods_dir = bench_dir / "mods"
    core_dir = bench_dir / "starsector-core"
    comp_dir = bench_dir / "competitors"
    comp_dir.mkdir(parents=True, exist_ok=True)

    plat = "windows" if bc.IS_WINDOWS else "linux"
    vopt_patterns = ["VramOptimizer*win*x64*.zip", "VramOptimizer*Win*x64*.zip"] if bc.IS_WINDOWS else ["VramOptimizer*linux*x64*.zip", "VramOptimizer*Linux*x64*.zip"]
    vopt_zip = find_latest_package(search_dirs, vopt_patterns)
    vopt_dst = mods_dir / "VramOptimizer"
    if vopt_zip is None and not vopt_dst.exists() and download_missing:
        dl_dir = search_dirs[0] if search_dirs else comp_dir
        dl_name = "VramOptimizer-win-x64-sc.zip" if bc.IS_WINDOWS else "VramOptimizer-linux-x64-sc.zip"
        vopt_zip = _download_file(VOPT_DOWNLOAD_URLS[plat], dl_dir / dl_name)

    if vopt_zip is not None and vopt_zip.is_file():
        if not vopt_dst.exists():
            print(f"[setup] 解压 {vopt_zip.name}")
            with zipfile.ZipFile(vopt_zip) as zf:
                has_root = any(n.startswith("VramOptimizer/") for n in zf.namelist())
                zf.extractall(mods_dir if has_root else vopt_dst)
    if vopt_dst.is_dir():
        dds_bin_name = "DDSCreator.exe" if bc.IS_WINDOWS else "DDSCreator"
        dds_creator = vopt_dst / "bin" / dds_bin_name
        if not bc.IS_WINDOWS and dds_creator.is_file():
            dds_creator.chmod(0o755)
        ver_file = vopt_dst / "VOpt_VERSION.txt"
        if ver_file.is_file():
            metrics["vramOptimizerVersion"] = ver_file.read_text(encoding="utf-8").strip()

        dds_live = mods_dir / "DDSCache"
        dds_stash = bench_dir / ".DDSCache_stash"
        has_dds_cache = (dds_live.is_dir() and any(dds_live.iterdir())) or (dds_stash.is_dir() and any(dds_stash.iterdir()))
        if not has_dds_cache and not skip_vopt_bake and dds_creator.is_file():
            if sys.stdin.isatty():
                sync_enabled_mods("fr_vopt", bench_dir)
                print("\n" + "=" * 64)
                print("[setup] 检测到尚未生成 VramOptimizer 的 DDSCache，准备启动 DDSCreator")
                print("        请在弹出的窗口中选择 ProcessMods 完成贴图转换，结束后关闭窗口。")
                print(f"        可执行文件: {dds_creator}")
                print("=" * 64)
                t0 = time.monotonic()
                subprocess.run([str(dds_creator)], cwd=str(dds_creator.parent), check=False)
                elapsed = round(time.monotonic() - t0, 3)
                fc, total_bytes = scan_dir_stats(dds_live)
                if fc > 0:
                    metrics["vramOptimizerBakeSec"] = elapsed
                    metrics["vramOptimizerCacheFiles"] = fc
                    metrics["vramOptimizerCacheMb"] = round(total_bytes / (1024.0 * 1024.0), 1)
                    print(
                        f"[setup] DDSCreator 烘焙完成: 耗时 {elapsed:.2f}s，生成 {fc} 个文件，"
                        f"总计 {metrics['vramOptimizerCacheMb']} MiB"
                    )
                else:
                    print("[warn] DDSCreator 已关闭，但未检测到 mods/DDSCache 产物，后续 fr_vopt / starcore_full 将缺少 DDS 缓存")
            else:
                print(
                    "[warn] 当前处于非交互终端，跳过 DDSCreator 自动启动。\n"
                    f"       请在桌面终端手动运行: {dds_creator} 并选择 ProcessMods 生成 mods/DDSCache"
                )
    else:
        print(
            f"[warn] 未找到平台对应的 VramOptimizer 压缩包（期望 {vopt_patterns[0]}），"
            "可放入 packages 目录或添加 --download-missing 自动从 GitHub Release 下载"
        )

    hn_zip = find_latest_package(search_dirs, ["hypernova-*.zip", "Hypernova-*.zip"])
    hn_dst = mods_dir / "hypernova_infinite_engine"
    if hn_zip is not None and hn_zip.is_file():
        if not hn_dst.exists():
            print(f"[setup] 解压 {hn_zip.name}")
            with zipfile.ZipFile(hn_zip) as zf:
                zf.extractall(mods_dir)
        m_ver = re.search(r"hypernova-([0-9.]+)", hn_zip.name, re.I)
        metrics["hypernovaVersion"] = m_ver.group(1) if m_ver else "1.9.10"

    sc_zip = find_latest_package(search_dirs, ["StarCore-Engine-*.zip", "starcore-engine-*.zip"])
    sc_root = comp_dir / "starcore"
    sc_mod_dst = mods_dir / "galaxy-kernel"
    if sc_zip is not None and sc_zip.is_file():
        if not sc_root.exists():
            print(f"[setup] 解压 {sc_zip.name}")
            sc_root.mkdir(parents=True, exist_ok=True)
            with zipfile.ZipFile(sc_zip) as zf:
                zf.extractall(sc_root)
        if not sc_mod_dst.exists() and (sc_root / "mod" / "galaxy-kernel").is_dir():
            copy_dir_fast(sc_root / "mod" / "galaxy-kernel", sc_mod_dst)
        ver_txt = sc_root / "config" / "engine-version.txt"
        if ver_txt.is_file():
            metrics["starcoreVersion"] = ver_txt.read_text(encoding="utf-8").strip()

        patched_jar = core_dir / "starfarer_obf.starcore.jar"
        converter_jar = sc_root / "dist" / "galaxy-converter.jar"
        if not patched_jar.exists() and converter_jar.is_file():
            shutil.copy2((core_dir / "starfarer_obf.jar").resolve(), patched_jar)
            print("[setup] 正在执行 StarCore galaxy-converter.jar patch --profile all")
            t0 = time.monotonic()
            proc = subprocess.run(
                [str(java_bin), "-jar", str(converter_jar), "patch", "--jar", str(patched_jar), "--profile", "all"],
                capture_output=True,
                text=True,
                encoding="utf-8",
                errors="replace",
            )
            elapsed = round(time.monotonic() - t0, 3)
            if proc.returncode != 0:
                print(proc.stdout)
                print(proc.stderr, file=sys.stderr)
                raise RuntimeError(f"StarCore converter 失败，退出码={proc.returncode}")
            if proc.stdout.strip():
                print(proc.stdout.strip())
            metrics["starcoreJarConvertSec"] = elapsed

    manifest_probe_marker = bench_dir / ".hypernova_manifest_done"
    run_manifest_py = hn_dst / "hypernova-tools" / "run_manifest.py"
    if hn_dst.exists() and run_manifest_py.is_file() and not manifest_probe_marker.exists():
        sync_enabled_mods("vanilla", bench_dir)
        print("[setup] 正在跨平台执行 Hypernova run_manifest.py 生成资源清单")
        t0 = time.monotonic()
        proc = subprocess.run(
            [sys.executable, "-I", str(run_manifest_py)],
            cwd=str(hn_dst / "hypernova-tools"),
            stdin=subprocess.DEVNULL,
            capture_output=True,
            text=True,
            encoding="utf-8",
            errors="replace",
        )
        elapsed = round(time.monotonic() - t0, 3)
        if proc.returncode != 0:
            print(proc.stdout)
            print(proc.stderr, file=sys.stderr)
            raise RuntimeError(f"Hypernova run_manifest.py 失败，退出码={proc.returncode}")
        print(f"[setup] Hypernova manifest 生成完成，耗时 {elapsed:.2f}s")
        metrics["hypernovaManifestSec"] = elapsed
        manifest_probe_marker.write_text(f"{elapsed}\n", encoding="utf-8")

    save_prep_metrics(bench_dir, metrics)
    return metrics


def setup_bench_env(
    bench_dir: Path,
    source_game: Path,
    search_dirs: list[Path],
    *,
    fr_jar: Path | None = None,
    fr_bench: Path | None = None,
    sso_zip: Path | None = None,
    sso_staged: Path | None = None,
    sso_mods_staged: Path | None = None,
    sectorbench_zip: Path | None = None,
    explicit_java: Path | None = None,
    only_mods: list[str] | None = None,
    battle_size: int | None = None,
    mission: str = "sb_modded_std",
    download_missing: bool = False,
    skip_vopt_bake: bool = False,
) -> Path:
    if not source_game.is_dir():
        raise FileNotFoundError(f"源游戏目录不存在，请检查 --source-game 路径: {source_game}")
    try:
        bench_dir.resolve().relative_to(source_game.resolve())
        raise ValueError(
            f"隔离基准目录不能位于源游戏目录内部，避免递归拷贝：bench_dir={bench_dir}, source_game={source_game}"
        )
    except ValueError as exc:
        if "隔离基准目录不能位于源游戏目录内部" in str(exc):
            raise
    print(f"[setup] 正在初始化隔离基准目录: {bench_dir}")
    core_dir = bench_dir / "starsector-core"
    mods_dir = bench_dir / "mods"
    for d in (bench_dir, core_dir, mods_dir, bench_dir / "logs", bench_dir / "saves", bench_dir / "screenshots"):
        d.mkdir(parents=True, exist_ok=True)

    sso_dst = install_sso_runtime(
        bench_dir=bench_dir,
        search_dirs=search_dirs,
        sso_zip=sso_zip,
        sso_staged=sso_staged,
        sso_mods_staged=sso_mods_staged,
        source_game=source_game,
    )

    java_bin = resolve_java_bin(explicit_java, source_game, bench_dir)
    source_core = resolve_source_core_dir(source_game)
    fr_core = (fr_bench / "starsector-core") if fr_bench is not None else None
    game_lib_dir = sso_dst / "game-lib"

    search_core_bases = [b for b in (source_core, game_lib_dir, fr_core) if b is not None and b.is_dir()]
    for name in CORE_FILES:
        target = None
        for base in search_core_bases:
            candidate = base / name
            if candidate.exists() and candidate.resolve().exists():
                target = candidate.resolve()
                break
        if target is None:
            raise FileNotFoundError(f"缺少核心游戏文件或目录: {name}（搜索目录: {[str(b) for b in search_core_bases]}）")
        place_core_asset(core_dir / name, target)

    for opt_name in OPTIONAL_CORE_FILES:
        for base in search_core_bases:
            candidate = base / opt_name
            if candidate.exists() and candidate.resolve().exists():
                place_core_asset(core_dir / opt_name, candidate.resolve())
                break

    directives_target = None
    for base in search_core_bases:
        candidate = base / "compiler_directives.txt"
        if candidate.is_file() and candidate.resolve().is_file():
            directives_target = candidate.resolve()
            break
    if directives_target is not None:
        place_core_asset(core_dir / "compiler_directives.txt", directives_target)
    else:
        (core_dir / "compiler_directives.txt").write_text(
            json.dumps(bc.DEFAULT_COMPILER_DIRECTIVES, indent=2) + "\n",
            encoding="utf-8",
        )
        print("[setup] 源游戏未自带 compiler_directives.txt，已自动生成默认 Java 25 编译指令文件")

    install_fr_jar(core_dir, source_core, fr_jar, fr_bench, search_dirs)

    for res_dir_name in ("data", "graphics", "sounds"):
        res_src = source_core / res_dir_name
        if not res_src.is_dir():
            raise FileNotFoundError(f"源游戏缺少资源目录: {res_src}")
        copy_dir_fast(res_src, core_dir / res_dir_name)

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
        raise FileNotFoundError(f"源游戏缺少 mods 目录: {src_mods}")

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
                copy_dir_fast(mod_sub, mods_dir / mod_sub.name)
                matched_ids.append(m.group(1))
        missing = [mid for mid in only_mods if mid not in matched_ids]
        if missing:
            raise FileNotFoundError(f"在 {src_mods} 中未找到 --only-mods 指定的模组: {missing}")
        ordered_ids = [mid for mid in only_mods if mid in matched_ids]
        base_json = json.dumps({"enabledMods": ordered_ids}, ensure_ascii=False, indent=2) + "\n"
        (mods_dir / "enabled_mods.json").write_text(base_json, encoding="utf-8")
        (mods_dir / "enabled_mods.base.json").write_text(base_json, encoding="utf-8")
        print(f"[setup] 已拷贝指定的 {len(ordered_ids)} 个模组: {ordered_ids}")
    else:
        copy_dir_fast(src_mods, mods_dir)
        enabled_path = mods_dir / "enabled_mods.json"
        if not enabled_path.is_file():
            enabled_path.write_text(json.dumps({"enabledMods": []}, indent=2) + "\n", encoding="utf-8")
        shutil.copy2(enabled_path, mods_dir / "enabled_mods.base.json")

    install_sectorbench_if_needed(bench_dir, search_dirs, sectorbench_zip, mission)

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
                raise RuntimeError(f"无法修改 {gl_mission} 中的 battleSize")
            gl_mission.write_text(mtxt_new, encoding="utf-8")
            gl_jar = gl_dir / "jars" / "Graphics.jar"
            javac_bin = java_bin.with_name("javac.exe" if bc.IS_WINDOWS else "javac")
            jar_bin = java_bin.with_name("jar.exe" if bc.IS_WINDOWS else "jar")
            if gl_jar.is_file() and javac_bin.is_file() and jar_bin.is_file():
                # 若 Graphics.jar 来自硬链接，先实体化为独立副本再原地更新，避免修改源游戏文件。
                gl_jar_copy = gl_jar.with_suffix(".jar.tmp")
                shutil.copy2(gl_jar, gl_jar_copy)
                os.replace(gl_jar_copy, gl_jar)
                cp_jars = [str(p) for p in core_dir.glob("*.jar")] + [str(p) for p in mods_dir.glob("*/jars/*.jar")]
                with tempfile.TemporaryDirectory(prefix="sso-gl-mission-") as tmp_dir:
                    subprocess.check_call([
                        str(javac_bin), "--release", "8", "-cp", os.pathsep.join(cp_jars), "-d", tmp_dir, str(gl_mission),
                    ])
                    subprocess.check_call([str(jar_bin), "uf", str(gl_jar), "-C", tmp_dir, "data/missions/gl_benchmark"])
            print(f"[setup] 已修改 gl_benchmark 初始 battleSize={internal_bs}（显示规模={battle_size}）")

    if not bc.IS_WINDOWS:
        alias_count = fix_linux_case_aliases(bench_dir)
        print(f"[setup] 已在基准模组目录建立 {alias_count} 个 Linux 大小写兼容别名")

    install_competitor_packages(
        bench_dir,
        search_dirs,
        java_bin,
        download_missing=download_missing,
        skip_vopt_bake=skip_vopt_bake,
    )
    print("[setup] 隔离基准环境已准备就绪")
    return java_bin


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
    heap_min: str = DEFAULT_HEAP_MIN,
    heap_max: str = DEFAULT_HEAP_MAX,
) -> None:
    bc.write_sso_jvm_args(
        work_dir,
        run_out_dir,
        mission,
        resolution,
        warmup_sec,
        duration_sec,
        heap_min=heap_min,
        heap_max=heap_max,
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
    heap_min: str = DEFAULT_HEAP_MIN,
    heap_max: str = DEFAULT_HEAP_MAX,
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
        write_sso_jvm_args(
            work_dir, run_out_dir, mission, resolution, warmup_sec, duration_sec,
            startup_only, exit_when_done, gc_name, heap_min=heap_min, heap_max=heap_max,
        )
        if bc.IS_WINDOWS:
            bundled_java = sso_home / "runtime" / "bin" / "java.exe"
            sso_java = bundled_java if bundled_java.is_file() else java_bin
            return [
                str(sso_java),
                "-cp",
                str(sso_home / "agent.jar"),
                "ssoptimizer.standalone.launch.Main",
                "launch",
                "--home",
                str(sso_home),
                "--game",
                str(bench_dir),
            ], bench_dir, env
        return [str(sso_home / "launch.sh"), "--game", str(bench_dir)], bench_dir, env

    if target not in ("vanilla", "fr", "fr_vopt", "fr_vopt_hn", "starcore_only", "starcore_full"):
        raise ValueError(f"Unknown target: {target}")

    cmd = [str(java_bin), *build_common_jvm_flags(heap_min, heap_max), GC_FLAG_MAP[gc_name]]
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

    cp_sep = ";" if bc.IS_WINDOWS else ":"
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
        "-classpath", cp_sep.join(cp),
        "com.fs.starfarer.StarfarerLauncher",
    ])
    return cmd, core_dir, env


def scan_dir_stats(directory: Path) -> tuple[int, int]:
    file_count, total_bytes, _ = scan_bc_dir_state(directory)
    return file_count, total_bytes


def scan_bc_dir_state(directory: Path) -> tuple[int, int, bool]:
    if not directory.is_dir():
        return 0, 0, False
    file_count = total_bytes = 0
    has_tmp = False
    for root, _dirs, files in os.walk(directory):
        for fn in files:
            if fn.endswith(".tmp"):
                has_tmp = True
            try:
                st = (Path(root) / fn).stat()
            except OSError:
                continue
            file_count += 1
            total_bytes += st.st_size
    return file_count, total_bytes, has_tmp


def read_log_text(path: Path) -> str:
    try:
        raw = path.read_bytes()
    except OSError:
        return ""
    try:
        return raw.decode("utf-8")
    except UnicodeDecodeError:
        parts: list[str] = []
        for line in raw.splitlines(keepends=True):
            try:
                parts.append(line.decode("utf-8"))
            except UnicodeDecodeError:
                parts.append(line.decode("gb18030", errors="replace"))
        return "".join(parts)


def _handle_termination_signal(signum: int, _frame: Any) -> None:
    proc = ACTIVE_CHILD_PROC
    if proc is not None and proc.poll() is None:
        terminate_process_tree(proc, force=False)
        try:
            proc.wait(timeout=5)
        except subprocess.TimeoutExpired:
            terminate_process_tree(proc, force=True)
    raise SystemExit(128 + signum)


def is_phase_success(phase_name: str, res: dict[str, Any] | None) -> bool:
    if not isinstance(res, dict) or res.get("timedOut"):
        return False
    if phase_name in ("cold", "smoke"):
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
        lines = read_log_text(log_path).splitlines()
        print(f"--- {log_path} ---", file=sys.stderr)
        if res.get("timedOut"):
            snippet = lines[-30:]
        else:
            err_idx = next(
                (i for i, line in enumerate(lines)
                 if any(tok in line for tok in ("Exception", "Caused by:", " ERROR ", "FATAL", "VerifyError", "NoClassDefFoundError"))),
                None,
            )
            snippet = lines[max(0, err_idx - 2) : min(len(lines), err_idx + 35)] if err_idx is not None else lines[-30:]
        print("\n".join(snippet), file=sys.stderr)
        break


def _backfill_vram_from_sectorbench(result: dict[str, Any], sb_data: dict[str, Any]) -> None:
    sb_env = sb_data.get("environment") or {}
    sb_vram = sb_env.get("vram") or {}
    start_val = sb_vram.get("startValueMb")
    end_val = sb_vram.get("endValueMb")
    vals = [float(v) for v in (start_val, end_val) if isinstance(v, (int, float)) and v > 0]
    if not vals:
        return

    peak_mb = round(max(vals), 1)
    avg_mb = round(sum(vals) / len(vals), 1)
    start_mb = round(float(start_val), 1) if isinstance(start_val, (int, float)) and start_val > 0 else peak_mb

    combat_sys = result.get("combatSys")
    if isinstance(combat_sys, dict) and float(combat_sys.get("peakVramMb") or 0.0) <= 0.0:
        combat_sys["peakVramMb"] = peak_mb
        if float(combat_sys.get("avgVramMb") or 0.0) <= 0.0:
            combat_sys["avgVramMb"] = avg_mb
        combat_sys["vramSource"] = "sectorbench"

    startup_sys = result.get("startup")
    if isinstance(startup_sys, dict) and float(startup_sys.get("peakVramMb") or 0.0) <= 0.0:
        startup_sys["peakVramMb"] = start_mb
        if float(startup_sys.get("avgVramMb") or 0.0) <= 0.0:
            startup_sys["avgVramMb"] = start_mb
        startup_sys["vramSource"] = "sectorbench"


def _update_env_from_sectorbench(env_info: dict[str, Any], run_result: dict[str, Any]) -> None:
    sb_env = (run_result.get("sectorBench") or {}).get("environment") or {}
    gl_renderer = sb_env.get("glRenderer")
    gl_version = sb_env.get("glVersion")
    if gl_renderer and env_info.get("gpu") in (None, "", "unknown"):
        env_info["gpu"] = gl_renderer
    if gl_version and env_info.get("opengl") in (None, "", "unknown"):
        env_info["opengl"] = gl_version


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
    heap_min: str = DEFAULT_HEAP_MIN,
    heap_max: str = DEFAULT_HEAP_MAX,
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
        heap_min=heap_min, heap_max=heap_max,
    )
    stdout_path = run_out_dir / "process.log"
    print(
        f"\n[run] target={target} phase={phase_name} gc={gc_name} heap={heap_min}/{heap_max} "
        f"startupOnly={startup_only} clearCache={clear_cache}"
    )

    spawn_wall_ms = int(time.time() * 1000)
    spawn_mono = time.monotonic()
    samples: list[dict[str, Any]] = []
    per_pid_max_cpu: dict[int, float] = {}
    base_sys_vram_mb = read_sysfs_vram_mb()
    peak_sys_vram_mb = base_sys_vram_mb or 0.0

    def update_peak_sys_vram(force: bool = False) -> None:
        nonlocal peak_sys_vram_mb
        _, cur_sys_vram = bc.query_nvidia_smi_vram_cached(force=force)
        if cur_sys_vram is not None and cur_sys_vram > peak_sys_vram_mb:
            peak_sys_vram_mb = cur_sys_vram

    global ACTIVE_CHILD_PROC
    events_path = run_out_dir / "events.jsonl"
    summary_path = run_out_dir / "bench-summary.json"
    deadline_mono = spawn_mono + timeout_sec
    combat_budget_applied = startup_only
    completed_mono: float | None = None
    forced_exit_after_complete = False
    terminal_event = "TITLE_READY" if startup_only else "COMBAT_END"
    combat_sample_interval_sec = 1.0
    last_sample_mono: float | None = None
    last_events_sig: tuple[int, int] | None = None
    ev_map: dict[str, Any] = {}
    measure_start_seen = False
    title_ready_vram_sampled = False
    pre_combat_vram_sampled = False
    post_combat_vram_sampled = False
    with open(stdout_path, "wb") as log_fh:
        proc = spawn_process_group(cmd, cwd, env, log_fh)
        ACTIVE_CHILD_PROC = proc
        timed_out = False
        try:
            while True:
                now_ms = int(time.time() * 1000)
                now_mono = time.monotonic()
                try:
                    ev_stat = events_path.stat()
                    ev_sig: tuple[int, int] | None = (ev_stat.st_mtime_ns, ev_stat.st_size)
                except OSError:
                    ev_sig = None
                if ev_sig is None:
                    ev_map = {}
                    last_events_sig = None
                elif ev_sig != last_events_sig:
                    ev_map = parse_events(events_path)
                    last_events_sig = ev_sig

                has_title_ready = "TITLE_READY" in ev_map
                has_combat_enter = "COMBAT_ENTER" in ev_map
                has_combat_measure_start = "COMBAT_MEASURE_START" in ev_map
                has_combat_end = "COMBAT_END" in ev_map

                if not combat_budget_applied and has_title_ready:
                    combat_budget_applied = True
                    # 启动完成后单独给予战斗预热+采样时长与充裕缓冲，避免慢启动设备在采样中途被误杀。
                    combat_deadline = now_mono + duration_sec + 180
                    if combat_deadline > deadline_mono:
                        deadline_mono = combat_deadline
                if (
                    completed_mono is None
                    and terminal_event in ev_map
                    and summary_path.is_file()
                    and summary_path.stat().st_size > 0
                ):
                    completed_mono = now_mono

                in_combat_window = (not startup_only) and has_combat_enter and (not has_combat_end)
                proc_alive = proc.poll() is None

                if bc.IS_WINDOWS:
                    if startup_only:
                        if has_title_ready and not title_ready_vram_sampled and proc_alive:
                            update_peak_sys_vram(force=True)
                            title_ready_vram_sampled = True
                    else:
                        # 仅在进入战斗前（TITLE_READY 触发后、尚未进入采样）与离开战斗后各做一次单点系统显存查询，
                        # 战斗预热与采样窗口内完全停止外部 nvidia-smi 轮询，避免干扰帧时间。
                        if (
                            has_title_ready
                            and not pre_combat_vram_sampled
                            and not has_combat_measure_start
                            and not has_combat_end
                            and proc_alive
                        ):
                            update_peak_sys_vram(force=True)
                            pre_combat_vram_sampled = True
                        if has_combat_end and not post_combat_vram_sampled and proc_alive:
                            update_peak_sys_vram(force=True)
                            post_combat_vram_sampled = True

                just_started_measure = has_combat_measure_start and not measure_start_seen
                if just_started_measure:
                    measure_start_seen = True

                should_sample_tree = (
                    (not in_combat_window)
                    or last_sample_mono is None
                    or just_started_measure
                    or (now_mono - last_sample_mono) >= combat_sample_interval_sec
                )
                if should_sample_tree and (proc_alive or not samples):
                    query_vram = not (
                        bc.IS_WINDOWS
                        and (in_combat_window or has_combat_end or (startup_only and has_title_ready))
                    )
                    tree_cpu, tree_rss, tree_vram, tree_gtt, snap = sample_tree(
                        proc.pid, per_pid_max_cpu, query_vram=query_vram
                    )
                    if bc.IS_WINDOWS and query_vram:
                        update_peak_sys_vram(force=False)
                    samples.append({
                        "wallMs": now_ms,
                        "treeCpuSec": tree_cpu, "treeRssMb": tree_rss, "treeVramMb": tree_vram, "treeGttMb": tree_gtt,
                        "perPidRss": {pid: vals[1] for pid, vals in snap.items()},
                        "perPidVram": {pid: vals[2] for pid, vals in snap.items()},
                        "perPidGtt": {pid: vals[3] for pid, vals in snap.items()},
                    })
                    last_sample_mono = now_mono

                if not proc_alive:
                    break
                if completed_mono is not None and (now_mono - completed_mono) >= 15.0:
                    print(
                        f"[warn] target={target} phase={phase_name} 基准输出已完成但进程超过 15s 未退出，强制清理进程树",
                        file=sys.stderr,
                    )
                    forced_exit_after_complete = True
                    terminate_process_tree(proc, force=False)
                    try:
                        proc.wait(timeout=5)
                    except subprocess.TimeoutExpired:
                        terminate_process_tree(proc, force=True)
                    break
                if now_mono > deadline_mono:
                    timed_out = True
                    terminate_process_tree(proc, force=False)
                    try:
                        proc.wait(timeout=10)
                    except subprocess.TimeoutExpired:
                        terminate_process_tree(proc, force=True)
                    break
                time.sleep(0.2)
        except KeyboardInterrupt:
            terminate_process_tree(proc, force=True)
            raise
        finally:
            ACTIVE_CHILD_PROC = None
            if proc.poll() is None:
                terminate_process_tree(proc, force=True)
                proc.wait()

    exit_code = 0 if forced_exit_after_complete else proc.returncode
    total_wall_s = time.monotonic() - spawn_mono

    game_log_src = bench_dir / "logs" / "starsector.log"
    game_log_text = ""
    if game_log_src.exists():
        shutil.copy2(game_log_src, run_out_dir / "starsector.log")
        game_log_text = read_log_text(run_out_dir / "starsector.log")
    if "基准测试统计数据" not in game_log_text and stdout_path.exists():
        game_log_text = read_log_text(stdout_path)

    events = parse_events(run_out_dir / "events.jsonl")
    summary = json.loads(summary_path.read_text(encoding="utf-8")) if summary_path.exists() else {}
    game_pid = summary.get("pid") or (events["TITLE_READY"].get("pid") if "TITLE_READY" in events else None)

    result: dict[str, Any] = {
        "target": target,
        "phase": phase_name,
        "gc": gc_name,
        "heap": {"min": heap_min, "max": heap_max},
        "exitCode": exit_code,
        "timedOut": timed_out,
        "spawnWallMs": spawn_wall_ms,
        "totalWallSec": round(total_wall_s, 3),
        "baseSysVramMb": round(base_sys_vram_mb, 1) if base_sys_vram_mb is not None else None,
        "sysVramDeltaMb": round(max(0.0, peak_sys_vram_mb - base_sys_vram_mb), 1) if base_sys_vram_mb is not None and peak_sys_vram_mb > 0 else None,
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
            _backfill_vram_from_sectorbench(result, sb_data)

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
    heap_min: str = DEFAULT_HEAP_MIN,
    heap_max: str = DEFAULT_HEAP_MAX,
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

    cmd, cwd, env = build_command(
        target, bench_dir, java_bin, run_out_dir, mission, resolution,
        20, 80, True, False, gc_name, heap_min=heap_min, heap_max=heap_max,
    )
    stdout_path = run_out_dir / "process.log"
    bc_dir = bench_dir / "ssoptimizer" / "work" / "cache" / "textures-bc"
    print(f"\n[run] target={target} phase=bake (等待后台 BC7 纹理与图集压缩完成)")

    spawn_mono = time.monotonic()
    title_ready_mono: float | None = None
    last_activity_mono: float | None = None
    last_bc_stats = (0, 0)
    expected_atlas_pages = upgraded_atlas_pages = 0
    timed_out = False

    atlas_queued_re = re.compile(r"舰船/武器图集页后台 BC7 压缩入队：(\d+)")
    atlas_upgraded_re = re.compile(r"图集页已原地升级为 BC7 压缩纹理:\s*(\S+)")

    global ACTIVE_CHILD_PROC
    with open(stdout_path, "wb") as log_fh:
        proc = spawn_process_group(cmd, cwd, env, log_fh)
        ACTIVE_CHILD_PROC = proc
        try:
            while True:
                now_mono = time.monotonic()
                if title_ready_mono is None and "TITLE_READY" in parse_events(run_out_dir / "events.jsonl"):
                    title_ready_mono = last_activity_mono = now_mono
                    print(f"[bake] TITLE_READY 用时 {now_mono - spawn_mono:.2f}s，开始监测后台 BC7 压缩进度...")

                if title_ready_mono is not None:
                    bc_files, bc_bytes, has_tmp = scan_bc_dir_state(bc_dir)
                    cur_bc_stats = (bc_files, bc_bytes)
                    if cur_bc_stats != last_bc_stats or has_tmp:
                        last_bc_stats = cur_bc_stats
                        last_activity_mono = now_mono

                    # 优先选择单一主日志源，避免同时拼接 starsector.log 与 process.log 造成入队批次重复累计。
                    log_text = ""
                    if log_file.exists():
                        log_text = read_log_text(log_file)
                    if not log_text and stdout_path.exists():
                        log_text = read_log_text(stdout_path)
                    if log_text:
                        queued_matches = atlas_queued_re.findall(log_text)
                        if queued_matches:
                            expected_atlas_pages = max(expected_atlas_pages, sum(int(m) for m in queued_matches))
                        cur_upgraded = len(set(atlas_upgraded_re.findall(log_text)))
                        if cur_upgraded > upgraded_atlas_pages:
                            upgraded_atlas_pages = cur_upgraded
                            last_activity_mono = now_mono

                    since_title = now_mono - title_ready_mono
                    quiet_sec = now_mono - (last_activity_mono or title_ready_mono)
                    atlas_done = expected_atlas_pages == 0 or upgraded_atlas_pages >= expected_atlas_pages
                    # 主菜单背景战斗在解锁帧率下会持续占用多核，不能用总 CPU 占用判断压缩是否结束，
                    # 改为依据图集升级计数与 BC7 缓存目录静默时长判定。
                    if since_title >= 10.0 and quiet_sec >= 12.0 and atlas_done and not has_tmp:
                        print(
                            f"[bake] 完成: files={last_bc_stats[0]}, size={last_bc_stats[1] / (1024*1024):.1f} MiB, "
                            f"atlas={upgraded_atlas_pages}/{expected_atlas_pages}, "
                            f"bakeSec={((last_activity_mono or now_mono) - title_ready_mono):.2f}s"
                        )
                        terminate_process_tree(proc, force=False)
                        try:
                            proc.wait(timeout=3 if bc.IS_WINDOWS else 15)
                        except subprocess.TimeoutExpired:
                            terminate_process_tree(proc, force=True)
                        break

                if proc.poll() is not None:
                    break
                if now_mono - spawn_mono > timeout_sec:
                    timed_out = True
                    terminate_process_tree(proc, force=False)
                    try:
                        proc.wait(timeout=10)
                    except subprocess.TimeoutExpired:
                        terminate_process_tree(proc, force=True)
                    break
                time.sleep(1.0)
        except KeyboardInterrupt:
            terminate_process_tree(proc, force=True)
            raise
        finally:
            ACTIVE_CHILD_PROC = None
            if proc.poll() is None:
                terminate_process_tree(proc, force=True)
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
            summary_obj = {
                k: parsed.get(k)
                for k in ("reportId", "missionId", "rosterPoolSize", "overallFrames", "overallEntities", "resources", "validity")
            }
            raw_env = parsed.get("environment")
            if isinstance(raw_env, dict):
                summary_obj["environment"] = {
                    k: raw_env.get(k)
                    for k in ("vram", "glRenderer", "glVersion", "glVendor", "configuredBattleSize", "enabledModCount")
                    if k in raw_env
                }
            return summary_obj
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

    def fmt_vram(target: str, section: str) -> str:
        val = g(target, "warm", section, "peakVramMb")
        if isinstance(val, (int, float)) and val > 0:
            return bc.fmt_mib_or_gib(float(val))
        # 启动期只可回退到仅启动就退出的 cold 阶段系统总显存增量，避免混入战斗期峰值。
        delta_phase = "cold" if section == "startup" else "warm"
        fallback = g(target, delta_phase, "sysVramDeltaMb")
        if isinstance(fallback, (int, float)) and fallback > 0:
            return f"{bc.fmt_mib_or_gib(float(fallback))} (系统增量)"
        return "N/A"

    rows = [
        ("首次启动耗时（冷缓存）", lambda t: bc.fmt_s(g(t, "cold", "startup", "wallSec"))),
        ("二次启动耗时（热缓存）", lambda t: bc.fmt_s(g(t, "warm", "startup", "wallSec"))),
        ("启动期峰值物理内存 (RSS)", lambda t: bc.fmt_gib(g(t, "warm", "startup", "peakRssMb"))),
        ("启动期峰值显存 (VRAM)", lambda t: fmt_vram(t, "startup")),
        ("战斗平均帧率 (Avg)", lambda t: bc.fmt_fps(g(t, "warm", "summary", "avgFps"))),
        ("战斗中位帧率 (P50)", lambda t: bc.fmt_fps(g(t, "warm", "summary", "medianFps"))),
        ("战斗 1% Low 帧率", lambda t: bc.fmt_fps(g(t, "warm", "summary", "p1LowFps"))),
        ("战斗 0.1% Low 帧率", lambda t: bc.fmt_fps(g(t, "warm", "summary", "p01LowFps"))),
        ("战斗平均帧时间", lambda t: bc.fmt_ms(g(t, "warm", "summary", "avgFrameMs"))),
        ("战斗 P95 / P99 帧时间", lambda t: bc.fmt_pair_ms(g(t, "warm", "summary", "p95FrameMs"), g(t, "warm", "summary", "p99FrameMs"))),
        ("战斗期 CPU 占用（均核）", lambda t: bc.fmt_cpu(g(t, "warm", "combatSys", "avgCores"), threads)),
        ("战斗期峰值物理内存 (RSS)", lambda t: bc.fmt_gib(g(t, "warm", "combatSys", "peakRssMb"))),
        ("战斗期峰值显存 (VRAM)", lambda t: fmt_vram(t, "combatSys")),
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


def run_doctor(
    bench_dir: Path,
    explicit_java: Path | None,
    source_game: Path | None,
    targets: list[str],
    mission: str,
    heap_min: str,
    heap_max: str,
) -> int:
    passed = warned = failed = 0

    def report(level: str, msg: str) -> None:
        nonlocal passed, warned, failed
        if level == "PASS":
            passed += 1
        elif level == "WARN":
            warned += 1
        else:
            failed += 1
        print(f"[{level}] {msg}")

    print("=" * 68)
    print(" SSOptimizer 基准测试环境与配置预检 (--doctor)")
    print("=" * 68)

    java_bin: Path | None = None
    try:
        java_bin = resolve_java_bin(explicit_java, source_game, bench_dir)
        major, ver_line = probe_java_major_version(java_bin)
        if major is not None and major >= 25:
            report("PASS", f"Java 运行时满足要求 (Java {major}): {java_bin} ({ver_line})")
        else:
            report("FAIL", f"Java 版本不足 25 (检测到 {major}): {java_bin} ({ver_line})")
    except SystemExit as exc:
        report("FAIL", str(exc))

    env_probe_java = java_bin if java_bin is not None else Path("java")
    env_info = collect_environment(
        env_probe_java, bench_dir, mission, "1920x1080", 30, 275,
        heap_min=heap_min, heap_max=heap_max,
    )
    report("PASS", f"系统与硬件: {env_info['os']} | CPU: {env_info['cpu']} | GPU: {env_info['gpu']} ({env_info['opengl']})")

    mem_gb = float(env_info.get("memoryGiB") or 0.0)
    heap_max_gb = parse_heap_size_gib(heap_max) or 8.0
    if mem_gb <= 0.0:
        report("WARN", f"未能读取物理内存容量，请手动确认机器内存足够容纳 -Xms{heap_min} -Xmx{heap_max}")
    elif mem_gb <= heap_max_gb:
        report("FAIL", f"物理内存仅 {mem_gb:.1f} GiB，无法容纳 -Xmx{heap_max}（约 {heap_max_gb:.1f} GiB）")
    elif mem_gb < heap_max_gb + 4.0:
        report("WARN", f"物理内存 {mem_gb:.1f} GiB 相对 -Xmx{heap_max} 偏紧，建议关闭浏览器和其他高内存程序")
    else:
        report("PASS", f"物理内存 {mem_gb:.1f} GiB 满足统一堆配置 -Xms{heap_min} -Xmx{heap_max}")

    host_warnings = detect_host_interference()
    if host_warnings:
        for w in host_warnings:
            report("WARN", w)
    else:
        report("PASS", "未检测到编辑器子进程干扰或笔记本电池供电限制")

    if AGENT_JAR.is_file():
        report("PASS", f"基准采集 Agent 存在: {AGENT_JAR}")
    else:
        report("FAIL", f"缺少基准采集 Agent: {AGENT_JAR}")

    core_dir = bench_dir / "starsector-core"
    mods_dir = bench_dir / "mods"
    if not bench_dir.is_dir() or not core_dir.is_dir():
        report("FAIL", f"基准目录或 starsector-core 不存在: {bench_dir}（请先执行 install / 初始化）")
    else:
        required_core = [*CORE_FILES, "compiler_directives.txt"]
        missing_core = [name for name in required_core if not (core_dir / name).exists()]
        if missing_core:
            report("FAIL", f"starsector-core 缺少必要文件: {missing_core}")
        else:
            report("PASS", f"starsector-core 核心文件完整 ({len(required_core)} 项)")

        settings_path = core_dir / "data" / "config" / "settings.json"
        if settings_path.is_file():
            stxt = settings_path.read_text(encoding="utf-8", errors="ignore")
            vsync_off = bool(re.search(r'"vsync"\s*:\s*false', stxt))
            fps_1000 = bool(re.search(r'"fps"\s*:\s*1000', stxt))
            if vsync_off and fps_1000:
                report("PASS", "settings.json 已关闭垂直同步 (vsync=false) 且解锁帧率上限 (fps=1000)")
            else:
                report("WARN", f"settings.json 建议设为 vsync=false 且 fps=1000（当前 vsync_off={vsync_off}, fps_1000={fps_1000}）")
        else:
            report("FAIL", f"缺少配置文件: {settings_path}")

        base_mods_path = mods_dir / "enabled_mods.base.json"
        if base_mods_path.is_file():
            try:
                base_mods = list(json.loads(base_mods_path.read_text(encoding="utf-8")).get("enabledMods", []))
                report("PASS", f"enabled_mods.base.json 有效，基础启用 {len(base_mods)} 个模组")
                if mission.startswith("sb_") and "sectorbench" not in base_mods:
                    report("FAIL", f"任务 {mission} 需要启用 sectorbench，但 enabled_mods.base.json 中未包含")
            except (OSError, json.JSONDecodeError) as exc:
                report("FAIL", f"无法解析 enabled_mods.base.json: {exc}")
        else:
            report("FAIL", f"缺少基础模组清单: {base_mods_path}")

        has_dds = (mods_dir / "DDSCache").is_dir() or (bench_dir / ".DDSCache_stash").is_dir()
        sso_home = bench_dir / "ssoptimizer"
        for target in targets:
            missing_items: list[str] = []
            if target in ("fr", "fr_vopt", "fr_vopt_hn", "starcore_full"):
                if not (core_dir / "fr.jar").is_file():
                    missing_items.append("starsector-core/fr.jar")
            if target in ("fr_vopt", "fr_vopt_hn", "starcore_full"):
                if not (mods_dir / "VramOptimizer" / "jars" / "VOpt.jar").is_file():
                    missing_items.append("mods/VramOptimizer/jars/VOpt.jar")
                if not has_dds:
                    missing_items.append("mods/DDSCache（需运行 DDSCreator 选择 ProcessMods 生成）")
            if target in ("fr_vopt_hn", "starcore_full"):
                if not (mods_dir / "hypernova_infinite_engine" / "jars" / "hypernova.agent.jar").is_file():
                    missing_items.append("mods/hypernova_infinite_engine/jars/hypernova.agent.jar")
                if not (mods_dir / "hypernova_infinite_engine" / "data" / "config" / "hypernova" / "manifest-v1.json").is_file():
                    missing_items.append("mods/hypernova_infinite_engine/data/config/hypernova/manifest-v1.json")
            if target in ("starcore_only", "starcore_full"):
                if not (core_dir / "starfarer_obf.starcore.jar").is_file():
                    missing_items.append("starsector-core/starfarer_obf.starcore.jar")
                if not (mods_dir / "galaxy-kernel" / "agent" / "galaxy-kernel-agent.jar").is_file():
                    missing_items.append("mods/galaxy-kernel/agent/galaxy-kernel-agent.jar")
            if target in ("sso", "sso_bc"):
                if not (sso_home / "agent.jar").is_file():
                    missing_items.append("ssoptimizer/agent.jar")
                if not bc.IS_WINDOWS and not (sso_home / "launch.sh").is_file():
                    missing_items.append("ssoptimizer/launch.sh")

            if missing_items:
                report("FAIL", f"目标 {target} 缺少前置文件: {', '.join(missing_items)}")
            else:
                extra = ""
                if target in ("sso", "sso_bc"):
                    mods_list = env_info.get("ssoMods") or []
                    extra = f"（已装 SSOMods: {len(mods_list)} 个）"
                report("PASS", f"目标 {target} 前置文件完整{extra}")

    print("-" * 68)
    print(f"预检汇总: PASS={passed}, WARN={warned}, FAIL={failed}")
    print("=" * 68)
    return 1 if failed > 0 else 0


def run_smoke(
    bench_dir: Path,
    java_bin: Path,
    targets: list[str],
    gc_overrides: dict[str, str],
    mission: str,
    resolution: str,
    timeout_sec: int,
    out_root: Path,
    heap_min: str,
    heap_max: str,
) -> int:
    print("=" * 68)
    print(f" SSOptimizer 基准测试快速启动冒烟自检 (--smoke, 超时 {timeout_sec}s)")
    print("=" * 68)

    for w in detect_host_interference():
        print(f"[WARN] {w}")

    rows: list[tuple[str, bool, str, Any]] = []
    any_failed = False
    for target in targets:
        gc_name = gc_overrides.get(target, "zgc")
        phase_dir = out_root / target / "smoke"
        res = run_single(
            target=target,
            phase_name="smoke",
            bench_dir=bench_dir,
            java_bin=java_bin,
            run_out_dir=phase_dir,
            mission=mission,
            resolution=resolution,
            warmup_sec=10,
            duration_sec=20,
            startup_only=True,
            timeout_sec=timeout_sec,
            clear_cache=False,
            gc_name=gc_name,
            heap_min=heap_min,
            heap_max=heap_max,
        )
        ok = is_phase_success("smoke", res)
        if not ok:
            any_failed = True
            print_failure_diagnostics(phase_dir, res)
        wall = res.get("startup", {}).get("wallSec")
        rows.append((target, ok, f"{wall:.2f}s" if isinstance(wall, (int, float)) else "N/A", res.get("exitCode")))
        time.sleep(1)

    print("\n" + "=" * 68)
    print(" 冒烟自检汇总")
    print("=" * 68)
    print(f"{'目标':<18} {'状态':<8} {'启动耗时':<12} {'退出码'}")
    print("-" * 68)
    for target, ok, wall_str, rc in rows:
        print(f"{target:<18} {'PASS' if ok else 'FAIL':<8} {wall_str:<12} {rc}")
    print("=" * 68)
    return 1 if any_failed else 0


def export_portable_kit(
    kit_dir: Path,
    search_dirs: list[Path],
    *,
    fr_jar: Path | None = None,
    fr_bench: Path | None = None,
    sso_zip: Path | None = None,
    sso_mods_staged: Path | None = None,
    sectorbench_zip: Path | None = None,
) -> int:
    kit_dir = kit_dir.resolve()
    pkg_dir = kit_dir / "packages"
    sso_mods_dir = pkg_dir / "sso-mods"
    build_dir = kit_dir / "build"
    for d in (kit_dir, pkg_dir, sso_mods_dir, build_dir):
        d.mkdir(parents=True, exist_ok=True)

    print(f"[export] 正在导出跨平台便携基准测试套件到: {kit_dir}")

    for script_name in ("run_benchmark.py", "bench_common.py", "bench.ps1", "bench.sh"):
        src = BENCH_TOOLS_DIR / script_name
        if not src.is_file():
            raise FileNotFoundError(f"缺少待导出脚本: {src}")
        dst = kit_dir / script_name
        shutil.copy2(src, dst)
        if script_name.endswith(".sh") and not bc.IS_WINDOWS:
            dst.chmod(0o755)

    if not AGENT_JAR.is_file():
        raise FileNotFoundError(f"缺少 {AGENT_JAR}，请先运行 tools/bench/build_agent.sh 编译 bench-agent.jar")
    shutil.copy2(AGENT_JAR, build_dir / "bench-agent.jar")

    included: list[str] = ["build/bench-agent.jar"]
    missing: list[str] = []

    win_sso = sso_zip if (sso_zip and sso_zip.is_file()) else find_latest_package(
        search_dirs,
        [
            "SSOptimizer-Standalone-*-windows-x64-obf-with-jdk.zip",
            "SSOptimizer-Standalone-*-windows-x64-obf.zip",
        ],
    )
    if win_sso is not None:
        shutil.copy2(win_sso, pkg_dir / win_sso.name)
        included.append(f"packages/{win_sso.name}")
        print(f"[export] 已收入 Windows SSO 发行包: {win_sso.name}")
    else:
        missing.append("SSOptimizer-Standalone-*-windows-x64-obf-with-jdk.zip（Windows 版 SSO 发行包）")

    mods_dirs: list[Path] = []
    if sso_mods_staged is not None and sso_mods_staged.is_dir():
        mods_dirs.append(sso_mods_staged)
    for d in search_dirs:
        cand = d / "sso-mods"
        if cand.is_dir() and cand not in mods_dirs:
            mods_dirs.append(cand)
    copied_mods: list[str] = []
    seen_mods: set[str] = set()
    for md in mods_dirs:
        for jar in sorted(md.glob("*.jar")):
            if jar.name in seen_mods:
                continue
            shutil.copy2(jar, sso_mods_dir / jar.name)
            seen_mods.add(jar.name)
            copied_mods.append(jar.name)
    if copied_mods:
        included.append(f"packages/sso-mods/ ({', '.join(copied_mods)})")
        print(f"[export] 已收入 SSOMods ({len(copied_mods)} 个): {copied_mods}")
    else:
        missing.append("packages/sso-mods/*.jar（SSOptimizer 扩展子模组）")

    sb_zip = sectorbench_zip if (sectorbench_zip and sectorbench_zip.is_file()) else find_latest_package(
        search_dirs, ["SectorBench-*.zip", "sectorbench-*.zip"]
    )
    if sb_zip is not None:
        shutil.copy2(sb_zip, pkg_dir / sb_zip.name)
        included.append(f"packages/{sb_zip.name}")
        print(f"[export] 已收入 SectorBench: {sb_zip.name}")
    else:
        missing.append("SectorBench-*.zip（SectorBench 基准战役模组）")

    fr_candidates: list[Path] = []
    if fr_jar is not None:
        fr_candidates.append(fr_jar)
    if fr_bench is not None:
        fr_candidates.append(fr_bench / "starsector-core" / "fr.jar")
    for d in search_dirs:
        fr_candidates.append(d / "fr.jar")
        fr_candidates.extend(sorted(d.glob("FastRender*.zip"), key=_package_sort_key, reverse=True))
    fr_copied = False
    for cand in fr_candidates:
        if cand.is_file() and _extract_fr_jar(cand, pkg_dir / "fr.jar"):
            included.append("packages/fr.jar")
            print(f"[export] 已收入 FastRender: {cand}")
            fr_copied = True
            break
    if not fr_copied:
        missing.append("packages/fr.jar（FastRender 插件）")

    hn_zip = find_latest_package(search_dirs, ["hypernova-*.zip", "Hypernova-*.zip"])
    if hn_zip is not None:
        shutil.copy2(hn_zip, pkg_dir / hn_zip.name)
        included.append(f"packages/{hn_zip.name}")
        print(f"[export] 已收入 Hypernova: {hn_zip.name}")
    else:
        missing.append("packages/hypernova-*.zip（Hypernova 模组）")

    sc_zip = find_latest_package(search_dirs, ["StarCore-Engine-*.zip", "starcore-engine-*.zip"])
    if sc_zip is not None:
        shutil.copy2(sc_zip, pkg_dir / sc_zip.name)
        included.append(f"packages/{sc_zip.name}")
        print(f"[export] 已收入 StarCore: {sc_zip.name}")
    else:
        missing.append("packages/StarCore-Engine-*.zip（星核引擎）")

    vopt_win = find_latest_package(search_dirs, ["VramOptimizer*win*.zip", "VramOptimizer*Win*.zip"])
    if vopt_win is not None:
        shutil.copy2(vopt_win, pkg_dir / vopt_win.name)
        included.append(f"packages/{vopt_win.name}")
        print(f"[export] 已收入 Windows 版 VramOptimizer: {vopt_win.name}")
    else:
        missing.append("packages/VramOptimizer-win-x64-sc.zip（可手动放入 packages/，或在安装时加 --download-missing 自动从 GitHub Release 下载）")
        print("[export] 未在本地找到 Windows 版 VramOptimizer，已在 README.md 注明自动下载方式")

    readme_lines = [
        "# SSOptimizer 跨平台便携基准测试套件",
        "",
        "本目录脱离源码仓库独立运行，支持在 Windows 与 Linux 上一键安装、预检、冒烟验证并运行完整对比基准测试。",
        "默认使用统一 `-Xms8g -Xmx8g` 堆配置、`1920x1080` 窗口化分辨率、`sb_modded_std`（1000 DP，30 秒预热 + 275 秒采样）以及 6 组核心目标（`vanilla fr fr_vopt starcore_full sso sso_bc`）。",
        "",
        "## 已包含文件",
        "",
        *(f"- `{item}`" for item in included),
        "",
    ]
    if missing:
        readme_lines.extend([
            "## 缺失的可选或待补包",
            "",
            *(f"- {item}" for item in missing),
            "",
        ])

    readme_lines.extend([
        "## Windows 快速上手（PowerShell）",
        "",
        "请先确保已安装 Python 3（仅使用标准库，不需要安装第三方依赖），接通笔记本电源适配器，并在独立的 PowerShell 或 Windows 终端窗口中执行：",
        "",
        "```powershell",
        "# 1. 隔离克隆游戏并安装全部优化方案（若 packages/ 中没有 Windows 版 VramOptimizer，请加上 --download-missing）",
        ".\\bench.ps1 install --source-game \"D:\\Games\\Starsector\" --download-missing",
        "",
        "# 2. 依次检查环境、电源、文件完整性并快速冒烟启动所有目标",
        ".\\bench.ps1 verify",
        "",
        "# 3. 运行完整基准测试（默认自带断点续跑，结果保存在 results/bench_<时间戳>）",
        ".\\bench.ps1 run",
        "",
        "# 或一步串联安装、预检、冒烟与全量跑分",
        ".\\bench.ps1 all --source-game \"D:\\Games\\Starsector\" --download-missing",
        "```",
        "",
        "## Linux 快速上手（Bash）",
        "",
        "```bash",
        "./bench.sh install --source-game /path/to/starsector --download-missing",
        "./bench.sh verify",
        "./bench.sh run",
        "```",
        "",
        "## 常用覆盖参数",
        "",
        "- 仅测试部分目标：`.\\bench.ps1 run --targets vanilla sso sso_bc`",
        "- 修改堆内存：`.\\bench.ps1 run --heap-min 6g --heap-max 6g`",
        "- 指定输出目录（用于断点续跑同一批次）：`.\\bench.ps1 run --out-dir .\\results\\my_run`",
        "- 跳过 VramOptimizer 的 DDSCreator 交互烘焙：在 `install` 后加 `--skip-vopt-bake`",
        "",
        "## 测试注意事项",
        "",
        "1. 笔记本电脑务必插上交流电源并切换至高性能电源模式，电池供电会显著拉低帧率。",
        "2. 请关闭浏览器、录屏软件与编辑器（VSCode / Cursor / Antigravity），在独立系统终端中执行。",
        "3. 测试过程中请勿锁屏、最小化游戏窗口或让系统进入睡眠状态。",
        "",
    ])

    (kit_dir / "README.md").write_text("\n".join(readme_lines), encoding="utf-8")
    print(f"[export] 便携套件导出完成，使用说明已写入 {kit_dir / 'README.md'}")
    return 0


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
    parser = argparse.ArgumentParser(description="SSOptimizer 跨平台自动化基准测试编排脚本")
    parser.add_argument("--bench-dir", type=Path, default=env_path(ENV_BENCH_DIR))
    parser.add_argument("--source-game", type=Path, default=env_path(ENV_SOURCE_GAME))
    parser.add_argument("--fr-bench", type=Path, default=env_path(ENV_FR_BENCH))
    parser.add_argument("--fr-jar", type=Path, default=None, help="直接指定 fr.jar 或 FastRender*.zip 路径")
    parser.add_argument("--packages-dir", type=Path, default=env_path(ENV_PACKAGES_DIR), help="安装包汇总目录（默认自动检查 tools/bench/packages 与 --dev-dir）")
    parser.add_argument("--dev-dir", type=Path, default=DEFAULT_DEV_DIR)
    parser.add_argument("--sso-zip", type=Path, default=None, help="指定 Windows/Linux SSOptimizer 发行压缩包路径")
    parser.add_argument("--sso-staged", type=Path, default=SSO_STAGED_DIR)
    parser.add_argument("--sso-mods-staged", type=Path, default=SSO_MODS_STAGED_DIR)
    parser.add_argument("--sectorbench-zip", type=Path, default=None, help="指定 SectorBench-*.zip 路径")
    parser.add_argument("--java-bin", type=Path, default=env_path(ENV_JAVA_BIN))
    parser.add_argument("--targets", nargs="+", default=ALL_TARGETS, choices=ALL_TARGETS)
    parser.add_argument("--gc-override", action="append", default=[], help="单独覆盖某组 GC，如 starcore_full=shenandoah")
    parser.add_argument("--heap-min", default=DEFAULT_HEAP_MIN, help=f"统一最小堆大小（默认 {DEFAULT_HEAP_MIN}）")
    parser.add_argument("--heap-max", default=DEFAULT_HEAP_MAX, help=f"统一最大堆大小（默认 {DEFAULT_HEAP_MAX}）")
    parser.add_argument("--mission", default="gl_benchmark")
    parser.add_argument("--res", default="1920x1080")
    parser.add_argument("--warmup-sec", type=int, default=20)
    parser.add_argument("--measure-sec", type=int, default=60)
    parser.add_argument("--timeout-sec", type=int, default=600)
    parser.add_argument("--smoke-timeout-sec", type=int, default=180)
    parser.add_argument("--bake-timeout-sec", type=int, default=600)
    parser.add_argument("--out-dir", type=Path, default=None)
    parser.add_argument("--only-mods", nargs="+", default=None, help="仅拷贝并启用指定的基础模组 ID 列表")
    parser.add_argument("--battle-size", type=int, default=None, help="覆写隔离目录的战场规模（如 1000）")
    parser.add_argument("--download-missing", action="store_true", help="允许从官方 GitHub Release 自动下载缺失的平台对应 VramOptimizer")
    parser.add_argument("--skip-vopt-bake", action="store_true", help="安装时跳过交互式 DDSCreator 烘焙")
    parser.add_argument("--skip-setup", action="store_true")
    parser.add_argument("--skip-cold", action="store_true", help="跳过冷启动与后台烘焙阶段，仅采集战斗数据")
    parser.add_argument("--setup-only", action="store_true")
    parser.add_argument("--skip-sso-bake", action="store_true")
    parser.add_argument("--fix-case", action="store_true")
    parser.add_argument("--resume", action="store_true")
    parser.add_argument("--continue-on-error", action="store_true", help="某阶段报错后不中止，继续执行后续目标")
    parser.add_argument("--doctor", action="store_true", help="执行环境、电源、干扰与前置文件完整性预检")
    parser.add_argument("--smoke", action="store_true", help="对选中目标依次执行快速启动冒烟自检")
    parser.add_argument("--export-kit", type=Path, default=None, help="一键导出脱离源码仓库的跨平台便携测试套件")
    args = parser.parse_args()

    for path_attr in (
        "bench_dir",
        "source_game",
        "fr_bench",
        "fr_jar",
        "packages_dir",
        "dev_dir",
        "sso_zip",
        "sso_staged",
        "sso_mods_staged",
        "sectorbench_zip",
        "java_bin",
        "out_dir",
        "export_kit",
    ):
        val = getattr(args, path_attr, None)
        if isinstance(val, Path):
            setattr(args, path_attr, val.resolve())

    signal.signal(signal.SIGINT, _handle_termination_signal)
    if not bc.IS_WINDOWS and hasattr(signal, "SIGTERM"):
        signal.signal(signal.SIGTERM, _handle_termination_signal)

    search_dirs = collect_search_dirs(args.packages_dir, args.dev_dir)

    if args.export_kit is not None:
        return export_portable_kit(
            args.export_kit,
            search_dirs,
            fr_jar=args.fr_jar,
            fr_bench=args.fr_bench,
            sso_zip=args.sso_zip,
            sso_mods_staged=args.sso_mods_staged,
            sectorbench_zip=args.sectorbench_zip,
        )

    if args.bench_dir is None:
        parser.error(f"必须通过 --bench-dir 或环境变量 {ENV_BENCH_DIR} 指定基准游戏目录")

    if args.doctor:
        return run_doctor(
            args.bench_dir,
            args.java_bin,
            args.source_game,
            args.targets,
            args.mission,
            args.heap_min,
            args.heap_max,
        )

    gc_overrides = parse_gc_overrides(args.gc_override)

    if args.smoke:
        java_bin = resolve_java_bin(args.java_bin, args.source_game, args.bench_dir)
        if not AGENT_JAR.exists():
            if not bc.IS_WINDOWS and (BENCH_TOOLS_DIR / "build_agent.sh").is_file():
                subprocess.check_call([str(BENCH_TOOLS_DIR / "build_agent.sh")])
            else:
                raise FileNotFoundError(f"缺少 {AGENT_JAR}，请先编译或使用便携套件中的 build/bench-agent.jar")
        out_root = (args.out_dir or (BENCH_TOOLS_DIR / "results" / f"smoke_{datetime.now().strftime('%Y%m%d_%H%M%S')}")).resolve()
        out_root.mkdir(parents=True, exist_ok=True)
        return run_smoke(
            args.bench_dir,
            java_bin,
            args.targets,
            gc_overrides,
            args.mission,
            args.res,
            args.smoke_timeout_sec,
            out_root,
            args.heap_min,
            args.heap_max,
        )

    if not args.skip_setup:
        if args.source_game is None:
            parser.error(f"未启用 --skip-setup 时必须指定 --source-game 或 {ENV_SOURCE_GAME}")
        java_bin = setup_bench_env(
            args.bench_dir,
            args.source_game,
            search_dirs,
            fr_jar=args.fr_jar,
            fr_bench=args.fr_bench,
            sso_zip=args.sso_zip,
            sso_staged=args.sso_staged,
            sso_mods_staged=args.sso_mods_staged,
            sectorbench_zip=args.sectorbench_zip,
            explicit_java=args.java_bin,
            only_mods=args.only_mods,
            battle_size=args.battle_size,
            mission=args.mission,
            download_missing=args.download_missing,
            skip_vopt_bake=args.skip_vopt_bake,
        )
    else:
        java_bin = resolve_java_bin(args.java_bin, args.source_game, args.bench_dir)
        if args.fix_case and not bc.IS_WINDOWS:
            alias_count = fix_linux_case_aliases(args.bench_dir)
            print(f"[setup] 已补充建立 {alias_count} 个 Linux 大小写兼容别名")

    if not AGENT_JAR.exists():
        if not bc.IS_WINDOWS and (BENCH_TOOLS_DIR / "build_agent.sh").is_file():
            subprocess.check_call([str(BENCH_TOOLS_DIR / "build_agent.sh")])
        elif not args.setup_only:
            raise FileNotFoundError(f"缺少 {AGENT_JAR}，请先编译或使用便携套件中的 build/bench-agent.jar")

    if args.setup_only:
        return 0

    for w in detect_host_interference():
        print(f"[WARN] {w}")

    default_results_base = (REPO_ROOT / ".dev" / "bench-results") if (REPO_ROOT / ".dev").is_dir() else (BENCH_TOOLS_DIR / "results")
    out_root = (args.out_dir or (default_results_base / datetime.now().strftime("%Y%m%d_%H%M%S"))).resolve()
    out_root.mkdir(parents=True, exist_ok=True)
    duration_sec = args.warmup_sec + args.measure_sec
    env_info = collect_environment(
        java_bin, args.bench_dir, args.mission, args.res, args.warmup_sec, args.measure_sec,
        gc_overrides, heap_min=args.heap_min, heap_max=args.heap_max,
    )
    all_results: dict[str, dict[str, Any]] = {}
    existing_report_path = out_root / "report.json"
    if existing_report_path.exists():
        try:
            existing_report = json.loads(existing_report_path.read_text(encoding="utf-8"))
            if isinstance(existing_report.get("results"), dict):
                all_results.update(existing_report["results"])
                for t_res in all_results.values():
                    if isinstance(t_res, dict) and isinstance(t_res.get("warm"), dict):
                        _update_env_from_sectorbench(env_info, t_res["warm"])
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
        if phase == "warm":
            _update_env_from_sectorbench(env_info, target_res[phase])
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
                clear_cache=True, gc_name=gc_name, heap_min=args.heap_min, heap_max=args.heap_max,
            ))
            if status == "abort":
                return 1
            if status == "failed":
                continue

        if target == "sso_bc" and not args.skip_sso_bake and not args.skip_cold:
            status = execute_phase(target, "bake", target_res, lambda d: run_sso_background_bake(
                target=target, bench_dir=args.bench_dir, java_bin=java_bin, run_out_dir=d,
                mission=args.mission, resolution=args.res, timeout_sec=args.bake_timeout_sec, gc_name=gc_name,
                heap_min=args.heap_min, heap_max=args.heap_max,
            ))
            if status == "abort":
                return 1
            if status == "failed":
                continue

        status = execute_phase(target, "warm", target_res, lambda d: run_single(
            target=target, phase_name="warm", bench_dir=args.bench_dir, java_bin=java_bin,
            run_out_dir=d, mission=args.mission, resolution=args.res, warmup_sec=args.warmup_sec,
            duration_sec=duration_sec, startup_only=False, timeout_sec=args.timeout_sec,
            clear_cache=False, gc_name=gc_name, heap_min=args.heap_min, heap_max=args.heap_max,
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
