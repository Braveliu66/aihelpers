@echo off
cd /d "%~dp0"
python scripts\windows-server.py start
if errorlevel 1 pause
