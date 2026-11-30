# OpenGL ES 3 bridge for OpenBF2's native Direct3D 9 device (Android port, docs/gles-backend.md).
# Added by the engine's CMakeLists.txt when BF2_LINUX_GLES=ON (patches/0001-gles-native-device.patch).
set(BF2_GFX "${CMAKE_SOURCE_DIR}/Code/BF2/Platform/Gfx")
add_library(bf2_gles_device STATIC
    "${BF2_GFX}/Metal/Device.cpp"
    "${BF2_GFX}/Metal/FFVertex.cpp"
    GlesBridge.cpp)
target_include_directories(bf2_gles_device PRIVATE
    "${BF2_GFX}/Metal" "${BF2_GFX}/MacInclude" "${BF2_GFX}/Include" "${CMAKE_CURRENT_SOURCE_DIR}")
target_compile_features(bf2_gles_device PRIVATE cxx_std_17)
target_compile_definitions(bf2_gles_device PRIVATE DEDICATED=0 BF2_IMAGE_RENDDX9=1 BF2_FX_NATIVE=1)
target_compile_options(bf2_gles_device PRIVATE
    "SHELL:-include ${CMAKE_SOURCE_DIR}/Code/BF2/Core/BuildConfig.h" -Wall -Wextra -Wno-unused-parameter)
# OpenGL ES 3: libGLESv3 on Android, libGLESv2 (Mesa / the GPU driver) on Linux.
if(ANDROID)
    set(BF2_GLES_LIBRARY GLESv3)
else()
    find_library(BF2_GLES_LIBRARY NAMES GLESv2 REQUIRED)
endif()
target_link_libraries(bf2_gles_device PUBLIC SDL3::SDL3 bf2_dxvk_effect ${BF2_GLES_LIBRARY})
