@echo off
setlocal
"%SystemRoot%\System32\WindowsPowerShell\v1.0\powershell.exe" -NoLogo -NoProfile -ExecutionPolicy RemoteSigned -File "%~dp0scripts\start-mall.ps1" %*
if errorlevel 1 (
    pause
    exit /b 1
)
exit /b 0
