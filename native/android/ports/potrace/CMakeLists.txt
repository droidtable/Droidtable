cmake_minimum_required(VERSION 3.16)
project(potrace C)

add_library(potrace src/curve.c src/trace.c src/decompose.c src/potracelib.c)
target_compile_definitions(potrace PRIVATE "VERSION=\"${POTRACE_VERSION}\"")
target_include_directories(potrace PUBLIC $<BUILD_INTERFACE:${CMAKE_CURRENT_SOURCE_DIR}/src> $<INSTALL_INTERFACE:include>)
find_library(MATH_LIBRARY m)
if(MATH_LIBRARY)
  target_link_libraries(potrace PRIVATE ${MATH_LIBRARY})
endif()

install(TARGETS potrace RUNTIME DESTINATION bin LIBRARY DESTINATION lib ARCHIVE DESTINATION lib)
install(FILES src/potracelib.h DESTINATION include)
