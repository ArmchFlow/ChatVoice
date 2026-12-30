@echo off
setlocal
set "IPC_DIR=%~dp0.."
set "REPO_ROOT=%IPC_DIR%\..\.."
set "OUT=%IPC_DIR%\java\build"
set "CLASSES=%OUT%\classes"
if not defined JAVA8_HOME set "JAVA8_HOME=%JAVA_HOME%"
set "JAVAC=%JAVA8_HOME%\bin\javac.exe"
set "JAR=%JAVA8_HOME%\bin\jar.exe"
if not exist "%JAVAC%" (
    echo [build_java] ERROR: set JAVA8_HOME to JDK 8 ^(javac not found^)
    exit /b 2
)
if exist "%CLASSES%" rmdir /s /q "%CLASSES%"
mkdir "%CLASSES%"
"%JAVAC%" -source 1.8 -target 1.8 -encoding UTF-8 -Xlint:-options -d "%CLASSES%" ^
    "%REPO_ROOT%\common-core\src\main\java\dev\chatvoice\core\json\Json.java" ^
    "%REPO_ROOT%\common-core\src\main\java\dev\chatvoice\core\protocol\Protocol.java" ^
    "%IPC_DIR%\java\src\main\java\dev\chatvoice\ipc\NativePipe.java" ^
    "%IPC_DIR%\java\src\main\java\dev\chatvoice\ipc\HostClient.java" ^
    "%IPC_DIR%\java\src\main\java\dev\chatvoice\ipc\HostProcessManager.java" ^
    "%IPC_DIR%\java\src\test\java\dev\chatvoice\ipc\test\IpcHarness.java"
if errorlevel 1 exit /b 3
"%JAR%" cf "%OUT%\chatvoice-ipc-client.jar" -C "%CLASSES%" .
if errorlevel 1 exit /b 4
echo [build_java] OK: %OUT%\chatvoice-ipc-client.jar
exit /b 0
