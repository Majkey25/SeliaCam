@echo off
setlocal
cd /d "%~dp0" || exit /b 1
if not exist ".venv\Scripts\pythonw.exe" goto setup
fc /b "studio\requirements.txt" ".venv\studio-installed.txt" >nul 2>nul
if not errorlevel 1 goto launch
:setup
call Setup.cmd
if errorlevel 1 exit /b 1
:launch
start "" ".venv\Scripts\pythonw.exe" -B "studio\studio.py"
