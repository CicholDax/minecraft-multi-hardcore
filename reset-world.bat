@echo off
setlocal
REM ===== Delete the world so the next start.bat creates a new one =====
REM A new random seed is used while level-seed in server.properties is empty.

cd /d "%~dp0"

set "PORT="
set "LEVEL="
for /f "tokens=2 delims==" %%A in ('findstr /b "server-port=" server.properties') do set "PORT=%%A"
for /f "tokens=2 delims==" %%A in ('findstr /b "level-name=" server.properties') do set "LEVEL=%%A"
if not defined PORT (
  echo [ERROR] server-port was not found in server.properties.
  pause
  exit /b 1
)
if not defined LEVEL (
  echo [ERROR] level-name was not found in server.properties.
  pause
  exit /b 1
)

netstat -ano | findstr /r /c:":%PORT% .*LISTENING" >nul
if not errorlevel 1 (
  echo [ERROR] The server is running on port %PORT%. Stop it first.
  pause
  exit /b 1
)

if not exist "%LEVEL%\" (
  echo Nothing to delete: "%LEVEL%" does not exist.
  pause
  exit /b 0
)

echo This permanently deletes the world folder:
echo   %CD%\%LEVEL%
echo.
set "ANSWER="
set /p "ANSWER=Type RESET to continue: "
if not "%ANSWER%"=="RESET" (
  echo Cancelled. Nothing was deleted.
  pause
  exit /b 0
)

rmdir /s /q "%LEVEL%"
if exist "%LEVEL%\" (
  echo [ERROR] Could not delete "%LEVEL%". Close anything using it and try again.
  pause
  exit /b 1
)

echo World deleted. Run start.bat to create a new world.
pause
