# SPDX-License-Identifier: GPL-3.0-or-later
# Defer until upstream has declared the CLI and core targets.
if(CMAKE_CURRENT_SOURCE_DIR STREQUAL CMAKE_SOURCE_DIR)
  set(DARKDROID_HOST_SOURCE_DIR "${CMAKE_CURRENT_LIST_DIR}")
  cmake_language(DEFER CALL include "${DARKDROID_HOST_SOURCE_DIR}/CMakeLists.txt")
endif()
