@echo off
setlocal
call "%~dp0Launch.cmd" config %*
set "CODE=%ERRORLEVEL%"
if "%CODE%"=="0" if exist "%~dp0work\jvm.args" start "" notepad.exe "%~dp0work\jvm.args"
exit /b %CODE%
