# sherpa-onnx finds ONNX Runtime only through the environment, which Gradle cannot set for CMake.
cmake_minimum_required(VERSION 3.24)
project(parley-sherpa)
set(ENV{SHERPA_ONNXRUNTIME_INCLUDE_DIR} "${ORT_DIR}/headers")
set(ENV{SHERPA_ONNXRUNTIME_LIB_DIR} "${ORT_DIR}/jni/${ANDROID_ABI}")
add_subdirectory(source)
