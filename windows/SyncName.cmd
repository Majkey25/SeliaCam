@echo off
setlocal
set "receiver=%LOCALAPPDATA%\SeliaCam\SeliaCam.exe"
if not exist "%receiver%" (
    echo Run Install.cmd first.
    pause
    exit /b 1
)
start "" "%receiver%" --sync-name
