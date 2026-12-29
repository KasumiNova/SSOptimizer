[CmdletBinding()]
param(
    [Parameter(Position = 0)]
    [string]$Command = "help",

    [Parameter(ValueFromRemainingArguments = $true)]
    [string[]]$RestArgs = @()
)

$ErrorActionPreference = "Stop"
[Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)
$env:PYTHONUTF8 = "1"

$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$RunnerPy = Join-Path $ScriptDir "run_benchmark.py"

$DefaultTargets = @("vanilla", "fr", "fr_vopt", "ct_fr_vopt_hn", "starcore_full_zink", "sso_bc")
$DefaultHeapMin = "8g"
$DefaultHeapMax = "8g"
$DefaultMission = "sb_modded_std"
$DefaultRes = "1920x1080"
$DefaultWarmupSec = "30"
$DefaultMeasureSec = "275"
$DefaultBattleSize = "1000"
$DefaultExcludeMods = @("moci_shippack", "moci_mechlib", "moci_filmshield")
$DefaultExcludeReason = "FastRender 渲染线程分离未桥接 ARBVertexArrayObject，启用 Moci 机甲包时会在战斗中因 Moci_MeleeHitEffects 抛出 No OpenGL context 崩溃（原版与 SSOptimizer 正常）；为保证 6 组阵容均能完赛统一排除"

function Show-Usage {
    Write-Host ""
    Write-Host "SSOptimizer Windows 基准测试一键工具 (bench.ps1)"
    Write-Host ""
    Write-Host "用法:"
    Write-Host "  .\bench.ps1 <子命令> [覆盖参数...]"
    Write-Host ""
    Write-Host "子命令:"
    Write-Host "  install   隔离克隆游戏，安装全部竞品/SSO/扩展模组/SectorBench 并执行离线预处理"
    Write-Host "  doctor    一键预检系统硬件、笔记本电源、宿主干扰、Java 25+ 与前置文件完整性"
    Write-Host "  smoke     对选中目标依次执行快速启动冒烟自检"
    Write-Host "  verify    依次执行 doctor + smoke"
    Write-Host "  run       一键全量跑分（自动开启 --resume 断点续跑，输出到 results\bench_<时间戳>）"
    Write-Host "  all       依次执行 install -> doctor -> smoke -> run"
    Write-Host "  chart     从已有跑分目录生成单设备报告或双设备海报，不启动游戏"
    Write-Host "  help      显示本帮助信息"
    Write-Host ""
    Write-Host "默认测试参数:"
    Write-Host "  目标:     vanilla fr fr_vopt ct_fr_vopt_hn starcore_full_zink sso_bc"
    Write-Host "  堆内存:   -Xms8g -Xmx8g"
    Write-Host "  战役:     sb_modded_std (1000 DP, 1920x1080, 预热 30s + 采样 275s)"
    Write-Host "  基准目录: 环境变量 SSO_BENCH_DIR 或 <脚本目录>\bench_game"
    Write-Host ""
    Write-Host "常用示例:"
    Write-Host "  .\bench.ps1 install --source-game `"D:\Games\Starsector`" --download-missing"
    Write-Host "  .\bench.ps1 verify --gpu-profile nvidia"
    Write-Host "  .\bench.ps1 run --gpu-profile nvidia"
    Write-Host "  .\bench.ps1 verify --gpu-profile intel"
    Write-Host "  .\bench.ps1 run --gpu-profile intel"
    Write-Host "  .\bench.ps1 chart --report-dir .\results\desktop"
    Write-Host "  .\bench.ps1 chart --laptop-dir .\results\laptop --desktop-dir .\results\desktop"
    Write-Host "  .\bench.ps1 all --source-game `"D:\Games\Starsector`" --gpu-profile nvidia --download-missing"
    Write-Host ""
}

