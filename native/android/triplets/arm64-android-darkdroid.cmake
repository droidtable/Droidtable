# SPDX-License-Identifier: GPL-3.0-or-later
# Darkdroid Android target: arm64-v8a, API 35, shared libraries.
# Third-party libraries are shared so that darktable's core and its ~95
# plugins use exactly one copy of each (notably one GLib/GObject type system).
set(VCPKG_TARGET_ARCHITECTURE arm64)
set(VCPKG_CRT_LINKAGE dynamic)
set(VCPKG_LIBRARY_LINKAGE dynamic)
set(VCPKG_CMAKE_SYSTEM_NAME Android)
set(VCPKG_CMAKE_SYSTEM_VERSION 35)
set(VCPKG_MAKE_BUILD_TRIPLET "--host=aarch64-linux-android")
set(VCPKG_CMAKE_CONFIGURE_OPTIONS -DANDROID_ABI=arm64-v8a -DANDROID_STL=c++_shared)
set(VCPKG_BUILD_TYPE release)
