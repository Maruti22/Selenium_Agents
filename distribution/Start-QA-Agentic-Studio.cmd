@echo off
REM QA Agentic Studio launcher - keep this file next to qa-agentic-studio.jar
title QA Agentic Studio
cd /d "%~dp0"

where java >nul 2>nul
if errorlevel 1 (
  echo Java was not found. Install a JDK 17 or newer, e.g. https://adoptium.net  then run this again.
  pause
  exit /b 1
)

REM Optional settings (remove REM to use):
REM set QA_STUDIO_PORT=8080
REM set GEMINI_API_KEY=your-key
REM set CLAUDE_CODE_CLI=%USERPROFILE%\.local\bin\claude.exe

java -jar "%~dp0qa-agentic-studio.jar"
pause
