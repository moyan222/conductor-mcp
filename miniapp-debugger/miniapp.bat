@echo off
setlocal
chcp 65001 >nul
title MiniApp Debugger - 沫颜
cd /d "%~dp0"

where python >nul 2>nul
if errorlevel 1 (
    echo [ERROR] Python not found. Install Python 3.10+ and add it to PATH.
    pause
    exit /b 1
)

python -c "import frida, websockets, google.protobuf, PySide6" >nul 2>nul
if errorlevel 1 (
    echo [ERROR] Missing dependencies.
    echo Run:
    echo     pip install -r "%~dp0requirements.txt"
    pause
    exit /b 1
)

where pythonw >nul 2>nul
if errorlevel 1 (
    start "" python "%~dp0miniapp_gui.py"
) else (
    start "" pythonw "%~dp0miniapp_gui.py"
)
exit /b 0
