# SPDX-License-Identifier: GPL-3.0-or-later
if(NOT TARGET darktable-cli OR NOT TARGET lib_darktable)
  message(FATAL_ERROR "Configure through the pinned darktable project with InjectHost.cmake")
endif()

find_package(ZLIB REQUIRED)
find_package(PkgConfig REQUIRED)
pkg_check_modules(JSON_GLIB REQUIRED IMPORTED_TARGET json-glib-1.0)
pkg_check_modules(LENSFUN REQUIRED IMPORTED_TARGET lensfun)
add_library(darkdroid_host SHARED "${CMAKE_CURRENT_LIST_DIR}/darkdroid_host.c"
                                "${CMAKE_CURRENT_LIST_DIR}/darkdroid_lens_db.cc"
                                "${CMAKE_CURRENT_LIST_DIR}/xmp_semantics.c")
foreach(property INCLUDE_DIRECTORIES COMPILE_DEFINITIONS COMPILE_OPTIONS)
  get_target_property(value darktable-cli ${property})
  if(value)
    set_property(TARGET darkdroid_host PROPERTY ${property} "${value}")
  endif()
  # add_definitions() in src/ (e.g. DARKTABLE_ENGINE_ONLY) is directory-scoped
  get_directory_property(value DIRECTORY "${CMAKE_SOURCE_DIR}/src" ${property})
  if(value AND NOT property STREQUAL "INCLUDE_DIRECTORIES")
    set_property(TARGET darkdroid_host APPEND PROPERTY ${property} "${value}")
  endif()
endforeach()
target_compile_definitions(darkdroid_host PRIVATE DARKDROID_HOST_BUILD)
target_include_directories(darkdroid_host PUBLIC "${CMAKE_CURRENT_LIST_DIR}")
target_link_libraries(darkdroid_host PRIVATE lib_darktable whereami ZLIB::ZLIB PkgConfig::LENSFUN)
set_target_properties(darkdroid_host PROPERTIES
  C_STANDARD 11
  RUNTIME_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}/darkdroid-host"
  LIBRARY_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}/darkdroid-host")

add_executable(darkdroid_host_smoke "${CMAKE_CURRENT_LIST_DIR}/host_smoke.c")
target_link_libraries(darkdroid_host_smoke PRIVATE darkdroid_host)
add_executable(darkdroid_host_default_probe "${CMAKE_CURRENT_LIST_DIR}/host_default_probe.c")
target_link_libraries(darkdroid_host_default_probe PRIVATE darkdroid_host)
add_executable(darkdroid_host_export_probe "${CMAKE_CURRENT_LIST_DIR}/host_export_probe.c")
target_link_libraries(darkdroid_host_export_probe PRIVATE darkdroid_host)
add_executable(darkdroid_xmp_test "${CMAKE_CURRENT_LIST_DIR}/xmp_semantics_test.c"
                                 "${CMAKE_CURRENT_LIST_DIR}/xmp_semantics.c")
get_target_property(host_includes darkdroid_host INCLUDE_DIRECTORIES)
target_include_directories(darkdroid_xmp_test PRIVATE ${host_includes})
target_link_libraries(darkdroid_xmp_test PRIVATE lib_darktable ZLIB::ZLIB)
set_target_properties(darkdroid_xmp_test PROPERTIES
  C_STANDARD 11 RUNTIME_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}/darkdroid-host")
add_executable(darkdroid_host_worker "${CMAKE_CURRENT_LIST_DIR}/host_worker.c")
target_link_libraries(darkdroid_host_worker PRIVATE darkdroid_host PkgConfig::JSON_GLIB)
if(WIN32)
  target_link_options(darkdroid_host_smoke PRIVATE -municode)
  target_link_options(darkdroid_host_worker PRIVATE -municode)
  target_link_options(darkdroid_host_default_probe PRIVATE -municode)
  target_link_options(darkdroid_host_export_probe PRIVATE -municode)
endif()
set_target_properties(darkdroid_host_smoke darkdroid_host_worker darkdroid_host_default_probe darkdroid_host_export_probe PROPERTIES
  C_STANDARD 11 RUNTIME_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}/darkdroid-host")

if(ANDROID)
  # JNI boundary for the :engine process; knows only the C ABI, not darktable.
  add_library(darkdroid_jni SHARED "${CMAKE_CURRENT_LIST_DIR}/darkdroid_jni.c")
  target_include_directories(darkdroid_jni PRIVATE "${CMAKE_CURRENT_LIST_DIR}")
  target_link_libraries(darkdroid_jni PRIVATE darkdroid_host log)
  set_target_properties(darkdroid_jni PROPERTIES
    C_STANDARD 11 LIBRARY_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}/darkdroid-host")
endif()
