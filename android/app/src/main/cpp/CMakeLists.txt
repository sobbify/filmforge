cmake_minimum_required(VERSION 3.22.1)
project(filmforge CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

add_library(filmforge SHARED engine.cpp adjust.cpp jni.cpp video.cpp)
target_compile_options(filmforge PRIVATE -O3)
target_link_libraries(filmforge jnigraphics log)
# 16 KB page devices.
target_link_options(filmforge PRIVATE -Wl,-z,max-page-size=16384)
