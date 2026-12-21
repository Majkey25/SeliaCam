@echo off
setlocal
if "%~1"=="" exit /b 2
if not exist "%~1" mkdir "%~1" || exit /b 1
pushd "%~1" || exit /b 1
cl /nologo /std:c++17 /EHsc /O2 /MT /W4 /LD /guard:cf "%~dp0decoder.cpp" /Fe:SeliaDecode.dll /link mfplat.lib mfuuid.lib wmcodecdspuuid.lib ole32.lib /DYNAMICBASE /NXCOMPAT
set "result=%errorlevel%"
popd
exit /b %result%
