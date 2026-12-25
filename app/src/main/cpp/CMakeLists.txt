# Builds libdiscofivoice.so. LIBDAVE_DIR points at the cpp/ directory of
# https://github.com/discord/libdave. Dependencies come from vcpkg (see
# .github/workflows/build-apk.yml).
cmake_minimum_required(VERSION 3.20)
project(discofivoice CXX C)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

if(NOT LIBDAVE_DIR)
    message(FATAL_ERROR "Set -DLIBDAVE_DIR=/path/to/libdave/cpp")
endif()

set(BUILD_SHARED_LIBS OFF)
add_subdirectory(${LIBDAVE_DIR} libdave EXCLUDE_FROM_ALL)

find_package(OpenSSL REQUIRED)
find_package(Opus CONFIG REQUIRED)

add_library(discofivoice SHARED voice.cpp)
target_include_directories(discofivoice PRIVATE ${LIBDAVE_DIR}/includes)
target_compile_definitions(discofivoice PRIVATE DAVE_STATIC)
target_link_libraries(discofivoice PRIVATE libdave OpenSSL::Crypto Opus::opus)
if(ANDROID)
    target_link_libraries(discofivoice PRIVATE log)
endif()
# Only the JNI functions need to be visible
target_link_options(discofivoice PRIVATE -Wl,--exclude-libs,ALL)
