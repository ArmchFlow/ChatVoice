@echo off
setlocal
set "IPC_DIR=%~dp0.."
set "NATIVE=%IPC_DIR%\native"
set "BUILD=%IPC_DIR%\build"

if not defined VCVARS (
    echo [build_ipc] ERROR: set VCVARS to Visual Studio vcvars64.bat
    exit /b 2
)
if not exist "%VCVARS%" (
    echo [build_ipc] ERROR: vcvars64.bat not found at "%VCVARS%"
    exit /b 2
)
if not defined JAVA8_HOME (
    echo [build_ipc] ERROR: set JAVA8_HOME to JDK 8
    exit /b 2
)
call "%VCVARS%" >nul
if errorlevel 1 exit /b 3

cmake -S "%NATIVE%" -B "%BUILD%" -G Ninja -DCMAKE_BUILD_TYPE=Release ^
    -DJAVA8_HOME="%JAVA8_HOME%"
if errorlevel 1 exit /b 4
cmake --build "%BUILD%" -j %NUMBER_OF_PROCESSORS%
set "RC=%ERRORLEVEL%"
exit /b %RC%
