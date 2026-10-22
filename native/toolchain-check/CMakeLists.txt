# SPDX-License-Identifier: GPL-3.0-or-later
# Android NDK toolchain gate: a C++ shared library using libc++, exceptions,
# threads and OpenMP, plus a test executable that runs it on the device.
cmake_minimum_required(VERSION 3.22)
project(darkdroid_toolchain_check LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
find_package(OpenMP REQUIRED)

add_library(darkdroid_check SHARED check.cpp)
# Link the NDK's shared libomp: darktable's core and ~95 plugins all use OpenMP,
# so the app must ship exactly one OpenMP runtime rather than one per library.
target_link_libraries(darkdroid_check PRIVATE OpenMP::OpenMP_CXX)

add_executable(darkdroid_check_run main.cpp)
target_link_libraries(darkdroid_check_run PRIVATE darkdroid_check)
