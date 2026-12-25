cmake_minimum_required(VERSION 3.22)
project(needledrop_core CXX C)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

option(ND_BUILD_TESTS "Build core unit tests" ON)
option(ND_SANITIZE "Build with address/undefined sanitizers" OFF)

include(FetchContent)

# Vendored third-party C code (see third_party/README.md); warnings not enforced.
add_library(nd_third_party STATIC
  ${CMAKE_CURRENT_SOURCE_DIR}/third_party/impl.c
  ${CMAKE_CURRENT_SOURCE_DIR}/third_party/ebur128/ebur128.c
  ${CMAKE_CURRENT_SOURCE_DIR}/third_party/ebur128/ebur128/once.pthread.c
  ${CMAKE_CURRENT_SOURCE_DIR}/third_party/speexdsp/resample.c)
target_include_directories(nd_third_party
  PUBLIC ${CMAKE_CURRENT_SOURCE_DIR}/third_party/ebur128
         ${CMAKE_CURRENT_SOURCE_DIR}/third_party/speexdsp/include
         ${CMAKE_CURRENT_SOURCE_DIR}/third_party/speexdsp/include/speex
  PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/third_party/ebur128/queue)
target_compile_definitions(nd_third_party
  PUBLIC OUTSIDE_SPEEX RANDOM_PREFIX=nd_speex FLOATING_POINT EXPORT=)
# qm-dsp (beat tracking, key, chroma) — C++, vendored subset
file(GLOB_RECURSE ND_QM_SOURCES CONFIGURE_DEPENDS ${CMAKE_CURRENT_SOURCE_DIR}/third_party/qm-dsp/*.cpp)
target_sources(nd_third_party PRIVATE ${ND_QM_SOURCES}
  ${CMAKE_CURRENT_SOURCE_DIR}/third_party/qm-dsp/ext/kissfft/kiss_fft.c
  ${CMAKE_CURRENT_SOURCE_DIR}/third_party/qm-dsp/ext/kissfft/kiss_fftr.c)
target_include_directories(nd_third_party
  PUBLIC ${CMAKE_CURRENT_SOURCE_DIR}/third_party/qm-dsp
  PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/third_party/qm-dsp/ext/kissfft)
target_compile_definitions(nd_third_party PRIVATE kiss_fft_scalar=double)
# Apple ALAC decoder (Apache-2.0); the encoder is only built into the tests
set(ND_ALAC ${CMAKE_CURRENT_SOURCE_DIR}/third_party/alac)
target_sources(nd_third_party PRIVATE ${ND_ALAC}/ALACDecoder.cpp ${ND_ALAC}/ALACBitUtilities.c ${ND_ALAC}/ag_dec.c
  ${ND_ALAC}/dp_dec.c ${ND_ALAC}/matrix_dec.c ${ND_ALAC}/EndianPortable.c)
target_include_directories(nd_third_party SYSTEM PUBLIC ${ND_ALAC})
# Rubber Band (key-locked time-stretch), single-file build
target_sources(nd_third_party PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/third_party/rubberband/single/RubberBandSingle.cpp)
target_include_directories(nd_third_party PUBLIC ${CMAKE_CURRENT_SOURCE_DIR}/third_party/rubberband)
target_compile_options(nd_third_party PRIVATE -w)
target_link_libraries(nd_third_party PUBLIC m)

file(GLOB ND_CORE_SOURCES CONFIGURE_DEPENDS ${CMAKE_CURRENT_SOURCE_DIR}/src/*.cpp)
add_library(nd_core STATIC ${ND_CORE_SOURCES})
target_include_directories(nd_core PUBLIC ${CMAKE_CURRENT_SOURCE_DIR}/include
                                   PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/src)
target_compile_options(nd_core PRIVATE -Wall -Wextra -Werror)
target_link_libraries(nd_core PUBLIC nd_third_party)

if(ND_SANITIZE)
  add_compile_options(-fsanitize=address,undefined -fno-omit-frame-pointer)
  add_link_options(-fsanitize=address,undefined)
  target_compile_options(nd_third_party PRIVATE -fsanitize=address,undefined -fno-omit-frame-pointer)
  target_compile_options(nd_core PRIVATE -fsanitize=address,undefined -fno-omit-frame-pointer)
  target_link_options(nd_core PUBLIC -fsanitize=address,undefined)
endif()

if(ND_BUILD_TESTS)
  FetchContent_Declare(googletest
    GIT_REPOSITORY https://github.com/google/googletest.git
    GIT_TAG v1.17.0
    GIT_SHALLOW TRUE)
  set(INSTALL_GTEST OFF CACHE BOOL "" FORCE)
  FetchContent_MakeAvailable(googletest)
  enable_testing()
  file(GLOB ND_TEST_SOURCES CONFIGURE_DEPENDS ${CMAKE_CURRENT_SOURCE_DIR}/tests/*.cpp)
  add_executable(nd_core_tests ${ND_TEST_SOURCES})
  target_include_directories(nd_core_tests PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/src)  # white-box tests of Voice
  target_include_directories(nd_core_tests PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/tests ${CMAKE_CURRENT_SOURCE_DIR}/src)
  target_link_libraries(nd_core_tests PRIVATE nd_core GTest::gtest_main)
  set(ND_ALAC_ENC ${ND_ALAC}/ALACEncoder.cpp ${ND_ALAC}/ag_enc.c ${ND_ALAC}/dp_enc.c ${ND_ALAC}/matrix_enc.c)
  target_sources(nd_core_tests PRIVATE ${ND_ALAC_ENC})
  set_source_files_properties(${ND_ALAC_ENC} PROPERTIES COMPILE_OPTIONS -w)
  target_compile_definitions(nd_core_tests PRIVATE ND_FIXTURES_DIR="${CMAKE_CURRENT_SOURCE_DIR}/tests/fixtures")
  if(NOT ND_SANITIZE AND CMAKE_SYSTEM_NAME STREQUAL "Linux")
    # realtime_alloc_test counts the audio path's heap allocations through the linker's malloc wrapping
    target_compile_definitions(nd_core_tests PRIVATE ND_ALLOC_COUNTING=1)
    target_link_options(nd_core_tests PRIVATE -Wl,--wrap=malloc -Wl,--wrap=posix_memalign)
  endif()
  include(GoogleTest)
  gtest_discover_tests(nd_core_tests DISCOVERY_TIMEOUT 60)
endif()
