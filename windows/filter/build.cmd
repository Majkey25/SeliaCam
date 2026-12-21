@echo off
setlocal
if "%~1"=="" exit /b 2
if /I not "%VSCMD_ARG_TGT_ARCH%"=="x64" exit /b 2
if not exist "%~1" mkdir "%~1" || exit /b 1
pushd "%~1" || exit /b 1
cl /nologo /std:c++17 /EHsc /permissive- /W4 /O2 /MT /LD /guard:cf /utf-8 "%~dp0device.cpp" /Fe:SeliaCam.dll /link /def:"%~dp0camera.def" /guard:cf /dynamicbase /nxcompat /opt:ref /opt:icf ole32.lib advapi32.lib strmiids.lib
set "result=%errorlevel%"
popd
exit /b %result%
