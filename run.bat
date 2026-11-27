@echo off
REM SOSync - build and run on Windows. Needs Java 21 or newer.
cd /d "%~dp0"
if exist out rmdir /s /q out
javac -encoding UTF-8 -d out -sourcepath src src\sosync\Main.java || (pause & exit /b 1)
if not exist web\icons\icon-192.png java tools\IconGen.java web\icons
java -cp out sosync.Main
pause
