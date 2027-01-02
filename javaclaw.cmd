@echo off
rem Starts JavaClaw and starts it again whenever it exits with code 75, which it does after a configuration
rem change. Any other exit code stops the loop and is passed on.
rem
rem Usage: javaclaw.cmd <command that starts JavaClaw> [arguments]
rem   e.g. javaclaw.cmd java -jar app\build\libs\app-1.0.0-SNAPSHOT.jar
rem
rem JavaClaw keeps its data in .javaclaw in your user folder; set JAVACLAW_HOME to use another directory.
if "%~1"=="" (
    echo Usage: %~nx0 ^<command that starts JavaClaw^> [arguments] 1>&2
    exit /b 64
)
setlocal
rem Tells JavaClaw that something starts it again, so it exits after a configuration change
set JAVACLAW_SUPERVISED=true
:start
%*
if %ERRORLEVEL% equ 75 (
    echo Starting JavaClaw again 1>&2
    goto start
)
exit /b %ERRORLEVEL%
