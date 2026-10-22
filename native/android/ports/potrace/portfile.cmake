vcpkg_download_distfile(ARCHIVE
    URLS "https://potrace.sourceforge.net/download/${VERSION}/potrace-${VERSION}.tar.gz"
    FILENAME "potrace-${VERSION}.tar.gz"
    SHA512 10d85ed3fada80951223c65e923b5e6ee3e76e071575971d5b09b996b477ec5ff2403e0337c44963c6b441cc3ba6c4f7009541124a25c16b7721fdebd1f774b9
)
vcpkg_extract_source_archive(SOURCE_PATH ARCHIVE "${ARCHIVE}")

# Upstream builds with autotools; libpotrace is four C files, so build only the
# library with a small CMake project (sources as in upstream src/Makefile.am).
file(COPY "${CMAKE_CURRENT_LIST_DIR}/CMakeLists.txt" DESTINATION "${SOURCE_PATH}")

vcpkg_cmake_configure(SOURCE_PATH "${SOURCE_PATH}" OPTIONS "-DPOTRACE_VERSION=${VERSION}")
vcpkg_cmake_install()

vcpkg_install_copyright(FILE_LIST "${SOURCE_PATH}/COPYING")
