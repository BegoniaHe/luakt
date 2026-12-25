cmake_minimum_required(VERSION 3.25)
project(luakt LANGUAGES C CXX)

set(CMAKE_C_STANDARD 99)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(DREAMLUA_URL "https://www.gitlink.org.cn/Begonia/dreamlua")
set(LUA_SRC "${CMAKE_CURRENT_SOURCE_DIR}/../../../../luasrc/dreamlua")

# dreamlua publishes no releases, so only the branch is tracked. Clone the
# latest master when missing; scripts/fetch-luasrc.sh refreshes an existing
# clone.
if (NOT EXISTS "${LUA_SRC}/lapi.c")
    find_package(Git REQUIRED)
    message(STATUS "Cloning dreamlua master from ${DREAMLUA_URL}")
    execute_process(
            COMMAND "${GIT_EXECUTABLE}" clone --depth 1 --branch master "${DREAMLUA_URL}" "${LUA_SRC}"
            RESULT_VARIABLE DREAMLUA_CLONE_RESULT
    )
    if (NOT DREAMLUA_CLONE_RESULT EQUAL 0)
        message(FATAL_ERROR "Failed to clone dreamlua from ${DREAMLUA_URL}")
    endif ()
endif ()

file(GLOB LUA_SOURCES "${LUA_SRC}/*.c")
list(FILTER LUA_SOURCES EXCLUDE REGEX "/(lua|luac|onelua)\\.c$")

# The interpreter libraries (re, zlib) link the vendored static PCRE2 and
# zlib; compiling them for the shared luakt library needs position-independent
# code.
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
add_subdirectory("${LUA_SRC}/3rd/pcre2" "${CMAKE_CURRENT_BINARY_DIR}/3rd/pcre2" EXCLUDE_FROM_ALL SYSTEM)
add_subdirectory("${LUA_SRC}/3rd/zlib" "${CMAKE_CURRENT_BINARY_DIR}/3rd/zlib" EXCLUDE_FROM_ALL SYSTEM)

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

target_link_libraries(luakt pcre2-8-static zlibstatic)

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
