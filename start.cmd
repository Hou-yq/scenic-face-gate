@echo off
rem scenic-face-gate one-click entry point (double-click friendly).
rem Usage:
rem   start.cmd                  bootstrap + build + run (port from application.yml unless PORT is set)
rem   start.cmd run [args]        same as default; args go to scripts\run.cmd
rem   start.cmd test [args]       bootstrap + scripts\build.cmd test [args]
rem   start.cmd build [args]      bootstrap + package (-q -DskipTests) [args]
rem   start.cmd bootstrap [args]  only scripts\bootstrap.ps1 [args]
rem Environment variables such as PORT, APP_STATE_FILE and SCENIC_JAVA_HOME are inherited.
setlocal EnableExtensions
set "ALL_ARGS=%*"
for %%I in ("%~dp0.") do set "ROOT=%%~fI"
pushd "%ROOT%" || (echo [start] ERROR: cannot enter "%ROOT%" & exit /b 1)

set "MODE=run"
if "%~1"=="" goto :mode_done
if /i "%~1"=="run" goto :mode_run
if /i "%~1"=="test" goto :mode_test
if /i "%~1"=="build" goto :mode_build
if /i "%~1"=="bootstrap" goto :mode_bootstrap
if /i "%~1"=="--help" goto :usage
if /i "%~1"=="-h" goto :usage
if /i "%~1"=="/?" goto :usage
echo [start] ERROR: unknown mode "%~1".
echo.
goto :usage_fail

:mode_run
set "HAS_MODE_ARG=1"
shift
goto :mode_done
:mode_test
set "MODE=test"
set "HAS_MODE_ARG=1"
shift
goto :mode_done
:mode_build
set "MODE=build"
set "HAS_MODE_ARG=1"
shift
goto :mode_done
:mode_bootstrap
set "MODE=bootstrap"
set "HAS_MODE_ARG=1"
shift
goto :mode_done

:mode_done
rem EXTRA is derived from the raw %* text so that arguments like -Dtest=Foo
rem and --app.quality.provider=heuristic keep their "=" sign (shift would split it).
set "EXTRA=%ALL_ARGS%"
if defined HAS_MODE_ARG call set "EXTRA=%%ALL_ARGS:*%MODE%=%%"

rem In run mode EXTRA belongs to the application only; Maven must not see --app.* args.
set "BUILD_EXTRA="
if /i "%MODE%"=="build" set "BUILD_EXTRA=%EXTRA%"

set "STEP_TOTAL=3"
if /i "%MODE%"=="test" set "STEP_TOTAL=2"
if /i "%MODE%"=="build" set "STEP_TOTAL=2"
if /i "%MODE%"=="bootstrap" set "STEP_TOTAL=1"

echo.
echo [start] mode=%MODE%  root=%ROOT%
echo [start] [1/%STEP_TOTAL%] bootstrap: JDK 21 + models + OFIQ 1.0.3
if /i "%MODE%"=="bootstrap" (
  powershell -NoProfile -ExecutionPolicy Bypass -File "%ROOT%\scripts\bootstrap.ps1" %EXTRA%
) else (
  powershell -NoProfile -ExecutionPolicy Bypass -File "%ROOT%\scripts\bootstrap.ps1"
)
if errorlevel 1 goto :fail_bootstrap
if /i "%MODE%"=="bootstrap" goto :success

if /i "%MODE%"=="test" goto :do_test

echo [start] [2/%STEP_TOTAL%] build: scripts\build.cmd -q -DskipTests package
call "%ROOT%\scripts\build.cmd" -q -DskipTests package %BUILD_EXTRA%
if errorlevel 1 goto :fail_build

if /i "%MODE%"=="build" goto :success

echo [start] [3/%STEP_TOTAL%] run: Ctrl+C stops the server
if defined PORT echo [start] URL: http://localhost:%PORT%
if not defined PORT echo [start] URL: http://localhost:<application.yml server.port> ^(set PORT to override^)
call "%ROOT%\scripts\run.cmd" %EXTRA%
if errorlevel 1 goto :fail_run
goto :success

:do_test
echo [start] [2/%STEP_TOTAL%] test: scripts\build.cmd test
call "%ROOT%\scripts\build.cmd" test %EXTRA%
if errorlevel 1 goto :fail_build
goto :success

:success
echo.
echo [start] OK
popd
exit /b 0

:usage
echo Usage:
echo   start.cmd                  bootstrap + build + run ^(port from application.yml unless PORT set^)
echo   start.cmd run [args]       same as default; args go to scripts\run.cmd
echo   start.cmd test [args]      bootstrap + scripts\build.cmd test [args]
echo   start.cmd build [args]     bootstrap + package ^(-q -DskipTests^) [args]
echo   start.cmd bootstrap [args] only scripts\bootstrap.ps1 [args]
echo.
echo Environment: PORT, APP_STATE_FILE, SCENIC_JAVA_HOME, OFIQ_INTEGRATION, ...
popd
exit /b 0

:usage_fail
popd
exit /b 2

:fail_bootstrap
set "RC=%ERRORLEVEL%"
echo.
echo [start] ERROR: bootstrap failed with exit code %RC%. See [bootstrap] messages above.
popd
exit /b %RC%

:fail_build
set "RC=%ERRORLEVEL%"
echo.
echo [start] ERROR: build/test failed with exit code %RC%. See [build] messages above.
popd
exit /b %RC%

:fail_run
set "RC=%ERRORLEVEL%"
echo.
echo [start] ERROR: application exited with code %RC%. If you stopped it with Ctrl+C this is expected.
popd
exit /b %RC%