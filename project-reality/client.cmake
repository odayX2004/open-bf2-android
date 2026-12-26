# Included by the engine's CMakeLists.txt after the bf2_client target exists (BF2_PROJECT_REALITY_DIR).
# modules/<name>.py become string literals in ProjectRealityModules.inc; game_<name>.py stands in for game.<name>.
set(pr_inc "${CMAKE_BINARY_DIR}/project-reality/ProjectRealityModules.inc")
file(GLOB pr_modules CONFIGURE_DEPENDS "${BF2_PROJECT_REALITY_DIR}/modules/*.py")
# The mod's own socket.py wants a changed _socket (acceptEx); Python's file goes ahead of it.
list(APPEND pr_modules "${BF2_PROJECT_REALITY_DIR}/../deps/python27/Python-2.7.18/Lib/socket.py")
add_custom_command(OUTPUT "${pr_inc}"
    COMMAND "${Python3_EXECUTABLE}" "${BF2_PROJECT_REALITY_DIR}/embed.py" "${pr_inc}" ${pr_modules}
    DEPENDS ${pr_modules} "${BF2_PROJECT_REALITY_DIR}/embed.py" VERBATIM)
target_sources(bf2_client PRIVATE "${BF2_PROJECT_REALITY_DIR}/ProjectReality.cpp" "${pr_inc}")
target_include_directories(bf2_client PRIVATE "${CMAKE_SOURCE_DIR}/Code/BF2" "${CMAKE_BINARY_DIR}/project-reality")
if(ANDROID)
    # beside the normal client in the APK (tools/build_apk.sh)
    set_target_properties(bf2_client PROPERTIES OUTPUT_NAME bf2_client_pr)
endif()
