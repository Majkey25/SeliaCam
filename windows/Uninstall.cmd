@echo off
setlocal
set "dest=%LOCALAPPDATA%\SeliaCam"
if exist "%dest%\AutoName.cmd" if exist "%dest%\SeliaCam.exe" "%dest%\SeliaCam.exe" --disable-name-watch
if not exist "%dest%\SeliaCam.dll" exit /b 0
"%SystemRoot%\System32\regsvr32.exe" /u /s "%dest%\SeliaCam.dll" || exit /b 1
echo SeliaCam unregistered. You may now delete "%dest%" after closing video apps.
