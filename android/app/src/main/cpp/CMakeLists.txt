cmake_minimum_required(VERSION 3.10.2)

project("structura_mesher")

add_library(
        structura_mesher
        SHARED
        mesher.cpp)

find_library(
        log-lib
        log)

target_link_libraries(
        structura_mesher
        ${log-lib})
