@echo off
setlocal
set "dest=%LOCALAPPDATA%\SeliaCam"
if not exist "%dest%" mkdir "%dest%" || exit /b 1
for %%i in (SeliaCam.dll SeliaDecode.dll SeliaCam.exe SyncName.cmd Uninstall.cmd LICENSE) do (
    copy /y "%~dp0%%i" "%dest%\" >nul || goto failed
)
powershell.exe -NoProfile -NonInteractive -Command "$adb = Get-Command adb.exe -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1 -ExpandProperty Source; if (!$adb) { $adb = Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe' }; if (Test-Path -LiteralPath $adb) { [IO.File]::WriteAllText((Join-Path $env:LOCALAPPDATA 'SeliaCam\adb.path'),$adb) } else { Write-Warning 'Install Android SDK Platform-Tools for USB and initial Wi-Fi pairing.' }"
"%SystemRoot%\System32\regsvr32.exe" /s "%dest%\SeliaCam.dll" || goto failed
echo SeliaCam registered for this account. Run SyncName.cmd to read the name from Android.
echo Restart your camera app to refresh its camera list.
exit /b 0
:failed
echo Could not install SeliaCam. Close programs using the camera and try again.
exit /b 1
