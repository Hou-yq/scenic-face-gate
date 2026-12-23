@echo off
rem Build/test with Maven. Usage: scripts\build.cmd test
setlocal
set "ROOT=%~dp0.."
pushd "%ROOT%"
set "JDK=D:\Softwares\Java\microsoft-jdk-21\jdk-21.0.13.1+2"
if exist "%JDK%\bin\javac.exe" set "JAVA_HOME=%JDK%"
if exist "%JDK%\bin\javac.exe" set "PATH=%JDK%\bin;%PATH%"
set "TEMP=D:\Documents\temp"
set "TMP=D:\Documents\temp"
if not exist "%TEMP%" mkdir "%TEMP%"
call "D:\Softwares\maven\apache-maven-3.9.9\bin\mvn.cmd" -B -ntp %*
set "RC=%ERRORLEVEL%"
popd
exit /b %RC%
