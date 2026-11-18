@echo off
title 2%%APK uninstall
reg delete "HKCU\Software\Google\Chrome\NativeMessagingHosts\com.twopct.apk" /f >nul 2>&1
reg delete "HKCU\Software\Microsoft\Edge\NativeMessagingHosts\com.twopct.apk" /f >nul 2>&1
reg delete "HKCU\Software\BraveSoftware\Brave-Browser\NativeMessagingHosts\com.twopct.apk" /f >nul 2>&1
rmdir /s /q "%LOCALAPPDATA%\2pctAPK" >nul 2>&1
echo 2%%APK converter helper removed.
pause
