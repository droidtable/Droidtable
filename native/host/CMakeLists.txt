# SPDX-License-Identifier: GPL-3.0-or-later
if(NOT TARGET darktable-cli OR NOT TARGET lib_darktable)
  message(FATAL_ERROR "Configure through the pinned darktable project with InjectHost.cmake")
endif()

find_package(ZLIB REQUIRED)
find_package(PkgConfig REQUIRED)
pkg_check_modules(JSON_GLIB REQUIRED IMPORTED_TARGET json-glib-1.0)
pkg_check_modules(LENSFUN REQUIRED IMPORTED_TARGET lensfun)
# dd_host_embedded_preview's orientation lookup (droidtable_preview.cc); darktable links exiv2 itself
pkg_check_modules(EXIV2 REQUIRED IMPORTED_TARGET exiv2)
add_library(droidtable_host SHARED "${CMAKE_CURRENT_LIST_DIR}/droidtable_host.c"
                                "${CMAKE_CURRENT_LIST_DIR}/droidtable_lens_db.cc"
                                "${CMAKE_CURRENT_LIST_DIR}/droidtable_preview.cc"
                                "${CMAKE_CURRENT_LIST_DIR}/xmp_semantics.c")
foreach(property INCLUDE_DIRECTORIES COMPILE_DEFINITIONS COMPILE_OPTIONS)
  get_target_property(value darktable-cli ${property})
  if(value)
    set_property(TARGET droidtable_host PROPERTY ${property} "${value}")
  endif()
  # add_definitions() in src/ (e.g. DARKTABLE_ENGINE_ONLY) is directory-scoped
  get_directory_property(value DIRECTORY "${CMAKE_SOURCE_DIR}/src" ${property})
  if(value AND NOT property STREQUAL "INCLUDE_DIRECTORIES")
    set_property(TARGET droidtable_host APPEND PROPERTY ${property} "${value}")
  endif()
endforeach()
target_compile_definitions(droidtable_host PRIVATE DROIDTABLE_HOST_BUILD)
target_include_directories(droidtable_host PUBLIC "${CMAKE_CURRENT_LIST_DIR}")
target_link_libraries(droidtable_host PRIVATE lib_darktable whereami ZLIB::ZLIB PkgConfig::LENSFUN PkgConfig::EXIV2)
set_target_properties(droidtable_host PROPERTIES
  C_STANDARD 11
  RUNTIME_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}/droidtable-host"
  LIBRARY_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}/droidtable-host")

add_executable(droidtable_host_smoke "${CMAKE_CURRENT_LIST_DIR}/host_smoke.c")
target_link_libraries(droidtable_host_smoke PRIVATE droidtable_host)
add_executable(droidtable_host_default_probe "${CMAKE_CURRENT_LIST_DIR}/host_default_probe.c")
target_link_libraries(droidtable_host_default_probe PRIVATE droidtable_host)
add_executable(droidtable_host_export_probe "${CMAKE_CURRENT_LIST_DIR}/host_export_probe.c")
target_link_libraries(droidtable_host_export_probe PRIVATE droidtable_host)
add_executable(droidtable_host_preview_probe "${CMAKE_CURRENT_LIST_DIR}/host_preview_probe.c")
target_link_libraries(droidtable_host_preview_probe PRIVATE droidtable_host)
add_executable(droidtable_xmp_test "${CMAKE_CURRENT_LIST_DIR}/xmp_semantics_test.c"
                                 "${CMAKE_CURRENT_LIST_DIR}/xmp_semantics.c")
get_target_property(host_includes droidtable_host INCLUDE_DIRECTORIES)
target_include_directories(droidtable_xmp_test PRIVATE ${host_includes})
target_link_libraries(droidtable_xmp_test PRIVATE lib_darktable ZLIB::ZLIB)
set_target_properties(droidtable_xmp_test PROPERTIES
  C_STANDARD 11 RUNTIME_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}/droidtable-host")
add_executable(droidtable_host_worker "${CMAKE_CURRENT_LIST_DIR}/host_worker.c")
target_link_libraries(droidtable_host_worker PRIVATE droidtable_host PkgConfig::JSON_GLIB)
if(WIN32)
  target_link_options(droidtable_host_smoke PRIVATE -municode)
  target_link_options(droidtable_host_worker PRIVATE -municode)
  target_link_options(droidtable_host_default_probe PRIVATE -municode)
  target_link_options(droidtable_host_export_probe PRIVATE -municode)
  target_link_options(droidtable_host_preview_probe PRIVATE -municode)
endif()
set_target_properties(droidtable_host_smoke droidtable_host_worker droidtable_host_default_probe droidtable_host_export_probe droidtable_host_preview_probe PROPERTIES
  C_STANDARD 11 RUNTIME_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}/droidtable-host")

if(ANDROID)
  # JNI boundary for the :engine process; knows only the C ABI, not darktable.
  add_library(droidtable_jni SHARED "${CMAKE_CURRENT_LIST_DIR}/droidtable_jni.c")
  target_include_directories(droidtable_jni PRIVATE "${CMAKE_CURRENT_LIST_DIR}")
  target_link_libraries(droidtable_jni PRIVATE droidtable_host log)
  set_target_properties(droidtable_jni PROPERTIES
    C_STANDARD 11 LIBRARY_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}/droidtable-host")
endif()

# Keep the historical local checkout path out of __FILE__ strings: while a session
# holds the clone open it can still sit at .../darkdroid/Darkdroid.
foreach(_t droidtable_host droidtable_host_smoke droidtable_host_default_probe droidtable_host_export_probe droidtable_host_preview_probe droidtable_xmp_test droidtable_host_worker droidtable_jni)
  if(TARGET ${_t})
    target_compile_options(${_t} PRIVATE
      "-ffile-prefix-map=D:/privat/Programming/darkdroid/Darkdroid=D:/privat/Programming/droidtable/Droidtable"
      "-ffile-prefix-map=/d/privat/Programming/darkdroid/Darkdroid=/d/privat/Programming/droidtable/Droidtable")
  endif()
endforeach()
