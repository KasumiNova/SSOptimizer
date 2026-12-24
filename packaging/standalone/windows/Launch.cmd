@echo off
setlocal DisableDelayedExpansion

set "SSO_HOME=%~dp0"
if "%SSO_HOME:~-1%"=="\" if not "%SSO_HOME:~-2%"==":\" set "SSO_HOME=%SSO_HOME:~0,-1%"
for %%I in ("%SSO_HOME%\..") do set "SSO_PARENT=%%~fI"

if exist "%SSO_HOME%\runtime\bin\java.exe" (
    set "JAVA_EXE=%SSO_HOME%\runtime\bin\java.exe"
) else if defined JAVA_HOME (
    set "JAVA_EXE=%JAVA_HOME%\bin\java.exe"
) else (
    set "JAVA_EXE=java.exe"
)

if "%~1"=="--help" goto passthrough
if "%~1"=="-h" goto passthrough
if "%~1"=="help" goto passthrough

set "VERB=launch"
set "HAS_VERB=0"
if /i "%~1"=="launch"  set "VERB=launch"  & set "HAS_VERB=1"
if /i "%~1"=="prepare" set "VERB=prepare" & set "HAS_VERB=1"
if /i "%~1"=="config"  set "VERB=config"  & set "HAS_VERB=1"

set "HAS_GAME=0"
call :scan_has_game %*

set "GAME_DIR="
if "%HAS_GAME%"=="1" goto run_main
if exist "%SSO_PARENT%\starsector-core\data\config\settings.json" set "GAME_DIR=%SSO_PARENT%" & goto run_main
if exist "%SSO_PARENT%\data\config\settings.json" set "GAME_DIR=%SSO_PARENT%" & goto run_main
if exist "%SSO_HOME%\work\game-dir.txt" (
    for %%F in ("%SSO_HOME%\work\game-dir.txt") do if %%~zF GTR 0 goto run_main
)

"%SystemRoot%\System32\WindowsPowerShell\v1.0\powershell.exe" -NoProfile -STA -Command ^
  "$work = Join-Path $env:SSO_HOME 'work'; Add-Type -AssemblyName System.Windows.Forms; $d = New-Object Windows.Forms.FolderBrowserDialog; $d.Description = ([string][char]0x9009+[char]0x62E9+' Starsector '+[char]0x6E38+[char]0x620F+[char]0x6839+[char]0x76EE+[char]0x5F55); $d.ShowNewFolderButton = $false; if ($d.ShowDialog() -ne [Windows.Forms.DialogResult]::OK) { exit 2 }; $p = $d.SelectedPath; if ($p.Length -gt 3) { $p = $p.TrimEnd('\') }; $null = [IO.Directory]::CreateDirectory($work); [IO.File]::WriteAllText((Join-Path $work 'game-dir.txt'), $p, [Text.UTF8Encoding]::new($false))"
if not "%ERRORLEVEL%"=="0" exit /b 2
if not exist "%SSO_HOME%\work\game-dir.txt" exit /b 2

:run_main
if "%HAS_VERB%"=="1" (
    call :run_with_verb %*
) else if defined GAME_DIR (
    "%JAVA_EXE%" -cp "%SSO_HOME%\agent.jar" ssoptimizer.standalone.launch.Main %VERB% --home "%SSO_HOME%" --game "%GAME_DIR%" %*
) else (
    "%JAVA_EXE%" -cp "%SSO_HOME%\agent.jar" ssoptimizer.standalone.launch.Main %VERB% --home "%SSO_HOME%" %*
)
set "CODE=%ERRORLEVEL%"
if not "%CODE%"=="0" pause
exit /b %CODE%

:scan_has_game
if "%~1"=="" if "%1"=="" exit /b 0
if "%~1"=="--" exit /b 0
if /i "%~1"=="--game" set "HAS_GAME=1" & exit /b 0
shift
goto scan_has_game

:run_with_verb
set "CMD_VERB=%~1"
shift
set "REST_ARGS="
:collect_rest
if "%~1"=="" if "%1"=="" goto invoke_with_verb
set REST_ARGS=%REST_ARGS% %1
shift
goto collect_rest
:invoke_with_verb
if defined GAME_DIR (
    "%JAVA_EXE%" -cp "%SSO_HOME%\agent.jar" ssoptimizer.standalone.launch.Main %CMD_VERB% --home "%SSO_HOME%" --game "%GAME_DIR%"%REST_ARGS%
) else (
    "%JAVA_EXE%" -cp "%SSO_HOME%\agent.jar" ssoptimizer.standalone.launch.Main %CMD_VERB% --home "%SSO_HOME%"%REST_ARGS%
)
exit /b %ERRORLEVEL%

:passthrough
"%JAVA_EXE%" -cp "%SSO_HOME%\agent.jar" ssoptimizer.standalone.launch.Main %*
exit /b %ERRORLEVEL%
