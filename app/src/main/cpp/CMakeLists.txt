cmake_minimum_required(VERSION 3.22.1)
project(llama_jni)

set(LLAMA_SRC_DIR "" CACHE PATH "llama.cpp source tree built for Snapdragon Hexagon")
set(LLAMA_INSTALL_DIR "" CACHE PATH "cmake --install prefix that contains lib/ and include/")

add_library(llama_jni SHARED llama_jni.cpp)

target_compile_features(llama_jni PRIVATE cxx_std_17)

find_library(LOG_LIB log)

if(LLAMA_INSTALL_DIR)
    target_include_directories(llama_jni PRIVATE
        "${LLAMA_INSTALL_DIR}/include"
        "${LLAMA_SRC_DIR}/ggml/include"
        "${LLAMA_SRC_DIR}/include"
    )
    target_link_directories(llama_jni PRIVATE "${LLAMA_INSTALL_DIR}/lib")
    target_link_libraries(llama_jni PRIVATE llama ggml ggml-base ggml-cpu ggml-hexagon ${LOG_LIB})
    target_compile_definitions(llama_jni PRIVATE LLAMA_JNI_HEXAGON=1)
else()
    message(FATAL_ERROR
        "Set -DLLAMA_INSTALL_DIR to the Snapdragon llama.cpp install prefix. "
        "Run scripts/build_hexagon_android.ps1 on a machine with Docker.")
endif()
