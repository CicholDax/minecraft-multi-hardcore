@echo off
REM Death replay PoC test server (Fabric). Port 25567.
cd /d "%~dp0"
set "JAVA_EXE=java"
for /d %%D in ("C:\Program Files\Eclipse Adoptium\jdk-25*" "C:\Program Files\Eclipse Adoptium\jdk-2[6-9]*") do (
  if exist "%%D\bin\java.exe" set "JAVA_EXE=%%D\bin\java.exe"
)
"%JAVA_EXE%" -Xms2G -Xmx4G -jar fabric-server.jar nogui
pause
