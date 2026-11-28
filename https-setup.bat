@echo off
REM Creates a self-signed certificate so phones on the same Wi-Fi can use GPS.
REM (Browsers only allow location on https:// pages or localhost.)
cd /d "%~dp0"
if not exist data mkdir data

REM keytool ships with Java but is often not on PATH - find it next to java.exe.
set "KT=keytool"
where keytool >nul 2>nul
if errorlevel 1 (
  for /f "tokens=2 delims==" %%h in ('java -XshowSettings:properties -version 2^>^&1 ^| findstr /c:"java.home"') do set "JH=%%h"
)
if defined JH set "KT=%JH:~1%\bin\keytool.exe"

REM Put every local IPv4 address in the certificate.
for /f "delims=" %%i in ('powershell -NoProfile -Command "(Get-NetIPAddress -AddressFamily IPv4 | Where-Object { $_.IPAddress -notlike '127.*' -and $_.IPAddress -notlike '169.254.*' }).IPAddress -join ',ip:'"') do set "IPS=%%i"

if exist data\sosync.p12 del data\sosync.p12
"%KT%" -genkeypair -alias sosync -keyalg RSA -keysize 2048 -validity 825 ^
  -dname "CN=SOSync Dev" -ext "SAN=dns:localhost,ip:127.0.0.1,ip:%IPS%" ^
  -storetype PKCS12 -keystore data\sosync.p12 -storepass sosync-dev -keypass sosync-dev
if errorlevel 1 (echo Could not create the certificate. & pause & exit /b 1)

echo.
echo Done. Restart run.bat - it will also listen on https://YOUR-PC-IP:8443/app
echo On the phone, accept the certificate warning once.
if "%1"=="" pause
