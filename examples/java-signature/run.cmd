@echo off
rem FAQ Platform Java client - compile and run.
rem Usage: run.cmd "how to reset password"
rem Note: -encoding UTF-8 is required; javac reads sources as GBK on Windows by default.
rem Note: keep comments in this file ASCII-only, cmd parses .bat with the OEM codepage.
setlocal
set "DIR=%~dp0"
set "OUT=%DIR%out"
if not exist "%OUT%" mkdir "%OUT%"
javac -encoding UTF-8 -d "%OUT%" "%DIR%FaqClient.java" "%DIR%Example.java"
if errorlevel 1 exit /b 1
java -cp "%OUT%" Example %*
