@echo off
setlocal
set "CORE=%~dp0.."
set "OUT=%CORE%\build\test-classes"
if not defined JAVA8_HOME set "JAVA8_HOME=%JAVA_HOME%"
set "JAVAC=%JAVA8_HOME%\bin\javac.exe"
set "JAVA=%JAVA8_HOME%\bin\java.exe"
if not exist "%JAVAC%" (
    echo [core-test] ERROR: set JAVA8_HOME to JDK 8 ^(javac not found^)
    exit /b 2
)
if exist "%OUT%" rmdir /s /q "%OUT%"
mkdir "%OUT%"
"%JAVAC%" -source 1.8 -target 1.8 -encoding UTF-8 -Xlint:-options -d "%OUT%" ^
    "%CORE%\src\main\java\dev\chatvoice\core\json\Json.java" ^
    "%CORE%\src\main\java\dev\chatvoice\core\audio\WavValidator.java" ^
    "%CORE%\src\main\java\dev\chatvoice\core\chat\ServerChatParser.java" ^
    "%CORE%\src\main\java\dev\chatvoice\core\protocol\Protocol.java" ^
    "%CORE%\src\main\java\dev\chatvoice\core\model\PlayerProfile.java" ^
    "%CORE%\src\main\java\dev\chatvoice\core\model\ServerProfile.java" ^
    "%CORE%\src\main\java\dev\chatvoice\core\model\ServerIdentity.java" ^
    "%CORE%\src\main\java\dev\chatvoice\core\model\ModelManifest.java" ^
    "%CORE%\src\main\java\dev\chatvoice\core\net\ResumableDownload.java" ^
    "%CORE%\src\main\java\dev\chatvoice\core\speech\ChatTextFilter.java" ^
    "%CORE%\src\main\java\dev\chatvoice\core\storage\ChatVoiceStorage.java" ^
    "%CORE%\src\main\java\dev\chatvoice\core\profile\ProfileStore.java" ^
    "%CORE%\src\main\java\dev\chatvoice\core\profile\ProfileBundle.java" ^
    "%CORE%\src\main\java\dev\chatvoice\core\util\ZipUtil.java" ^
    "%CORE%\src\main\java\dev\chatvoice\core\voice\CustomVoiceMeta.java" ^
    "%CORE%\src\main\java\dev\chatvoice\core\voice\CustomVoiceProfile.java" ^
    "%CORE%\src\main\java\dev\chatvoice\core\voice\CustomVoiceStore.java" ^
    "%CORE%\src\main\java\dev\chatvoice\core\voice\VoicePack.java" ^
    "%CORE%\src\test\java\dev\chatvoice\core\CoreSelfTest.java"
if errorlevel 1 exit /b 3
"%JAVA%" -cp "%OUT%" dev.chatvoice.core.CoreSelfTest
exit /b %ERRORLEVEL%
