@echo off
REM Death replay PoC test server (Fabric). Port 25567.
cd /d "%~dp0"
REM Also works when run from poc\fabric-replay (the copy setup.ps1 puts in server\ is the real one)
if not exist fabric-server.jar if exist server\fabric-server.jar cd server
if not exist fabric-server.jar (
  echo [ERROR] fabric-server.jar not found. Run setup.ps1 first.
  pause
  exit /b 1
)
set "JAVA_EXE=java"
for /d %%D in ("C:\Program Files\Eclipse Adoptium\jdk-25*" "C:\Program Files\Eclipse Adoptium\jdk-2[6-9]*") do (
  if exist "%%D\bin\java.exe" set "JAVA_EXE=%%D\bin\java.exe"
)
"%JAVA_EXE%" -Xms2G -Xmx4G -jar fabric-server.jar nogui
pause
