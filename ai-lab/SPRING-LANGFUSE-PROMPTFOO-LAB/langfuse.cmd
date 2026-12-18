@echo off
setlocal
cd /d "%~dp0"
node.exe "setup\langfuse\langfuse.mjs" %*
exit /b %errorlevel%
