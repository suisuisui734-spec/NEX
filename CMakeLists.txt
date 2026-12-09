cmake_minimum_required(VERSION 3.22)
project(NEX VERSION 0.10.0 LANGUAGES C CXX)

option(NEX_BUILD_TESTS "Build NEX native unit tests" ON)

add_library(nex_core STATIC
  src/core/runtime.cpp
  src/core/config.cpp
  src/core/c_api.cpp
  src/graphics/vulkan_probe.cpp
  src/execution/box64_adapter.cpp
  src/execution/compatibility_adapter.cpp
  src/execution/proot_adapter.cpp
)
add_library(NEX::Core ALIAS nex_core)

target_include_directories(nex_core PUBLIC ${CMAKE_CURRENT_SOURCE_DIR}/include)
target_compile_features(nex_core PUBLIC cxx_std_20)
set_target_properties(nex_core PROPERTIES
  CXX_EXTENSIONS OFF
  POSITION_INDEPENDENT_CODE ON
)

if(MSVC)
  target_compile_options(nex_core PRIVATE /W4 /permissive-)
else()
  target_compile_options(nex_core PRIVATE -Wall -Wextra -Wpedantic -Wconversion)
endif()

if(ANDROID)
  target_compile_definitions(nex_core PUBLIC NEX_PLATFORM_ANDROID=1)
  find_library(NEX_VULKAN_LIBRARY vulkan REQUIRED)
  target_link_libraries(nex_core PUBLIC ${NEX_VULKAN_LIBRARY})

  add_library(nex_android SHARED android/jni/nex_jni.cpp)
  target_include_directories(nex_android PRIVATE
    ${CMAKE_CURRENT_SOURCE_DIR}/include
  )
  target_compile_features(nex_android PRIVATE cxx_std_20)
  target_link_libraries(nex_android PRIVATE NEX::Core)
  set_target_properties(nex_android PROPERTIES
    CXX_EXTENSIONS OFF
    OUTPUT_NAME "nex_android"
  )
else()
  target_compile_definitions(nex_core PUBLIC NEX_PLATFORM_HOST=1)
endif()

if(NEX_BUILD_TESTS AND NOT ANDROID)
  enable_testing()
  add_executable(nex_core_tests tests/core_tests.cpp)
  target_link_libraries(nex_core_tests PRIVATE NEX::Core)
  add_test(NAME nex_core_tests COMMAND nex_core_tests)
endif()
