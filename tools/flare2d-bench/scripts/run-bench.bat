@echo off
setlocal
set "SCRIPT_DIR=%~dp0"
if defined JAVA_BIN (
    set "JAVA_EXE=%JAVA_BIN:"=%"
) else (
    set "JAVA_EXE=java"
)
"%JAVA_EXE%" -Xmx1024m --enable-native-access=ALL-UNNAMED -cp "%SCRIPT_DIR%lib\*" github.kasuminova.flare2d.bench.BenchMain %*
exit /b %ERRORLEVEL%
