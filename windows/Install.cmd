@echo off
setlocal
set "dest=%LOCALAPPDATA%\SeliaCam"
if not exist "%dest%" mkdir "%dest%" || exit /b 1
if exist "%dest%\AutoName.cmd" if exist "%dest%\SeliaCam.exe" (
    "%dest%\SeliaCam.exe" --stop-name-watch
    powershell.exe -NoProfile -NonInteractive -Command "Get-Process SeliaCam -ErrorAction SilentlyContinue | Where-Object Path -eq (Join-Path $env:LOCALAPPDATA 'SeliaCam\SeliaCam.exe') | Wait-Process -Timeout 6 -ErrorAction SilentlyContinue"
)
for %%i in (SeliaDecode.dll SeliaCam.exe SyncName.cmd AutoName.cmd Uninstall.cmd LICENSE) do (
    copy /y "%~dp0%%i" "%dest%\" >nul || goto failed
)
rem Browsers can keep the DirectShow DLL mapped after enumerating cameras.
rem Stage a complete replacement and keep any mapped image alive until the host exits.
set "source=%~dp0SeliaCam.dll"
powershell.exe -NoProfile -NonInteractive -Command ^
 "$ErrorActionPreference='Stop'; $dll=Join-Path $env:dest 'SeliaCam.dll';" ^
 "if (!(Test-Path -LiteralPath $dll) -or ![Linq.Enumerable]::SequenceEqual([IO.File]::ReadAllBytes($dll),[IO.File]::ReadAllBytes($env:source))) {" ^
 "$temp=$dll+'.'+[guid]::NewGuid().ToString('N'); $old=$temp+'.old'; [IO.File]::Copy($env:source,$temp);" ^
 "try { if (Test-Path -LiteralPath $dll) { [IO.File]::Move($dll,$old) }; [IO.File]::Move($temp,$dll) }" ^
 "catch { if ((Test-Path -LiteralPath $old) -and !(Test-Path -LiteralPath $dll)) { [IO.File]::Move($old,$dll) }; throw }" ^
 "finally { if (Test-Path -LiteralPath $temp) { [IO.File]::Delete($temp) } } };" ^
 "Get-ChildItem -LiteralPath $env:dest -File | Where-Object Name -Match '^SeliaCam\.dll\.[0-9a-f]{32}\.old$' | Remove-Item -ErrorAction SilentlyContinue; exit 0" || goto failed
powershell.exe -NoProfile -NonInteractive -Command "$adb = Get-Command adb.exe -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1 -ExpandProperty Source; if (!$adb) { $adb = Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe' }; if (Test-Path -LiteralPath $adb) { [IO.File]::WriteAllText((Join-Path $env:LOCALAPPDATA 'SeliaCam\adb.path'),$adb) } else { Write-Warning 'Install Android SDK Platform-Tools for USB and initial Wi-Fi pairing.' }"
"%SystemRoot%\System32\regsvr32.exe" /s "%dest%\SeliaCam.dll" || goto failed
reg query "HKCU\Software\Microsoft\Windows\CurrentVersion\Run" /v "SeliaCam USB name" >nul 2>nul && start "" "%dest%\SeliaCam.exe" --watch-name
echo SeliaCam registered. Run AutoName.cmd for automatic USB name sync or SyncName.cmd for one update.
echo Restart your camera app to refresh its camera list.
exit /b 0
:failed
echo Could not install SeliaCam. Close programs using the camera and try again.
exit /b 1
