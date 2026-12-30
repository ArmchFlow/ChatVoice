cmake_minimum_required(VERSION 3.20)
project(chatvoice-ipc LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

set(CMAKE_RUNTIME_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}")
set(CMAKE_LIBRARY_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}")

if(DEFINED ENV{JAVA8_HOME} AND NOT "$ENV{JAVA8_HOME}" STREQUAL "")
    set(_cv_java8_default "$ENV{JAVA8_HOME}")
else()
    set(_cv_java8_default "")
endif()
set(JAVA8_HOME "${_cv_java8_default}" CACHE PATH "JDK 8 home with include/jni.h (or set JAVA8_HOME env)")

add_library(chatvoice-ipc SHARED chatvoice_ipc.cpp)
target_include_directories(chatvoice-ipc PRIVATE
    "${JAVA8_HOME}/include"
    "${JAVA8_HOME}/include/win32"
)
target_compile_definitions(chatvoice-ipc PRIVATE
    WIN32_LEAN_AND_MEAN
    NOMINMAX
    _CRT_SECURE_NO_WARNINGS
    _JNI_IMPORT_OR_EXPORT_
)
if(MSVC)
    set_property(TARGET chatvoice-ipc PROPERTY MSVC_RUNTIME_LIBRARY "MultiThreaded")
    target_compile_options(chatvoice-ipc PRIVATE /W3 /utf-8)
endif()
set_target_properties(chatvoice-ipc PROPERTIES PREFIX "" OUTPUT_NAME "chatvoice-ipc")
