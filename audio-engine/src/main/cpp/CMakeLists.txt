cmake_minimum_required(VERSION 3.22.1)

project("audiolame")

file(GLOB LAME_SOURCES "${CMAKE_CURRENT_SOURCE_DIR}/lamemp3/*.c")

add_library(lamemp3 STATIC ${LAME_SOURCES})
target_include_directories(lamemp3 PUBLIC "${CMAKE_CURRENT_SOURCE_DIR}/lamemp3")
target_compile_definitions(
        lamemp3
        PRIVATE
        STDC_HEADERS
        HAVE_STDINT_H
        HAVE_INTTYPES_H
        HAVE_ERRNO_H
        HAVE_INTTYPES_H)
target_compile_options(lamemp3 PRIVATE -O2 -w)

add_library(
        audiolame
        SHARED
        lame_stream_jni.cpp
        pcm_processor.cpp)

target_include_directories(
        audiolame
        PRIVATE
        "${CMAKE_CURRENT_SOURCE_DIR}"
        "${CMAKE_CURRENT_SOURCE_DIR}/lamemp3")

target_compile_options(audiolame PRIVATE -O2 -Wall -Wextra)
target_link_options(audiolame PRIVATE "-Wl,-z,max-page-size=16384")

find_library(log-lib log)

target_link_libraries(
        audiolame
        PRIVATE
        lamemp3
        ${log-lib})
