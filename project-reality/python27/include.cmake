# The headers of Python 2.7 for the library and the engine alike: what differs on arm64 Android comes before the
# x86-64 Linux configure output, which it #include_next's.
set(PY27_SRC "${CMAKE_CURRENT_LIST_DIR}/../../deps/python27/Python-2.7.18")
set(BF2_PYTHON_INCLUDE_DIRS "${CMAKE_CURRENT_LIST_DIR}" "${PY27_SRC}/Include")
if(ANDROID)
    list(INSERT BF2_PYTHON_INCLUDE_DIRS 0 "${CMAKE_CURRENT_LIST_DIR}/android")
endif()
