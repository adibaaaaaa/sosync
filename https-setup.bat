@echo off
REM Creates a self-signed certificate so phones on the same Wi-Fi can use GPS.
REM (Browsers only allow location on https:// pages or localhost.)
cd /d "%~dp0"
if not exist data mkdir data
keytool -genkeypair -alias sosync -keyalg RSA -keysize 2048 -validity 825 ^
  -dname "CN=SOSync Dev" -storetype PKCS12 -keystore data\sosync.p12 ^
  -storepass sosync-dev -keypass sosync-dev
echo.
echo Done. Restart run.bat - it will also listen on https://YOUR-PC-IP:8443
echo On the phone, accept the certificate warning once.
pause
