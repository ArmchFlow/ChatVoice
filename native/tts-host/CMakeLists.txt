cmake_minimum_required(VERSION 3.20)
project(chatvoice-tts-host LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

# Keep the host executable next to the ggml backend DLLs (Runtime output
# directory of the top-level upstream build) so ggml_backend_load_all and the
# DLL loader find backends without extra PATH setup.
set(CMAKE_RUNTIME_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}")

set(CHV_SOURCES
    src/logger.cpp
    src/probe.cpp
    src/json_writer.cpp
    src/protocol.cpp
    src/win_pipe.cpp
    src/audio_analysis.cpp
    src/accent_engine.cpp
    src/voice_registry.cpp
    src/early_eos.cpp
    src/audio_sender.cpp
    src/host_engine.cpp
    src/host_app.cpp
)

add_library(chatvoice-host-lib STATIC ${CHV_SOURCES})
target_include_directories(chatvoice-host-lib PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/src
    ${CMAKE_CURRENT_SOURCE_DIR}/third_party/onnxruntime
    ${CHATVOICE_QWEN_SRC_DIR}
    ${CHATVOICE_GGML_INCLUDE_DIR}
    ${CHATVOICE_YYJSON_INCLUDE_DIR}
)
target_compile_definitions(chatvoice-host-lib PUBLIC
    WIN32_LEAN_AND_MEAN
    NOMINMAX
    _CRT_SECURE_NO_WARNINGS
    CHATVOICE_HOST_VERSION="0.1.0-phase2"
    CHATVOICE_QWENTTS_COMMIT="f7e9ad57e01b2fb6a3f55785d683e09a19cc0153"
    CHATVOICE_GGML_COMMIT="9b044a1dabb929ba14444fab3fdff5ddebe067ee"
)
if(MSVC)
    target_compile_options(chatvoice-host-lib PRIVATE /W3 /utf-8)
endif()

add_executable(chatvoice-tts-host src/main.cpp)
target_link_libraries(chatvoice-tts-host PRIVATE chatvoice-host-lib)
if(MSVC)
    target_compile_options(chatvoice-tts-host PRIVATE /W3 /utf-8)
endif()

# Prep/test-only probe (not packaged into runtime archives).
add_executable(chatvoice-accent-probe EXCLUDE_FROM_ALL tests/accent_probe.cpp src/accent_engine.cpp)
target_include_directories(chatvoice-accent-probe PRIVATE src third_party/onnxruntime
    ${CMAKE_CURRENT_SOURCE_DIR}/../third_party/qwentts.cpp/vendor/yyjson)
target_link_libraries(chatvoice-accent-probe PRIVATE yyjson)
target_compile_definitions(chatvoice-accent-probe PRIVATE WIN32_LEAN_AND_MEAN NOMINMAX _CRT_SECURE_NO_WARNINGS)
if(MSVC)
    target_compile_options(chatvoice-accent-probe PRIVATE /W3 /utf-8)
endif()
