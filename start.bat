@echo off
setlocal enabledelayedexpansion
REM ===== Fabric Minecraft Server launcher =====
REM Memory allocation (Xmx=max, Xms=initial). Adjust to your PC's RAM.
set MEMORY=6G

cd /d "%~dp0"

REM ===== Locate Java 25+ (Minecraft 26.x requires Java 25 or newer) =====
REM Does not rely on environment variables. Prefers the newest matching JDK.
set "JAVA_EXE="

REM 1) Search Eclipse Adoptium (Temurin) for JDK 25 or newer (newest wins)
for /d %%D in ("C:\Program Files\Eclipse Adoptium\jdk-25*" "C:\Program Files\Eclipse Adoptium\jdk-2[6-9]*" "C:\Program Files\Eclipse Adoptium\jdk-3*") do (
  if exist "%%D\bin\java.exe" set "JAVA_EXE=%%D\bin\java.exe"
)

REM 2) Fall back to JAVA_HOME if it is set and valid
if not defined JAVA_EXE (
  if defined JAVA_HOME if exist "%JAVA_HOME%\bin\java.exe" set "JAVA_EXE=%JAVA_HOME%\bin\java.exe"
)

REM 3) Fall back to java on PATH
if not defined JAVA_EXE (
  where java >nul 2>&1 && set "JAVA_EXE=java"
)

if not defined JAVA_EXE (
  echo [ERROR] Java 25 or newer was not found.
  echo Minecraft 26.x requires Java 25+. Please install Eclipse Adoptium Temurin 25.
  echo.
  pause
  exit /b 1
)

if not exist "fabric-server-launch.jar" (
  echo [ERROR] fabric-server-launch.jar was not found. Run build.bat first.
  pause
  exit /b 1
)

echo Using Java: !JAVA_EXE!
echo.

:run
REM ===== The "next world" button leaves this marker: delete the ended world =====
if exist "next-world.requested" (
  echo Deleting the ended world...
  rmdir /s /q "world"
  if exist "world\" (
    echo [ERROR] Could not delete the world folder. Close anything using it and run start.bat again.
    pause
    exit /b 1
  )
  REM Recordings of the ended world (death replays in recordings\deaths are kept)
  if exist "recordings\players\" rmdir /s /q "recordings\players"
  if exist "recordings\chunks\" rmdir /s /q "recordings\chunks"
  del "next-world.requested"
)

REM ===== Install the datapack so the rule also applies to a freshly created world =====
robocopy "datapack\multi_hardcore" "world\datapacks\multi_hardcore" /MIR /NJH /NJS /NFL /NDL >nul
if errorlevel 8 (
  echo [ERROR] Failed to install the multi_hardcore datapack. Aborting.
  pause
  exit /b 1
)

"!JAVA_EXE!" -Xmx%MEMORY% -Xms%MEMORY% ^
  -XX:+UseG1GC -XX:+ParallelRefProcEnabled -XX:MaxGCPauseMillis=200 ^
  -XX:+UnlockExperimentalVMOptions -XX:+DisableExplicitGC ^
  -XX:G1NewSizePercent=30 -XX:G1MaxNewSizePercent=40 -XX:G1HeapRegionSize=8M ^
  -XX:G1ReservePercent=20 -XX:G1MixedGCCountTarget=4 ^
  -Dusing.aikars.flags=https://mcflags.emc.gs -Daikars.new.flags=true ^
  -jar fabric-server-launch.jar --nogui

if exist "next-world.requested" goto run

echo.
echo Server stopped. Press any key to close this window.
pause
