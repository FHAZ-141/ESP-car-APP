@echo off
cd /d "%~dp0"
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0selfcheck-wheel-sign.ps1"
echo.
pause
