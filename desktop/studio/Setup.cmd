@echo off
setlocal
cd /d "%~dp0" || exit /b 1
if not exist ".venv\Scripts\python.exe" (
  py -3.12 -m venv .venv || goto fail
)
".venv\Scripts\python.exe" -m pip install --only-binary=:all: --disable-pip-version-check -r studio\requirements.txt || goto fail
copy /y "studio\requirements.txt" ".venv\studio-installed.txt" >nul || goto fail
echo Setup complete. Start Lensvia Studio.cmd before your meeting.
exit /b 0
:fail
echo Install Python 3.12 x64 with the Python launcher, then run Setup.cmd again.
pause
exit /b 1
