cmake_minimum_required(VERSION 3.22)
project(luakt LANGUAGES C CXX)

set(CMAKE_C_STANDARD 99)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(LUA_SRC "${CMAKE_CURRENT_SOURCE_DIR}/../../../../luasrc/lua-5.5.1/src")

file(GLOB LUA_SOURCES "${LUA_SRC}/*.c")
list(FILTER LUA_SOURCES EXCLUDE REGEX "/(lua|luac)\\.c$")

add_library(luakt SHARED
        ${LUA_SOURCES}
        generated/Lua55Natives.cpp
)

target_include_directories(luakt PRIVATE
        "${CMAKE_CURRENT_SOURCE_DIR}/generated"
        "${CMAKE_CURRENT_SOURCE_DIR}/jua"
        "${CMAKE_CURRENT_SOURCE_DIR}/mod"
        "${LUA_SRC}"
)

if (ANDROID)
    # 16 KB page size compatibility for Android 15+.
    target_link_options(luakt PRIVATE "-Wl,-z,max-page-size=16384")
    target_link_libraries(luakt log)
else ()
    find_package(JNI REQUIRED)
    target_include_directories(luakt PRIVATE ${JNI_INCLUDE_DIRS})
    if (WIN32)
        # System.loadLibrary("luakt") resolves luakt.dll on Windows.
        set_target_properties(luakt PROPERTIES PREFIX "" OUTPUT_NAME "luakt")
    else ()
        target_link_libraries(luakt ${CMAKE_DL_LIBS} m)
    endif ()
endif ()