function Find-Python3 {
    $candidates = @(
        @{ Exe = "py"; Prefix = @("-3") },
        @{ Exe = "python"; Prefix = @() },
        @{ Exe = "python3"; Prefix = @() }
    )
    foreach ($cand in $candidates) {
        $cmdInfo = Get-Command $cand.Exe -ErrorAction SilentlyContinue
        if (-not $cmdInfo) {
            continue
        }
        try {
            $checkArgs = @()
            $checkArgs += $cand.Prefix
            $checkArgs += @("-c", "import sys; raise SystemExit(0 if sys.version_info >= (3, 9) else 1)")
            & $cand.Exe @checkArgs *> $null
            if ($LASTEXITCODE -eq 0) {
                return $cand
            }
        } catch {
            continue
        }
    }
    Write-Error @"
未检测到可用的 Python 3.9+ 运行时。
本基准工具链仅依赖 Python 标准库，不需要安装第三方包。
请通过以下任一方式安装 Python 3 后重新打开 PowerShell 窗口：
  1. winget install -e --id Python.Python.3.12
  2. 从 https://www.python.org/downloads/windows/ 下载并勾选 "Add python.exe to PATH"
"@
    exit 1
}

function Test-HasArg {
    param(
        [string[]]$ArgList,
        [string]$FlagName
    )
    foreach ($item in $ArgList) {
        if ($item -eq $FlagName -or $item.StartsWith("$FlagName=")) {
            return $true
        }
    }
    return $false
}

function Build-CommonArgs {
    param([string[]]$UserArgs)
    $list = @()
    if (-not (Test-HasArg $UserArgs "--bench-dir")) {
        $benchDir = if ($env:SSO_BENCH_DIR) { $env:SSO_BENCH_DIR } else { Join-Path $ScriptDir "bench_game" }
        $list += @("--bench-dir", $benchDir)
    }
    if (-not (Test-HasArg $UserArgs "--packages-dir")) {
        $pkgDir = Join-Path $ScriptDir "packages"
        if (Test-Path -LiteralPath $pkgDir -PathType Container) {
            $list += @("--packages-dir", $pkgDir)
        }
    }
    if (-not (Test-HasArg $UserArgs "--mission")) {
        $list += @("--mission", $DefaultMission)
    }
    if (-not (Test-HasArg $UserArgs "--heap-min")) {
        $list += @("--heap-min", $DefaultHeapMin)
    }
    if (-not (Test-HasArg $UserArgs "--heap-max")) {
        $list += @("--heap-max", $DefaultHeapMax)
    }
    if (-not (Test-HasArg $UserArgs "--res")) {
        $list += @("--res", $DefaultRes)
    }
    if (-not (Test-HasArg $UserArgs "--exclude-mods") -and $DefaultExcludeMods.Length -gt 0) {
        $list += "--exclude-mods"
        $list += $DefaultExcludeMods
        if (-not (Test-HasArg $UserArgs "--exclude-reason") -and $DefaultExcludeReason) {
            $list += @("--exclude-reason", $DefaultExcludeReason)
        }
    }
    return $list
}

function Invoke-BenchPython {
    param(
        [hashtable]$PyInfo,
        [string[]]$PyArgs
    )
    $fullArgs = @()
    $fullArgs += $PyInfo.Prefix
    $fullArgs += $RunnerPy
    $fullArgs += $PyArgs
    & $PyInfo.Exe @fullArgs | Out-Host
    return $LASTEXITCODE
}

function Run-Install {
    param([hashtable]$PyInfo, [string[]]$UserArgs)
    $argsList = Build-CommonArgs $UserArgs
    $argsList += "--setup-only"
    if (-not (Test-HasArg $UserArgs "--battle-size")) {
        $argsList += @("--battle-size", $DefaultBattleSize)
    }
    $argsList += $UserArgs
    return (Invoke-BenchPython $PyInfo $argsList)
}

function Run-Doctor {
    param([hashtable]$PyInfo, [string[]]$UserArgs)
    $argsList = Build-CommonArgs $UserArgs
    $argsList += "--doctor"
    if (-not (Test-HasArg $UserArgs "--targets")) {
        $argsList += "--targets"
        $argsList += $DefaultTargets
    }
    $argsList += $UserArgs
    return (Invoke-BenchPython $PyInfo $argsList)
}

