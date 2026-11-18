@echo off
rem 2%%APK - drag .xapk / .apkm / .apks files onto this file to turn them into a single .apk
title 2%%APK XAPK to APK
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0xapk-to-apk.ps1" %*
