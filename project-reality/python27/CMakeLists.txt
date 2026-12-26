# CPython 2.7.18 as libdice_py27.so, for the Project Reality build of the client (BF2_PYTHON27_DIR; see
# docs/project-reality.md). Project Reality's game scripts are compiled for Python 2.7, the game's own Python
# is 2.3. The target keeps the name dice_py, so the client links it in place of
# External/python-embedded/linux. The sources are python.org's tarball, unpacked by tools/fetch_deps.sh.
cmake_minimum_required(VERSION 3.21)
set(PY27_SRC "${CMAKE_CURRENT_SOURCE_DIR}/../../deps/python27/Python-2.7.18" CACHE PATH "CPython 2.7.18 sources")
if(NOT EXISTS "${PY27_SRC}/Include/Python.h")
    message(FATAL_ERROR "CPython 2.7.18 is missing in ${PY27_SRC}: run tools/fetch_deps.sh")
endif()
set(PY27_ZLIB "${BF2_EXTERNAL_ROOT}/zlib-1.2.3")

set(sources "")
foreach(unit IN ITEMS
        Modules/getpath Modules/main Modules/gcmodule Modules/getbuildinfo
        Parser/acceler Parser/grammar1 Parser/listnode Parser/node Parser/parser Parser/parsetok Parser/bitset
        Parser/metagrammar Parser/firstsets Parser/grammar Parser/pgen Parser/myreadline Parser/tokenizer
        Python/_warnings Python/Python-ast Python/asdl Python/ast Python/bltinmodule Python/ceval Python/compile
        Python/codecs Python/errors Python/frozen Python/future Python/getargs Python/getcompiler
        Python/getcopyright Python/getplatform Python/getversion Python/graminit Python/import Python/importdl
        Python/marshal Python/modsupport Python/mystrtoul Python/mysnprintf Python/peephole Python/pyarena
        Python/pyctype Python/pyfpe Python/pymath Python/pystate Python/pythonrun Python/random
        Python/structmember Python/symtable Python/sysmodule Python/traceback Python/getopt Python/pystrcmp
        Python/pystrtod Python/dtoa Python/formatter_unicode Python/formatter_string Python/thread
        Python/dynload_shlib
        Objects/abstract Objects/boolobject Objects/bufferobject Objects/bytes_methods Objects/bytearrayobject
        Objects/capsule Objects/cellobject Objects/classobject Objects/cobject Objects/codeobject
        Objects/complexobject Objects/descrobject Objects/enumobject Objects/exceptions Objects/genobject
        Objects/fileobject Objects/floatobject Objects/frameobject Objects/funcobject Objects/intobject
        Objects/iterobject Objects/listobject Objects/longobject Objects/dictobject Objects/memoryobject
        Objects/methodobject Objects/moduleobject Objects/object Objects/obmalloc Objects/rangeobject
        Objects/setobject Objects/sliceobject Objects/stringobject Objects/structseq Objects/tupleobject
        Objects/typeobject Objects/weakrefobject Objects/unicodeobject Objects/unicodectype
        # the modules of config.c: what the standard library files Project Reality imports need
        Modules/threadmodule Modules/signalmodule Modules/posixmodule Modules/errnomodule Modules/_sre
        Modules/_codecsmodule Modules/_weakref Modules/zipimport Modules/symtablemodule
        Modules/arraymodule Modules/cmathmodule Modules/mathmodule Modules/_math Modules/_struct
        Modules/operator Modules/_randommodule Modules/_collectionsmodule Modules/_heapqmodule
        Modules/itertoolsmodule Modules/stropmodule Modules/_functoolsmodule Modules/_localemodule
        Modules/timemodule Modules/datetimemodule Modules/_bisectmodule Modules/binascii Modules/cStringIO
        Modules/cPickle Modules/md5module Modules/md5 Modules/shamodule Modules/sha256module
        Modules/sha512module Modules/_json Modules/fcntlmodule Modules/selectmodule Modules/socketmodule
        Modules/_io/bufferedio Modules/_io/bytesio Modules/_io/fileio Modules/_io/iobase
        Modules/_io/_iomodule Modules/_io/stringio Modules/_io/textio
        Modules/zlibmodule)
    list(APPEND sources "${PY27_SRC}/${unit}.c")
endforeach()
foreach(unit IN ITEMS adler32 crc32 inffast inflate inftrees zutil deflate trees compress)
    list(APPEND sources "${PY27_ZLIB}/${unit}.c")
endforeach()

add_library(dice_py SHARED ${sources} "${CMAKE_CURRENT_SOURCE_DIR}/config.c")
set_target_properties(dice_py PROPERTIES
    OUTPUT_NAME "dice_py27"
    LIBRARY_OUTPUT_DIRECTORY "${BF2_DICE_PY_OUTPUT_DIR}"
    C_STANDARD 90
    C_STANDARD_REQUIRED ON
    C_EXTENSIONS ON
    C_VISIBILITY_PRESET default
    POSITION_INDEPENDENT_CODE ON)
target_include_directories(dice_py
    PUBLIC ${BF2_PYTHON_INCLUDE_DIRS}
    PRIVATE "${PY27_ZLIB}" "${PY27_SRC}/Modules/_io")
target_compile_definitions(dice_py
    PRIVATE Py_BUILD_CORE NDEBUG)
target_compile_options(dice_py PRIVATE -fno-strict-aliasing -fwrapv -O2 -g -w)
if(ANDROID)
    target_compile_options(dice_py PRIVATE -fsigned-char)
endif()
include(CheckCCompilerFlag)
foreach(flag IN ITEMS -Wno-implicit-function-declaration -Wno-incompatible-pointer-types -Wno-int-conversion
        -Wno-implicit-int -Wno-return-mismatch)
    string(MAKE_C_IDENTIFIER "PY27_HAS${flag}" flag_var)
    check_c_compiler_flag("${flag}" ${flag_var})
    if(${flag_var})
        target_compile_options(dice_py PRIVATE "${flag}")
    endif()
endforeach()
set_source_files_properties("${PY27_SRC}/Modules/getpath.c" PROPERTIES COMPILE_DEFINITIONS
    "PREFIX=\"/usr/local\";EXEC_PREFIX=\"/usr/local\";VERSION=\"2.7\";VPATH=\"\";PYTHONPATH=\":plat-linux2\"")
# linux2: what the Linux server of Project Reality reports as sys.platform
set_source_files_properties("${PY27_SRC}/Python/getplatform.c" PROPERTIES COMPILE_DEFINITIONS
    "PLATFORM=\"linux2\"")
find_package(Threads REQUIRED)
target_link_libraries(dice_py PRIVATE Threads::Threads ${CMAKE_DL_LIBS} m)
include(CheckFunctionExists)
check_function_exists(openpty PY27_OPENPTY_IN_LIBC)
if(NOT PY27_OPENPTY_IN_LIBC AND NOT ANDROID)
    target_link_libraries(dice_py PRIVATE util)
endif()
target_link_options(dice_py PRIVATE -Wl,--no-undefined)
