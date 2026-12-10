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

  # Populated from the pinned LGPL Winlator-App source by the vendor script.
  set(NEX_XSERVER_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/android/winlator")
  set(NEX_GLADIO_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/android/gladiorenderer")
  set(NEX_VORTEK_INCLUDE_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/android/vortekrenderer/include")
  if(NOT EXISTS "${NEX_XSERVER_ROOT}/src/xconnector_epoll.c")
    message(FATAL_ERROR "X Server sources missing. Run tools/vendor_winlator_xserver.py.")
  endif()
  if(NOT EXISTS "${NEX_GLADIO_ROOT}/src/main.c" OR
     NOT EXISTS "${NEX_VORTEK_INCLUDE_ROOT}/vortek.h")
    message(FATAL_ERROR "GLX GLadio renderer sources missing. Run tools/vendor_winlator_xserver.py.")
  endif()
  add_library(nex_xserver SHARED
    ${NEX_XSERVER_ROOT}/src/drawable.c
    ${NEX_XSERVER_ROOT}/src/gpu_image.c
    ${NEX_XSERVER_ROOT}/src/gpu_helper.c
    ${NEX_XSERVER_ROOT}/src/sysvshared_memory.c
    ${NEX_XSERVER_ROOT}/src/xconnector_epoll.c
    ${NEX_XSERVER_ROOT}/src/xinput_stream.c
    ${NEX_XSERVER_ROOT}/src/xoutput_stream.c
    ${NEX_XSERVER_ROOT}/src/arrays.c
    ${NEX_XSERVER_ROOT}/src/ring_buffer.c
    ${NEX_XSERVER_ROOT}/src/wine_registry_editor.c
    # GLadio GLES renderer supplies the JNI implementation used by GLXExtension.
    # Build it into the same shared object as the X server to avoid a second
    # library load and to share the X server's EGL/native helpers.
    ${NEX_GLADIO_ROOT}/src/main.c
    ${NEX_GLADIO_ROOT}/src/gl_context.c
    ${NEX_GLADIO_ROOT}/src/gl_renderer.c
    ${NEX_GLADIO_ROOT}/src/request_handler.c
    ${NEX_GLADIO_ROOT}/src/shader_material.c
    ${NEX_GLADIO_ROOT}/src/shader_converter.c
    ${NEX_GLADIO_ROOT}/src/gl_formats.c
    ${NEX_GLADIO_ROOT}/src/gl_texture.c
    ${NEX_GLADIO_ROOT}/src/attrib_stack.c
    ${NEX_GLADIO_ROOT}/src/gl_query.c
    ${NEX_GLADIO_ROOT}/src/compressed_texture.c
    ${NEX_GLADIO_ROOT}/src/arb_program.c
    ${NEX_GLADIO_ROOT}/src/gl_buffer.c
    ${NEX_GLADIO_ROOT}/src/gl_vao.c
    ${NEX_GLADIO_ROOT}/src/gl_framebuffer.c
  )
  target_include_directories(nex_xserver PRIVATE
    "${NEX_XSERVER_ROOT}/include"
    "${NEX_GLADIO_ROOT}/include"
    "${NEX_VORTEK_INCLUDE_ROOT}"
  )
  target_compile_options(nex_xserver PRIVATE -O2 -Wno-unused-function -Wimplicit-function-declaration)
  target_compile_definitions(nex_xserver PRIVATE _POSIX_C_SOURCE=200809L)
  find_library(NEX_LOG_LIBRARY log REQUIRED)
  find_library(NEX_ANDROID_LIBRARY android REQUIRED)
  find_library(NEX_JNIGRAPHICS_LIBRARY jnigraphics REQUIRED)
  find_library(NEX_EGL_LIBRARY EGL REQUIRED)
  find_library(NEX_GLES2_LIBRARY GLESv2 REQUIRED)
  find_library(NEX_GLES3_LIBRARY GLESv3 REQUIRED)
  target_link_libraries(nex_xserver PRIVATE
    ${NEX_LOG_LIBRARY} ${NEX_ANDROID_LIBRARY} ${NEX_JNIGRAPHICS_LIBRARY}
    ${NEX_EGL_LIBRARY} ${NEX_GLES2_LIBRARY} ${NEX_GLES3_LIBRARY}
  )
  set_target_properties(nex_xserver PROPERTIES OUTPUT_NAME "nex_xserver")
else()
  target_compile_definitions(nex_core PUBLIC NEX_PLATFORM_HOST=1)
endif()

if(NEX_BUILD_TESTS AND NOT ANDROID)
  enable_testing()
  add_executable(nex_core_tests tests/core_tests.cpp)
  target_link_libraries(nex_core_tests PRIVATE NEX::Core)
  add_test(NAME nex_core_tests COMMAND nex_core_tests)
endif()
