@echo off
rem Build/test with the project-local Maven wrapper and JDK.
rem Usage: scripts\build.cmd test
rem        scripts\build.cmd -q -DskipTests package
rem Optional override: set SCENIC_JAVA_HOME=<jdk directory>
setlocal EnableExtensions
for %%I in ("%~dp0..") do set "ROOT=%%~fI"
pushd "%ROOT%" || (echo [build] ERROR: cannot enter "%ROOT%" & exit /b 1)

if defined SCENIC_JAVA_HOME (
  set "JDK=%SCENIC_JAVA_HOME%"
) else (
  set "JDK=%ROOT%\.runtime\jdk"
)
if not exist "%JDK%\bin\java.exe" (
  echo [build] ERROR: JDK not found: "%JDK%\bin\java.exe"
  echo [build] Run start.cmd or scripts\bootstrap.ps1 first, or set SCENIC_JAVA_HOME.
  popd
  exit /b 1
)
if not exist "%JDK%\bin\javac.exe" (
  echo [build] ERROR: javac.exe not found under "%JDK%\bin"; a full JDK 21 is required.
  popd
  exit /b 1
)
set "JAVA_HOME=%JDK%"
set "PATH=%JDK%\bin;%PATH%"
set "MAVEN_USER_HOME=%ROOT%\.runtime\maven-home"
set "TEMP=%ROOT%\.runtime\tmp"
set "TMP=%TEMP%"
if not exist "%MAVEN_USER_HOME%" mkdir "%MAVEN_USER_HOME%"
if not exist "%TEMP%" mkdir "%TEMP%"

call "%ROOT%\mvnw.cmd" -B -ntp %*
set "RC=%ERRORLEVEL%"
popd
exit /b %RC%
