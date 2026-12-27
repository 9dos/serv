cmake_minimum_required(VERSION 3.16)
project(web_rat_agent LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

add_executable(agent WIN32 main.cpp)
target_compile_definitions(agent PRIVATE UNICODE _UNICODE WIN32_LEAN_AND_MEAN NOMINMAX)
target_link_libraries(agent PRIVATE winhttp ws2_32 shell32 user32 advapi32)

if(MSVC)
    target_compile_options(agent PRIVATE /W4 /permissive-)
else()
    target_compile_options(agent PRIVATE -Wall -Wextra -Wpedantic)
endif()
