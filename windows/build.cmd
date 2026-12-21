@echo off
setlocal
set "PATH=%ProgramFiles(x86)%\Microsoft Visual Studio\Installer;%PATH%"
if /I not "%VSCMD_ARG_TGT_ARCH%"=="x64" (
  for /f "usebackq tokens=*" %%i in (`"%ProgramFiles(x86)%\Microsoft Visual Studio\Installer\vswhere.exe" -latest -products * -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath`) do call "%%i\Common7\Tools\VsDevCmd.bat" -arch=x64 -host_arch=x64 -no_logo
)
if /I not "%VSCMD_ARG_TGT_ARCH%"=="x64" exit /b 2
set "out=%~dp0..\build\windows"
call "%~dp0filter\build.cmd" "%out%" || exit /b 1
call "%~dp0decoder\build.cmd" "%out%" || exit /b 1
"%windir%\Microsoft.NET\Framework64\v4.0.30319\csc.exe" /nologo /target:winexe /optimize+ /platform:x64 /r:System.Security.dll /out:"%out%\SeliaCam.exe" /win32icon:"%~dp0camera.ico" "%~dp0Receiver.cs" "%~dp0Audio.cs" "%~dp0Network.cs" "%~dp0CameraName.cs" "%~dp0NameWatch.cs" || exit /b 1
for %%f in (Install.cmd SyncName.cmd AutoName.cmd Uninstall.cmd) do copy /y "%~dp0%%f" "%out%\" >nul || exit /b 1
copy /y "%~dp0..\LICENSE" "%out%\" >nul || exit /b 1
echo Built %out%
