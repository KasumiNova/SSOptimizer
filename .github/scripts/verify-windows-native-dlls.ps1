param(
    [string]$NativeDir = "build/standalone/windows/obf/ssoptimizer/native/windows"
)

$ErrorActionPreference = "Stop"

if (-not (Test-Path -LiteralPath $NativeDir -PathType Container)) {
    throw "未找到 Windows 原生库输出目录: $NativeDir"
}

$expectedDlls = @(
    "ssoptimizer_font.dll",
    "ssoptimizer_ime.dll",
    "ssoptimizer_loading.dll",
    "ssoptimizer_render.dll",
    "ssoptimizer_texcompress.dll"
)

$actualDlls = Get-ChildItem -LiteralPath $NativeDir -Filter "*.dll" -File |
    Sort-Object -Property Name

$actualNames = @($actualDlls | ForEach-Object { $_.Name })
$missing = @($expectedDlls | Where-Object { $_ -notin $actualNames })
$unexpected = @($actualNames | Where-Object { $_ -notin $expectedDlls })

if ($missing.Count -gt 0 -or $unexpected.Count -gt 0) {
    throw "Windows 原生库目录文件清单不符合静态链接预期 ($NativeDir)。缺失: [$($missing -join ', ')]，多余: [$($unexpected -join ', ')]"
}

function Resolve-Dumpbin {
    $cmd = Get-Command "dumpbin.exe" -ErrorAction SilentlyContinue
    if ($cmd) {
        return $cmd.Source
    }
    $programFilesX86 = ${env:ProgramFiles(x86)}
    if (-not [string]::IsNullOrWhiteSpace($programFilesX86)) {
        $vswhere = Join-Path $programFilesX86 "Microsoft Visual Studio\Installer\vswhere.exe"
        if (Test-Path -LiteralPath $vswhere -PathType Leaf) {
            $installPath = & $vswhere -latest -products * `
                -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 `
                -property installationPath
            if (-not [string]::IsNullOrWhiteSpace($installPath)) {
                $msvcRoot = Join-Path $installPath "VC\Tools\MSVC"
                if (Test-Path -LiteralPath $msvcRoot -PathType Container) {
                    $candidate = Get-ChildItem -LiteralPath $msvcRoot -Directory |
                        ForEach-Object {
                            $parsedVersion = $null
                            [void][System.Version]::TryParse($_.Name, [ref]$parsedVersion)
                            $exe = Join-Path $_.FullName "bin\Hostx64\x64\dumpbin.exe"
                            if (Test-Path -LiteralPath $exe -PathType Leaf) {
                                [pscustomobject]@{
                                    Version = if ($parsedVersion) { $parsedVersion } else { [System.Version]::new(0, 0) }
                                    Path    = $exe
                                }
                            }
                        } |
                        Sort-Object -Property Version -Descending |
                        Select-Object -First 1
                    if ($candidate) {
                        return $candidate.Path
                    }
                }
            }
        }
    }
    throw "未找到 dumpbin.exe，无法校验 Windows DLL 导入表。"
}

$dumpbin = Resolve-Dumpbin
Write-Host "使用 dumpbin 校验 DLL 导入表: $dumpbin"

$allowedSystemDlls = [System.Collections.Generic.HashSet[string]]::new([System.StringComparer]::OrdinalIgnoreCase)
foreach ($name in @(
    "KERNEL32.dll",
    "USER32.dll",
    "GDI32.dll",
    "OPENGL32.dll",
    "IMM32.dll",
    "ADVAPI32.dll",
    "SHELL32.dll",
    "OLE32.dll",
    "OLEAUT32.dll",
    "WS2_32.dll",
    "BCRYPT.dll",
    "WINMM.dll",
    "NTDLL.dll"
)) {
    [void]$allowedSystemDlls.Add($name)
}

$violations = New-Object System.Collections.Generic.List[string]

foreach ($dll in $actualDlls) {
    $lines = & $dumpbin /nologo /dependents $dll.FullName
    if ($LASTEXITCODE -ne 0) {
        throw "dumpbin 执行失败 ($($dll.Name), exitCode=$LASTEXITCODE)"
    }

    $inDeps = $false
    $deps = New-Object System.Collections.Generic.List[string]
    foreach ($line in $lines) {
        if ($line -match '^\s*Image has the following (delay load )?dependencies:\s*$') {
            $inDeps = $true
            continue
        }
        if ($inDeps) {
            if ($line -match '^\s*Summary\s*$') {
                $inDeps = $false
                continue
            }
            if ($line -match '^\s+([^\s]+\.dll)\s*$') {
                $deps.Add($Matches[1])
            }
        }
    }

    if ($deps.Count -eq 0) {
        throw "未能从 dumpbin 输出解析到任何导入依赖，请检查工具输出格式: $($dll.Name)"
    }

    Write-Host "  $($dll.Name) ($([Math]::Round($dll.Length / 1KB, 1)) KB) -> $($deps -join ', ')"
    foreach ($dep in $deps) {
        $upper = $dep.ToUpperInvariant()
        $allowed = $allowedSystemDlls.Contains($dep) -or
            $upper.StartsWith("API-MS-WIN-CORE-") -or
            $upper.StartsWith("EXT-MS-WIN-")
        if (-not $allowed) {
            $violations.Add("$($dll.Name) 导入了非系统 DLL: $dep")
        }
    }
}

if ($violations.Count -gt 0) {
    throw "检测到非静态链接的外部 DLL 依赖:`n  - $($violations -join "`n  - ")"
}

Write-Host "Windows 原生库静态链接校验通过（共 $($actualDlls.Count) 个 DLL，零非系统依赖）。"
