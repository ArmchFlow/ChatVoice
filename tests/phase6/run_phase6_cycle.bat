@echo off
setlocal
set "ROOT=%~dp0..\.."
set "OUT=%~dp0build\classes"
if not defined JAVA8_HOME set "JAVA8_HOME=%JAVA_HOME%"
set "JAVAC=%JAVA8_HOME%\bin\javac.exe"
set "JAVA=%JAVA8_HOME%\bin\java.exe"
if not defined CHATVOICE_MODEL_DIR set "CHATVOICE_MODEL_DIR=%LOCALAPPDATA%\ChatVoice\data\models\qwen3-tts-1.7b-ru-stress"
if not defined CHATVOICE_PHASE6_EXE set "CHATVOICE_PHASE6_EXE=%ROOT%\native\tts-host\build\cuda\Release\chatvoice-tts-host.exe"
if not defined CHATVOICE_PHASE6_DEVICE set "CHATVOICE_PHASE6_DEVICE=cuda"
if exist "%OUT%" rmdir /s /q "%OUT%"
mkdir "%OUT%"
"%JAVAC%" -source 1.8 -target 1.8 -encoding UTF-8 -Xlint:-options -d "%OUT%" ^
    "%ROOT%\common-core\src\main\java\dev\chatvoice\core\json\Json.java" ^
    "%ROOT%\common-core\src\main\java\dev\chatvoice\core\protocol\Protocol.java" ^
    "%ROOT%\common-core\src\main\java\dev\chatvoice\core\model\PlayerProfile.java" ^
    "%ROOT%\common-core\src\main\java\dev\chatvoice\core\model\ServerProfile.java" ^
    "%ROOT%\common-core\src\main\java\dev\chatvoice\core\model\ServerIdentity.java" ^
    "%ROOT%\common-core\src\main\java\dev\chatvoice\core\profile\ProfileStore.java" ^
    "%ROOT%\common-core\src\main\java\dev\chatvoice\core\profile\ProfileBundle.java" ^
    "%ROOT%\common-core\src\main\java\dev\chatvoice\core\util\ZipUtil.java" ^
    "%ROOT%\common-core\src\main\java\dev\chatvoice\core\voice\CustomVoiceMeta.java" ^
    "%ROOT%\common-core\src\main\java\dev\chatvoice\core\voice\CustomVoiceProfile.java" ^
    "%ROOT%\common-core\src\main\java\dev\chatvoice\core\voice\CustomVoiceStore.java" ^
    "%ROOT%\common-core\src\main\java\dev\chatvoice\core\voice\VoicePack.java" ^
    "%ROOT%\native\ipc-client\java\src\main\java\dev\chatvoice\ipc\NativePipe.java" ^
    "%ROOT%\native\ipc-client\java\src\main\java\dev\chatvoice\ipc\HostClient.java" ^
    "%ROOT%\native\ipc-client\java\src\main\java\dev\chatvoice\ipc\HostProcessManager.java" ^
    "%~dp0VoiceStudioCycleTest.java"
if errorlevel 1 exit /b 3
"%JAVA%" -cp "%OUT%" dev.chatvoice.phase6.VoiceStudioCycleTest ^
    --exe "%CHATVOICE_PHASE6_EXE%" ^
    --ipc-dll "%ROOT%\native\ipc-client\build\chatvoice-ipc.dll" ^
    --talker "%CHATVOICE_MODEL_DIR%\talker-q8_0.gguf" ^
    --tokenizer "%CHATVOICE_MODEL_DIR%\tokenizer-q8_0.gguf" ^
    --device "%CHATVOICE_PHASE6_DEVICE%" ^
    --builtin-dir "%ROOT%\resources\default-voices" ^
    --out-dir "%ROOT%\tests\tmp\phase6" ^
    --report "%ROOT%\tests\results\phase6_cycle.json"
exit /b %ERRORLEVEL%
