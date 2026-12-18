@echo off
setlocal EnableExtensions DisableDelayedExpansion
cd /d "%~dp0"
if /i "%~1"=="setup" goto setup
set "PROMPTFOO_DISABLE_TELEMETRY=1"
set "PROMPTFOO_DISABLE_UPDATE=1"
set "TUTORIAL_BASE_URL=http://127.0.0.1:8089"
if defined TUTORIAL_PORT set "TUTORIAL_BASE_URL=http://127.0.0.1:%TUTORIAL_PORT%"
set "PROMPTFOO_ENTRY=promptfoo\dist\src\entrypoint.js"
set "PROMPTFOO_NPM_ROOT=%APPDATA%\npm\node_modules"
if not exist "%PROMPTFOO_NPM_ROOT%\%PROMPTFOO_ENTRY%" for /f "delims=" %%P in ('npm.cmd root --global') do set "PROMPTFOO_NPM_ROOT=%%P"
if not exist "%PROMPTFOO_NPM_ROOT%\%PROMPTFOO_ENTRY%" goto missing
node.exe "%PROMPTFOO_NPM_ROOT%\%PROMPTFOO_ENTRY%" %*
exit /b %errorlevel%

:setup
call npm.cmd install --global --prefix "%APPDATA%\npm" promptfoo@0.125.1
exit /b %errorlevel%

:missing
>&2 echo Install Promptfoo first with .\promptfoo.cmd setup.
exit /b 2