function Run-Smoke {
    param([hashtable]$PyInfo, [string[]]$UserArgs)
    $argsList = Build-CommonArgs $UserArgs
    $argsList += "--smoke"
    if (-not (Test-HasArg $UserArgs "--targets")) {
        $argsList += "--targets"
        $argsList += $DefaultTargets
    }
    $argsList += $UserArgs
    return (Invoke-BenchPython $PyInfo $argsList)
}

function Get-ArgValue {
    param(
        [string[]]$ArgList,
        [string]$FlagName
    )
    for ($i = 0; $i -lt $ArgList.Length; $i++) {
        $item = $ArgList[$i]
        if ($item -eq $FlagName -and ($i + 1) -lt $ArgList.Length) {
            return $ArgList[$i + 1]
        }
        if ($item.StartsWith("$FlagName=")) {
            return $item.Substring($FlagName.Length + 1)
        }
    }
    return ""
}

function Run-FullBench {
    param([hashtable]$PyInfo, [string[]]$UserArgs)
    $argsList = Build-CommonArgs $UserArgs
    $argsList += @("--skip-setup", "--resume")
    if (-not (Test-HasArg $UserArgs "--targets")) {
        $argsList += "--targets"
        $argsList += $DefaultTargets
    }
    if (-not (Test-HasArg $UserArgs "--warmup-sec")) {
        $argsList += @("--warmup-sec", $DefaultWarmupSec)
    }
    if (-not (Test-HasArg $UserArgs "--measure-sec")) {
        $argsList += @("--measure-sec", $DefaultMeasureSec)
    }
    if (-not (Test-HasArg $UserArgs "--out-dir")) {
        $stamp = Get-Date -Format "yyyyMMdd_HHmmss"
        $gpuTag = Get-ArgValue $UserArgs "--gpu-profile"
        $dirName = if ($gpuTag -and $gpuTag -ne "auto") { "bench_${gpuTag}_$stamp" } else { "bench_$stamp" }
        $outDir = Join-Path (Join-Path $ScriptDir "results") $dirName
        $argsList += @("--out-dir", $outDir)
    }
    $argsList += $UserArgs
    return (Invoke-BenchPython $PyInfo $argsList)
}

$cmdLower = $Command.ToLowerInvariant()
if ($cmdLower -in @("help", "-h", "--help")) {
    Show-Usage
    exit 0
}

if (-not (Test-Path -LiteralPath $RunnerPy -PathType Leaf)) {
    Write-Error "未找到核心脚本: $RunnerPy"
    exit 1
}

$PyInfo = Find-Python3

switch ($cmdLower) {
    "chart" {
        $RunnerPy = Join-Path $ScriptDir "render_benchmark_chart.py"
        exit (Invoke-BenchPython $PyInfo $RestArgs)
    }
    "install" {
        exit (Run-Install $PyInfo $RestArgs)
    }
    "doctor" {
        exit (Run-Doctor $PyInfo $RestArgs)
    }
    "smoke" {
        exit (Run-Smoke $PyInfo $RestArgs)
    }
    "verify" {
        $rc = Run-Doctor $PyInfo $RestArgs
        if ($rc -ne 0) { exit $rc }
        exit (Run-Smoke $PyInfo $RestArgs)
    }
    "run" {
        exit (Run-FullBench $PyInfo $RestArgs)
    }
    "all" {
        $rc = Run-Install $PyInfo $RestArgs
        if ($rc -ne 0) { exit $rc }
        $rc = Run-Doctor $PyInfo $RestArgs
        if ($rc -ne 0) { exit $rc }
        $rc = Run-Smoke $PyInfo $RestArgs
        if ($rc -ne 0) { exit $rc }
        exit (Run-FullBench $PyInfo $RestArgs)
    }
    default {
        Write-Host "[ERROR] 未知子命令: $Command" -ForegroundColor Red
        Show-Usage
        exit 2
    }
}
