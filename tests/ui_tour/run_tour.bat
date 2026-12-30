@echo off
setlocal
for %%I in ("%~dp0..\..") do set "ROOT=%%~fI"
set TOUR_TAG=%1
if "%TOUR_TAG%"=="" set TOUR_TAG=compact
set TOUR_MODE=%2
if "%TOUR_MODE%"=="" set TOUR_MODE=all
set TOUR_SCROLL=%3
set EXTRA_SCROLL=
if not "%TOUR_SCROLL%"=="" set EXTRA_SCROLL=-Dchatvoice.uiTour.scroll=%TOUR_SCROLL%
set ROOT_SLASH=%ROOT:\=/%
set JAVA_TOOL_OPTIONS=-Dchatvoice.uiTour=%TOUR_MODE% -Dchatvoice.uiTour.dir=%ROOT_SLASH%/tests/results/ui-tour -Dchatvoice.uiTour.tag=%TOUR_TAG% %EXTRA_SCROLL%
cd /d "%ROOT%\minecraft-adapters\fabric-26.3"
call gradlew.bat runClient --no-daemon > "%ROOT%\tests\logs\ui_tour_console.log" 2>&1
echo EXIT=%ERRORLEVEL% > "%ROOT%\tests\logs\ui_tour_exit.txt"
