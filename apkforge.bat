@echo off
REM Usage: apkforge setup ^| decompile app.apk ^| build folder ^| sign app.apk ^| info app.apk
python "%~dp0apkforge.py" %*
if "%~1"=="" pause
