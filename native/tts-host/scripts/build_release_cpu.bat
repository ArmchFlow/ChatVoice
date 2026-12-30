@echo off
setlocal
set "HOST_DIR=%~dp0.."
set "REPO_ROOT=%HOST_DIR%\..\.."
set "QUEN=%REPO_ROOT%\native\third_party\qwentts.cpp"
set "BUILD=%HOST_DIR%\build\release_cpu"
set "HOOK=%HOST_DIR%\cmake\chatvoice_hook.cmake"

if not defined VCVARS (
    echo [build_release_cpu] ERROR: set VCVARS to Visual Studio vcvars64.bat
    exit /b 2
)
if not exist "%VCVARS%" (
    echo [build_release_cpu] ERROR: vcvars64.bat not found at "%VCVARS%"
    exit /b 2
)
call "%VCVARS%" >nul
if errorlevel 1 exit /b 3

cmake -S "%QUEN%" -B "%BUILD%" -G "Ninja Multi-Config" ^
    -DGGML_CUDA=OFF -DGGML_VULKAN=OFF -DGGML_NATIVE=OFF ^
    -DGGML_BACKEND_DL=ON -DGGML_CPU_ALL_VARIANTS=ON -DBUILD_SHARED_LIBS=ON ^
    -DCMAKE_PROJECT_INCLUDE="%HOOK%" -DCHATVOICE_HOST_DIR="%HOST_DIR%"
if errorlevel 1 exit /b 4
cmake --build "%BUILD%" --config Release --target chatvoice-tts-host -j %NUMBER_OF_PROCESSORS%
set "RC=%ERRORLEVEL%"
exit /b %RC%
