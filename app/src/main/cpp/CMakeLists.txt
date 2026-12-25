cmake_minimum_required(VERSION 3.22)
project(needledrop_native CXX C)

set(ND_BUILD_TESTS OFF CACHE BOOL "" FORCE)
add_subdirectory(${CMAKE_CURRENT_SOURCE_DIR}/../../../../core ${CMAKE_BINARY_DIR}/nd_core)

include(FetchContent)
FetchContent_Declare(oboe
  GIT_REPOSITORY https://github.com/google/oboe.git
  GIT_TAG 1.11.2
  GIT_SHALLOW TRUE)
FetchContent_MakeAvailable(oboe)

add_library(needledrop SHARED jni_bridge.cpp media_decoder.cpp oboe_output.cpp)
target_compile_options(needledrop PRIVATE -Wall -Wextra -Werror)
target_link_libraries(needledrop PRIVATE nd_core oboe log android mediandk)
