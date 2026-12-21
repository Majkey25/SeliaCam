@echo off
setlocal
cd /d "%~dp0.."
if not exist build\tests mkdir build\tests
javac -d build\tests app\src\main\java\com\majkeylab\seliacam\CaptureAvc.java tests\CaptureAvcTest.java || exit /b 1
java -cp build\tests com.majkeylab.seliacam.CaptureAvcTest || exit /b 1
javac -cp "%ANDROID_HOME%\platforms\android-36\android.jar" -d build\tests app\src\main\java\com\majkeylab\seliacam\LensChoice.java tests\LensChoiceTest.java || exit /b 1
java -cp build\tests com.majkeylab.seliacam.LensChoiceTest || exit /b 1
set "PATH=%ProgramFiles(x86)%\Microsoft Visual Studio\Installer;%PATH%"
if /I not "%VSCMD_ARG_TGT_ARCH%"=="x64" (
  for /f "delims=" %%i in ('vswhere.exe -latest -products * -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath') do call "%%i\Common7\Tools\VsDevCmd.bat" -arch=x64 -host_arch=x64 -no_logo
)
if /I not "%VSCMD_ARG_TGT_ARCH%"=="x64" exit /b 2
if not exist build\windows\SeliaCam.dll call windows\build.cmd || exit /b 1
pushd build\windows
cl /nologo /std:c++17 /EHsc /MT /O2 /W4 /permissive- ..\..\windows\filter\test_filter.cpp ole32.lib strmiids.lib || exit /b 1
.\test_filter.exe || exit /b 1
popd
python windows\decoder\test_decoder.py || exit /b 1
