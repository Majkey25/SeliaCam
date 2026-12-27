@echo off
setlocal
cd /d "%~dp0.."
if not exist build\tests mkdir build\tests
javac -d build\tests app\src\main\java\com\majkeylab\seliacam\CameraLabel.java tests\CameraLabelTest.java || exit /b 1
java -cp build\tests com.majkeylab.seliacam.CameraLabelTest || exit /b 1
javac -d build\tests app\src\main\java\com\majkeylab\seliacam\CaptureAvc.java tests\CaptureAvcTest.java || exit /b 1
java -cp build\tests com.majkeylab.seliacam.CaptureAvcTest || exit /b 1
javac -d build\tests app\src\main\java\com\majkeylab\seliacam\StreamRate.java tests\StreamRateTest.java || exit /b 1
java -cp build\tests com.majkeylab.seliacam.StreamRateTest || exit /b 1
javac -cp "%ANDROID_HOME%\platforms\android-36\android.jar" -d build\tests app\src\main\java\com\majkeylab\seliacam\LensChoice.java tests\LensChoiceTest.java || exit /b 1
java -cp build\tests com.majkeylab.seliacam.LensChoiceTest || exit /b 1
set "src=app\src\main\java\com\majkeylab\seliacam"
javac -cp "%ANDROID_HOME%\platforms\android-36\android.jar" -d build\tests "%src%\Motion.java" "%src%\Reaction.java" "%src%\Signals.java" tests\SignalsTest.java || exit /b 1
java -cp build\tests com.majkeylab.seliacam.SignalsTest || exit /b 1
"%windir%\Microsoft.NET\Framework64\v4.0.30319\csc.exe" /nologo /target:exe /main:CameraNameTest /platform:x64 /r:System.Security.dll /out:build\tests\CameraNameTest.exe tests\CameraNameTest.cs windows\CameraName.cs || exit /b 1
build\tests\CameraNameTest.exe || exit /b 1
"%windir%\Microsoft.NET\Framework64\v4.0.30319\csc.exe" /nologo /target:exe /main:NameTransportTest /platform:x64 /r:System.Security.dll /out:build\tests\NameTransportTest.exe tests\NameTransportTest.cs windows\CameraName.cs windows\Network.cs windows\NameWatch.cs || exit /b 1
build\tests\NameTransportTest.exe || exit /b 1
set "PATH=%ProgramFiles(x86)%\Microsoft Visual Studio\Installer;%PATH%"
if /I not "%VSCMD_ARG_TGT_ARCH%"=="x64" (
  for /f "delims=" %%i in ('vswhere.exe -latest -products * -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath') do call "%%i\Common7\Tools\VsDevCmd.bat" -arch=x64 -host_arch=x64 -no_logo
)
if /I not "%VSCMD_ARG_TGT_ARCH%"=="x64" exit /b 2
call windows\build.cmd || exit /b 1
pushd build\windows
cl /nologo /std:c++17 /EHsc /MT /O2 /W4 /permissive- ..\..\windows\filter\test_filter.cpp ole32.lib strmiids.lib || exit /b 1
.\test_filter.exe || exit /b 1
popd
python windows\decoder\test_decoder.py || exit /b 1
