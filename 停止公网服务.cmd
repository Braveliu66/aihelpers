@echo off
cd /d "%~dp0"
python scripts\windows-server.py stop
if errorlevel 1 pause
