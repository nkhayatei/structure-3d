cmake_minimum_required(VERSION 3.10.2)

project("structura_mesher")

set(CMAKE_CXX_STANDARD 17)
find_package(OpenCV REQUIRED CONFIG)

add_library(
        structura_mesher
        SHARED
        mesher.cpp
        surface_mesher.cpp
        cap_markers.cpp
        photo_reconstruction.cpp)

get_filename_component(STRUCTURA_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../../../../.." ABSOLUTE)
set(OPENMVS_INPUT_HEADERS "${STRUCTURA_ROOT}/build/openmvs-deps/src/openmvs/libs")
if(EXISTS "${OPENMVS_INPUT_HEADERS}/MVS/Interface.h")
    target_include_directories(structura_mesher PRIVATE "${OPENMVS_INPUT_HEADERS}")
    target_compile_definitions(structura_mesher PRIVATE STRUCTURA_OPENMVS_INPUT)
endif()

# Flutter profile builds configure CMake as Debug. The pixel/SGM loops still
# need optimisation to finish in reasonable time on a phone.
target_compile_options(structura_mesher PRIVATE -O3)

find_library(
        log-lib
        log)

target_link_libraries(
        structura_mesher
        OpenCV::opencv_java4
        ${log-lib})

option(STRUCTURA_GEOMETRY_TESTS "Include synthetic on-device geometry tests" OFF)
if(STRUCTURA_GEOMETRY_TESTS)
    add_library(structura_geometry_test SHARED native_geometry_test.cpp mesher.cpp surface_mesher.cpp cap_markers.cpp)
    target_compile_definitions(structura_geometry_test PRIVATE STRUCTURA_MESHER_TEST)
    target_compile_options(structura_geometry_test PRIVATE -O3 -UNDEBUG)
    target_link_libraries(structura_geometry_test OpenCV::opencv_java4 ${log-lib})
endif()
