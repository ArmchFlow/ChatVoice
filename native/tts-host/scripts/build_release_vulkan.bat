@echo off
setlocal
set "HOST_DIR=%~dp0.."
set "REPO_ROOT=%HOST_DIR%\..\.."
set "QUEN=%REPO_ROOT%\native\third_party\qwentts.cpp"
set "BUILD=%HOST_DIR%\build\release_vulkan"
set "HOOK=%HOST_DIR%\cmake\chatvoice_hook.cmake"

if not defined VCVARS (
    echo [build_release_vulkan] ERROR: set VCVARS to Visual Studio vcvars64.bat
    exit /b 2
)
if not defined VULKAN_SDK (
    echo [build_release_vulkan] ERROR: set VULKAN_SDK to Vulkan SDK root
    exit /b 3
)
if not exist "%VCVARS%" (
    echo [build_release_vulkan] ERROR: vcvars64.bat not found at "%VCVARS%"
    exit /b 2
)
if not exist "%VULKAN_SDK%\Bin\glslc.exe" (
    echo [build_release_vulkan] ERROR: Vulkan SDK glslc.exe not found at %VULKAN_SDK%
    exit /b 3
)
set "PATH=%VULKAN_SDK%\Bin;%PATH%"
set "CMAKE_PREFIX_PATH=%VULKAN_SDK%"
call "%VCVARS%" >nul
if errorlevel 1 exit /b 4

cmake -S "%QUEN%" -B "%BUILD%" -G "Ninja Multi-Config" ^
    -DGGML_VULKAN=ON -DGGML_CUDA=OFF -DGGML_NATIVE=OFF ^
    -DCMAKE_PREFIX_PATH="%VULKAN_SDK%" ^
    -DCMAKE_PROJECT_INCLUDE="%HOOK%" -DCHATVOICE_HOST_DIR="%HOST_DIR%"
if errorlevel 1 exit /b 5
cmake --build "%BUILD%" --config Release --target chatvoice-tts-host -j %NUMBER_OF_PROCESSORS%
set "RC=%ERRORLEVEL%"
exit /b %RC%
