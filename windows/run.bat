@echo off
setlocal
title Media Collector
cd /d "%~dp0"
if exist ".venv\Scripts\python.exe" (
    ".venv\Scripts\python.exe" -m collector
) else (
    python -m collector
)
set "APP_EXIT=%ERRORLEVEL%"
if not "%APP_EXIT%"=="0" if /i not "%~1"=="--launcher" pause
exit /b %APP_EXIT%
