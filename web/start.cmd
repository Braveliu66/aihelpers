@echo off
setlocal
cd /d "%~dp0"
set "STUDENT_TEST="
set "STUDENT_PORT=18773"
if not exist "node_modules\.bin\vite.cmd" (
  call npm.cmd ci
  if errorlevel 1 goto failed
)
call npm.cmd run student
if errorlevel 1 goto failed
node serve.mjs
if not errorlevel 1 exit /b 0
:failed
pause
exit /b 1
