@echo off
rem Run the built jar. Usage: scripts\run.cmd  (set PORT to change 8080)
setlocal
set "ROOT=%~dp0.."
pushd "%ROOT%"
if not defined PORT set "PORT=8080"
set "JDK=D:\Softwares\Java\microsoft-jdk-21\jdk-21.0.13.1+2"
if exist "%JDK%\bin\java.exe" (set "JAVA_EXE=%JDK%\bin\java.exe") else (set "JAVA_EXE=java")
set "TEMP=D:\Documents\temp"
set "TMP=D:\Documents\temp"
if not exist "%TEMP%" mkdir "%TEMP%"
if not exist "%ROOT%\models\face_detection_yunet_2023mar.onnx" (
  echo [run] models missing: run node scripts\fetch-models.mjs first
  exit /b 1
)
if not exist "target\scenic-face-gate-0.1.0.jar" (
  echo [run] jar missing: run scripts\build.cmd package -DskipTests first
  exit /b 1
)
"%JAVA_EXE%" -Djava.io.tmpdir="%TEMP%" -Dorg.bytedeco.javacpp.cachedir="%ROOT%\.javacpp-cache" -jar "target\scenic-face-gate-0.1.0.jar" --server.port=%PORT%
set "RC=%ERRORLEVEL%"
popd
exit /b %RC%
