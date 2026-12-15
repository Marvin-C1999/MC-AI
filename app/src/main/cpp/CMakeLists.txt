cmake_minimum_required(VERSION 3.22.1)
project(mcai_llama LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_C_STANDARD 11)
set(CMAKE_C_STANDARD_REQUIRED ON)

option(MCAI_ENABLE_I8MM "Enable ARMv8.6 i8mm instructions (Snapdragon 8 Gen 2+ / Dimensity 9200+)" OFF)
set(LLAMA_CPP_DIR "" CACHE PATH "Optional local path to pre-cloned llama.cpp repository")

# Disable host-native probing and unused targets for clean Android cross-compilation
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_CURL OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
set(GGML_RPC OFF CACHE BOOL "" FORCE)

if(LLAMA_CPP_DIR AND EXISTS "${LLAMA_CPP_DIR}/CMakeLists.txt")
    message(STATUS "MC AI: Using local llama.cpp at ${LLAMA_CPP_DIR}")
    add_subdirectory("${LLAMA_CPP_DIR}" "${CMAKE_BINARY_DIR}/llama_cpp_build" EXCLUDE_FROM_ALL)
else()
    include(FetchContent)
    message(STATUS "MC AI: Fetching ggml-org/llama.cpp via FetchContent")
    FetchContent_Declare(
        llama_cpp
        GIT_REPOSITORY https://github.com/ggml-org/llama.cpp.git
        GIT_TAG master
        GIT_SHALLOW TRUE
    )
    FetchContent_MakeAvailable(llama_cpp)
endif()

add_library(mcai_llama SHARED
    jni_bridge.cpp
)

target_link_libraries(mcai_llama
    PRIVATE
        llama
        android
        log
)

# Aggressive release optimizations for mobile arm64-v8a CPUs (NEON + dotprod + fp16)
if(CMAKE_ANDROID_ARCH_ABI STREQUAL "arm64-v8a")
    set(MCAI_MARCH "-march=armv8.2-a+fp16+dotprod")
    if(MCAI_ENABLE_I8MM)
        set(MCAI_MARCH "-march=armv8.6-a+fp16+dotprod+i8mm")
    endif()

    target_compile_options(mcai_llama PRIVATE
        $<$<CONFIG:Release>:-O3>
        $<$<CONFIG:Release>:-DNDEBUG>
        $<$<CONFIG:Release>:${MCAI_MARCH}>
        $<$<CONFIG:Release>:-funroll-loops>
        $<$<CONFIG:Release>:-ffunction-sections>
        $<$<CONFIG:Release>:-fdata-sections>
        -fvisibility=hidden
    )
elseif(CMAKE_ANDROID_ARCH_ABI STREQUAL "armeabi-v7a")
    target_compile_options(mcai_llama PRIVATE
        $<$<CONFIG:Release>:-O3>
        $<$<CONFIG:Release>:-DNDEBUG>
        -mfpu=neon
        -fvisibility=hidden
    )
else()
    target_compile_options(mcai_llama PRIVATE
        $<$<CONFIG:Release>:-O3>
        $<$<CONFIG:Release>:-DNDEBUG>
        -fvisibility=hidden
    )
endif()

# Dead-code stripping + Android 15 16KB ELF page-size alignment
target_link_options(mcai_llama PRIVATE
    $<$<CONFIG:Release>:-Wl,--gc-sections>
    -Wl,-z,max-page-size=16384
)
