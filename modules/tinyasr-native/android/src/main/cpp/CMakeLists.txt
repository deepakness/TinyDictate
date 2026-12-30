cmake_minimum_required(VERSION 3.22.1)
project(tinyasr_jni C)

set(TINYASR_LIB "${CMAKE_CURRENT_SOURCE_DIR}/prebuilt/${ANDROID_ABI}/libtinyasr.a")
if(NOT EXISTS "${TINYASR_LIB}")
  message(FATAL_ERROR "Prebuilt TinyASR static library not found for ABI ${ANDROID_ABI} at ${TINYASR_LIB}. Run scripts/build-tinyasr-android.sh first.")
endif()

add_library(tinyasr_static STATIC IMPORTED)
set_target_properties(tinyasr_static PROPERTIES IMPORTED_LOCATION "${TINYASR_LIB}")

add_library(tinyasr_jni SHARED tinyasr_jni.c)

target_include_directories(tinyasr_jni PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}/include")

find_library(log-lib log)

target_link_libraries(
  tinyasr_jni
  tinyasr_static
  ${log-lib}
  m
  dl
)

# Align 16 KB page sizes for Android 15+ compliance
target_link_options(tinyasr_jni PRIVATE "-Wl,-z,max-page-size=16384")
