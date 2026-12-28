@echo off
setlocal
cd /d "%~dp0..\.."
if not exist ".local\arch-preview\node_modules\mermaid\dist\mermaid.min.js" (
  call npm.cmd install --prefix .local/arch-preview --no-save --ignore-scripts --no-audit --no-fund mermaid@11.17.2
  if errorlevel 1 goto fail
)
node docs/architecture/build.mjs
if errorlevel 1 goto fail
start "" ".local\arch-preview\index.html"
exit /b 0
:fail
pause
exit /b 1
