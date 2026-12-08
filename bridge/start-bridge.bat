@echo off
chcp 65001 >nul
setlocal
cd /d "%~dp0"
set PYTHONUNBUFFERED=1
set PYTHONIOENCODING=utf-8

if not exist "config.yaml" (
  echo [ERROR] config.yaml not found. Copy config.example.yaml to config.yaml first.
  pause
  exit /b 1
)

if not exist ".venv\Scripts\agy-bridge.exe" (
  echo [ERROR] .venv\Scripts\agy-bridge.exe not found. Please install the bridge venv first.
  pause
  exit /b 1
)

echo Starting Antigravity Remote Bridge on Default Windows Desktop...
echo (Keep this window open for Desktop Antigravity two-way control)
echo.
".venv\Scripts\agy-bridge.exe" serve --config config.yaml
set EXIT_CODE=%ERRORLEVEL%
if not "%EXIT_CODE%"=="0" (
  echo.
  echo Bridge exited with code %EXIT_CODE%.
  pause
)
endlocal
