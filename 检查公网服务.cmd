@echo off
cd /d "%~dp0"
python scripts\windows-server.py status
python scripts\windows-server.py check
pause
