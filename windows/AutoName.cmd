@echo off
setlocal
set "receiver=%LOCALAPPDATA%\SeliaCam\SeliaCam.exe"
if not exist "%LOCALAPPDATA%\SeliaCam\AutoName.cmd" (
    echo Run Install.cmd first.
    pause
    exit /b 1
)
echo Keep the Windows camera name in sync with one USB debugging phone.
echo This reads only the name. It never requests video or audio.
choice /c LSO /m "[L] Start at login, [S] start now only, [O] turn off"
if errorlevel 4 exit /b 1
if errorlevel 3 (
    "%receiver%" --disable-name-watch
    exit /b
)
if errorlevel 2 (
    start "" "%receiver%" --watch-name
    exit /b 0
)
if errorlevel 1 start "" "%receiver%" --enable-name-watch
