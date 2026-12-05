@echo off
setlocal
call "%~dp0ssoptimizer\Launch.cmd" %*
exit /b %ERRORLEVEL%
