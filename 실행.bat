@echo off
chcp 65001 >nul
cd /d "%~dp0"
java -jar SmartExpense.jar
if errorlevel 1 pause
