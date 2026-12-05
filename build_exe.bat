@echo off
REM Builds dist\apkforge.exe on Windows. Needs Python 3.8+ from python.org (tick "Add to PATH").
cd /d "%~dp0"
python -m pip install --upgrade pyinstaller || goto :err
python -m PyInstaller --onefile --name apkforge --clean --icon apkforge.ico --add-data "apkforge.ico;." --add-data "RESOURCES.md;." apkforge.py || goto :err
echo.
echo Built: %~dp0dist\apkforge.exe
echo Double-click it to open the window, or use it from a command prompt:
echo   apkforge.exe decompile MyApp.apk
pause
exit /b 0
:err
echo Build failed.
pause
exit /b 1
