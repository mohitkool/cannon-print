@echo off
title CleanPrint Wi-Fi Print Bridge
echo ====================================================
echo   CleanPrint Wi-Fi Print Bridge (Canon G2000)
echo ====================================================
echo.
powershell -NoProfile -Command "Get-NetIPAddress -AddressFamily IPv4 | Where-Object { $_.IPAddress -notlike '127.*' -and $_.IPAddress -notlike '169.254.*' } | ForEach-Object { Write-Host ('  Phone CleanPrint -> Add IP: ' + $_.IPAddress + '   Port: 631  (' + $_.InterfaceAlias + ')') -ForegroundColor Cyan }"
echo.
echo   Keep this window open while printing over Wi-Fi.
echo ====================================================
echo.
node "%~dp0pc-bridge\server.js"
pause
