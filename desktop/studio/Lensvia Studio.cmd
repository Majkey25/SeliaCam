@echo off
setlocal
cd /d "%~dp0" || exit /b 1
if not exist ".venv\Scripts\pythonw.exe" call Setup.cmd
if errorlevel 1 exit /b 1
start "" ".venv\Scripts\pythonw.exe" -B "studio\studio.py"
