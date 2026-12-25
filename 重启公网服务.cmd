@echo off
cd /d "%~dp0"
python scripts\windows-server.py restart
if errorlevel 1 pause
