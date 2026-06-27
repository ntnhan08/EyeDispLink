@echo off
REM =============================================================================
REM EyeDispLink — build.bat
REM Windows-native build script for Windows App
REM Usage:
REM   build.bat             ^^ build + test
REM   build.bat test        ^^ test only
REM   build.bat release     ^^ release publish
REM =============================================================================

setlocal EnableDelayedExpansion

set ROOT=%~dp0..
set WINDOWS_DIR=%ROOT%\windows-app
set ACTION=%1

echo.
echo ====================================
echo   EyeDispLink Windows Build
echo   Action: %ACTION%
echo ====================================
echo.

REM Check dotnet
where dotnet >nul 2>&1
if %ERRORLEVEL% NEQ 0 (
    echo [ERROR] dotnet not found. Install .NET 9 SDK from https://dot.net
    exit /b 1
)

cd /d "%WINDOWS_DIR%"

if "%ACTION%"=="test" goto :run_tests
if "%ACTION%"=="release" goto :release_publish

REM ── Default: build + test ────────────────────────────────────────────────────
:run_build
echo [BUILD] Restoring NuGet packages...
dotnet restore EyeDispLink.sln
if %ERRORLEVEL% NEQ 0 ( echo [ERROR] Restore failed & exit /b 1 )

echo [BUILD] Building solution (Debug)...
dotnet build EyeDispLink.sln --configuration Debug --no-restore
if %ERRORLEVEL% NEQ 0 ( echo [ERROR] Build failed & exit /b 1 )
echo [OK] Build passed

:run_tests
echo [TEST] Running unit tests...
dotnet test EyeDispLink.sln ^
    --configuration Debug ^
    --no-build ^
    --logger "console;verbosity=normal" ^
    --results-directory "%WINDOWS_DIR%\TestResults"
if %ERRORLEVEL% NEQ 0 ( echo [ERROR] Tests failed & exit /b 1 )
echo [OK] Tests passed
goto :done

REM ── Release publish ───────────────────────────────────────────────────────────
:release_publish
echo [RELEASE] Building Release...
dotnet build EyeDispLink.sln --configuration Release --no-restore
if %ERRORLEVEL% NEQ 0 ( echo [ERROR] Release build failed & exit /b 1 )

echo [TEST] Running tests on Release...
dotnet test EyeDispLink.sln --configuration Release --no-build
if %ERRORLEVEL% NEQ 0 ( echo [ERROR] Release tests failed & exit /b 1 )

echo [PUBLISH] Publishing self-contained executable...
dotnet publish EyeLink.Desktop\EyeLink.Desktop.csproj ^
    --configuration Release ^
    --runtime win-x64 ^
    --self-contained true ^
    --output "%ROOT%\dist\windows" ^
    -p:PublishSingleFile=true ^
    -p:EnableCompressionInSingleFile=true ^
    -p:IncludeNativeLibrariesForSelfExtract=true
if %ERRORLEVEL% NEQ 0 ( echo [ERROR] Publish failed & exit /b 1 )

echo [OK] Published to %ROOT%\dist\windows\EyeDispLink.exe
goto :done

:done
echo.
echo ====================================
echo   Build complete!
echo ====================================
echo.
