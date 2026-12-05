@echo off
setlocal
REM ===== Build the plugin into plugin\build and install it into plugins =====
REM Run start.bat once first: Paper extracts the libraries used here on first launch.
REM Update these when upgrading Paper.
set "PAPER_API=26.3.build.133-alpha"
set "ADVENTURE=5.2.0"
set "GUAVA=33.6.0-jre"

cd /d "%~dp0"

set "L=libraries"
set "CP=%L%\io\papermc\paper\paper-api\%PAPER_API%\paper-api-%PAPER_API%.jar"
set "CP=%CP%;%L%\net\kyori\adventure-api\%ADVENTURE%\adventure-api-%ADVENTURE%.jar"
set "CP=%CP%;%L%\net\kyori\adventure-key\%ADVENTURE%\adventure-key-%ADVENTURE%.jar"
set "CP=%CP%;%L%\net\kyori\adventure-text-serializer-commons\%ADVENTURE%\adventure-text-serializer-commons-%ADVENTURE%.jar"
set "CP=%CP%;%L%\net\kyori\adventure-text-serializer-gson\%ADVENTURE%\adventure-text-serializer-gson-%ADVENTURE%.jar"
set "CP=%CP%;%L%\net\kyori\adventure-text-serializer-json\%ADVENTURE%\adventure-text-serializer-json-%ADVENTURE%.jar"
set "CP=%CP%;%L%\net\kyori\examination-api\1.3.0\examination-api-1.3.0.jar"
set "CP=%CP%;%L%\net\kyori\option\1.1.0\option-1.1.0.jar"
set "CP=%CP%;%L%\net\md-5\bungeecord-chat\1.21-R0.2-deprecated+build.21\bungeecord-chat-1.21-R0.2-deprecated+build.21.jar"
set "CP=%CP%;%L%\org\jspecify\jspecify\1.0.0\jspecify-1.0.0.jar"
set "CP=%CP%;%L%\com\google\guava\guava\%GUAVA%\guava-%GUAVA%.jar"

if not exist "%L%\io\papermc\paper\paper-api\%PAPER_API%\" (
  echo [ERROR] paper-api %PAPER_API% was not found. Run start.bat once, or update PAPER_API.
  exit /b 1
)

set "OUT=plugin\build"
set "JAR=%OUT%\MultiHardcoreDeathInfo.jar"
if exist "%OUT%\" rmdir /s /q "%OUT%"
mkdir "%OUT%\classes"

javac -nowarn --release 25 -encoding UTF-8 -cp "%CP%" -d "%OUT%\classes" "plugin\src\multihardcore\DeathInfoPlugin.java" "plugin\src\multihardcore\EnderChestCarryOver.java"
if errorlevel 1 (
  echo [ERROR] Compilation failed.
  exit /b 1
)
copy /y "plugin\src\plugin.yml" "%OUT%\classes\" >nul
jar --create --file "%JAR%" -C "%OUT%\classes" .
if errorlevel 1 (
  echo [ERROR] Could not create the jar.
  exit /b 1
)

if not exist "plugins\" mkdir "plugins"
copy /y "%JAR%" "plugins\" >nul
if errorlevel 1 (
  echo [ERROR] Built %JAR%, but could not install it. Stop the server and run this again.
  exit /b 1
)
echo Installed plugins\MultiHardcoreDeathInfo.jar. Restart the server to load it.
