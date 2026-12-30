@echo off
setlocal
set "HOST_DIR=%~dp0.."
set "REPO_ROOT=%HOST_DIR%\..\.."
set "QUEN=%REPO_ROOT%\native\third_party\qwentts.cpp"
set "BUILD=%HOST_DIR%\build\cuda"
set "HOOK=%HOST_DIR%\cmake\chatvoice_hook.cmake"

if not defined VCVARS (
    echo [build_cuda] ERROR: set VCVARS to Visual Studio vcvars64.bat
    exit /b 2
)
if not defined NVCC set "NVCC=%CUDA_PATH%\bin\nvcc.exe"
if not defined CUDA_ARCH set "CUDA_ARCH=86-real"
if not exist "%VCVARS%" (
    echo [build_cuda] ERROR: vcvars64.bat not found at "%VCVARS%"
    exit /b 2
)
if not exist "%NVCC%" (
    echo [build_cuda] ERROR: set NVCC or CUDA_PATH ^(nvcc not found^)
    exit /b 3
)
call "%VCVARS%" >nul
if errorlevel 1 exit /b 4

cmake -S "%QUEN%" -B "%BUILD%" -G "Ninja Multi-Config" ^
    -DGGML_CUDA=ON -DGGML_VULKAN=OFF -DGGML_NATIVE=ON ^
    -DCMAKE_CUDA_COMPILER="%NVCC%" -DCMAKE_CUDA_ARCHITECTURES=%CUDA_ARCH% ^
    -DCMAKE_PROJECT_INCLUDE="%HOOK%" -DCHATVOICE_HOST_DIR="%HOST_DIR%"
if errorlevel 1 exit /b 5
cmake --build "%BUILD%" --config Release --target chatvoice-tts-host -j %NUMBER_OF_PROCESSORS%
set "RC=%ERRORLEVEL%"
exit /b %RC%
