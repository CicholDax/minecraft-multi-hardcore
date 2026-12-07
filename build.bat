@echo off
setlocal
REM ===== Build the Fabric mod and set up the server files =====
REM - downloads the Fabric server launcher and the mods listed in mods.lock (checks SHA-512)
REM - builds the mod (mod\) with Gradle and installs it into mods\
REM - installs the ServerReplay settings (config\server-replay.json)
REM Needs Java 25+ (JDK). Gradle itself is downloaded by the wrapper.

cd /d "%~dp0"

REM Use the newest Temurin JDK 25+ for Gradle
for /d %%D in ("C:\Program Files\Eclipse Adoptium\jdk-25*" "C:\Program Files\Eclipse Adoptium\jdk-2[6-9]*") do (
  if exist "%%D\bin\java.exe" set "JAVA_HOME=%%D"
)

powershell -NoProfile -ExecutionPolicy Bypass -File fetch-mods.ps1
if errorlevel 1 (
  echo [ERROR] Could not download the server files.
  exit /b 1
)

call mod\gradlew.bat -p mod build --no-daemon -q
if errorlevel 1 (
  echo [ERROR] The mod build failed.
  exit /b 1
)

if not exist "mods\" mkdir "mods"
REM Remove an older version of the mod, then install the new one
del /q "mods\multi-hardcore-*.jar" 2>nul
copy /y "mod\build\libs\multi-hardcore-*.jar" "mods\" >nul
if errorlevel 1 (
  echo [ERROR] Built the mod, but could not install it. Stop the server and run this again.
  exit /b 1
)
if not exist "config\server-replay\" mkdir "config\server-replay"
copy /y "config\server-replay.json" "config\server-replay\config.json" >nul
echo Installed mods\multi-hardcore jar. Restart the server to load it.
