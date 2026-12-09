cmake_minimum_required(VERSION 3.22.1)
project(nexa_llama LANGUAGES C CXX)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_CURL OFF CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL OFF CACHE BOOL "" FORCE)
include(FetchContent)
FetchContent_Declare(llama_cpp
  GIT_REPOSITORY https://github.com/ggml-org/llama.cpp.git
  GIT_TAG b5214
  GIT_SHALLOW TRUE
)
FetchContent_MakeAvailable(llama_cpp)
add_library(nexa-llama SHARED nexa_jni.cpp)
target_include_directories(nexa-llama PRIVATE ${llama_cpp_SOURCE_DIR}/include)
find_library(log-lib log)
target_link_libraries(nexa-llama PRIVATE llama ${log-lib} android)
