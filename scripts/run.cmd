@echo off
rem Run the built jar with the project-local JDK.
rem Usage: scripts\run.cmd [extra Spring Boot arguments]
rem Env: PORT (optional; otherwise application.yml server.port), APP_* properties, SCENIC_JAVA_HOME (JDK override)
setlocal EnableExtensions
for %%I in ("%~dp0..") do set "ROOT=%%~fI"
pushd "%ROOT%" || (echo [run] ERROR: cannot enter "%ROOT%" & exit /b 1)

if defined SCENIC_JAVA_HOME (
  set "JDK=%SCENIC_JAVA_HOME%"
) else (
  set "JDK=%ROOT%\.runtime\jdk"
)
set "JAVA_EXE=%JDK%\bin\java.exe"
if not exist "%JAVA_EXE%" (
  echo [run] ERROR: JDK not found: "%JAVA_EXE%"
  echo [run] Run start.cmd or scripts\bootstrap.ps1 first, or set SCENIC_JAVA_HOME.
  popd
  exit /b 1
)

set "JAR=%ROOT%\target\scenic-face-gate-0.1.0.jar"
if not exist "%JAR%" (
  echo [run] ERROR: jar not found: "%JAR%"
  echo [run] Run start.cmd or scripts\build.cmd -q -DskipTests package first.
  popd
  exit /b 1
)
if not exist "%ROOT%\models\face_detection_yunet_2023mar.onnx" (
  echo [run] ERROR: models are missing under "%ROOT%\models"
  echo [run] Run start.cmd or scripts\bootstrap.ps1 first.
  popd
  exit /b 1
)
if not exist "%ROOT%\models\face_recognition_sface_2021dec.onnx" (
  echo [run] ERROR: models are missing under "%ROOT%\models"
  echo [run] Run start.cmd or scripts\bootstrap.ps1 first.
  popd
  exit /b 1
)

set "TEMP=%ROOT%\.runtime\tmp"
set "TMP=%TEMP%"
if not exist "%TEMP%" mkdir "%TEMP%"
set "JAVACPP_CACHE=%ROOT%\.javacpp-cache"
if not exist "%JAVACPP_CACHE%" mkdir "%JAVACPP_CACHE%"

echo [run] java: %JAVA_EXE%
if defined PORT (
  set "PORT_ARG=--server.port=%PORT%"
  echo [run] port override: %PORT%   url: http://localhost:%PORT%
) else (
  set "PORT_ARG="
  echo [run] port: from application.yml server.port ^(set PORT to override^)
)

"%JAVA_EXE%" -Djava.io.tmpdir="%TEMP%" -Dorg.bytedeco.javacpp.cachedir="%JAVACPP_CACHE%" -jar "%JAR%" %PORT_ARG% %*
set "RC=%ERRORLEVEL%"
popd
exit /b %RC%
