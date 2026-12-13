cmake_minimum_required(VERSION 3.18)
project(scodepotty C)

add_library(scodepotty SHARED pty.c)

find_library(log-lib log)
target_link_libraries(scodepotty ${log-lib})
