cmake_minimum_required(VERSION 3.22.1)
project(tinyterra LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

add_library(tinyterra SHARED native-lib.cpp engine.cpp)
target_compile_options(tinyterra PRIVATE -O3 -ffast-math -fno-finite-math-only -Wall)
target_link_libraries(tinyterra aaudio log)
