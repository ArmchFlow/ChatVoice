# Injected via -DCMAKE_PROJECT_INCLUDE=<this file> into the pinned upstream qwentts.cpp build.
# Adds the ChatVoice native host target without modifying upstream sources.
if(CHATVOICE_HOST_DIR AND "${CMAKE_CURRENT_SOURCE_DIR}" STREQUAL "${CMAKE_SOURCE_DIR}")
    set(CHATVOICE_QWEN_SRC_DIR "${CMAKE_SOURCE_DIR}/src" CACHE INTERNAL "qwentts.cpp src")
    set(CHATVOICE_GGML_INCLUDE_DIR "${CMAKE_SOURCE_DIR}/ggml/include" CACHE INTERNAL "ggml include")
    set(CHATVOICE_YYJSON_INCLUDE_DIR "${CMAKE_SOURCE_DIR}/vendor/yyjson" CACHE INTERNAL "yyjson include")
    add_subdirectory("${CHATVOICE_HOST_DIR}" "${CMAKE_BINARY_DIR}/chatvoice-host")
    cmake_language(DEFER CALL target_link_libraries chatvoice-tts-host PRIVATE
        qwen-core ggml yyjson Threads::Threads advapi32 shell32 ole32)
endif()
