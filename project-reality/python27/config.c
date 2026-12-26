/* The built-in modules of libdice_py27.so (python27/CMakeLists.txt). Everything else the scripts import comes from
 * the pylib-2.7.12.zip of the user's own Project Reality installation. */
#include "Python.h"

extern void initthread(void);
extern void initsignal(void);
extern void initposix(void);
extern void initerrno(void);
extern void init_sre(void);
extern void init_codecs(void);
extern void init_weakref(void);
extern void initzipimport(void);
extern void init_symtable(void);
extern void initarray(void);
extern void initcmath(void);
extern void initmath(void);
extern void init_struct(void);
extern void initoperator(void);
extern void init_random(void);
extern void init_collections(void);
extern void init_heapq(void);
extern void inititertools(void);
extern void initstrop(void);
extern void init_functools(void);
extern void init_locale(void);
extern void inittime(void);
extern void initdatetime(void);
extern void init_bisect(void);
extern void initbinascii(void);
extern void initcStringIO(void);
extern void initcPickle(void);
extern void init_md5(void);
extern void init_sha(void);
extern void init_sha256(void);
extern void init_sha512(void);
extern void init_json(void);
extern void initfcntl(void);
extern void initselect(void);
extern void init_socket(void);
extern void init_io(void);
extern void initzlib(void);
extern void initgc(void);
extern void PyMarshal_Init(void);
extern void initimp(void);
extern void _PyWarnings_Init(void);

struct _inittab _PyImport_Inittab[] = {
    {"thread", initthread},
    {"signal", initsignal},
    {"posix", initposix},
    {"errno", initerrno},
    {"_sre", init_sre},
    {"_codecs", init_codecs},
    {"_weakref", init_weakref},
    {"zipimport", initzipimport},
    {"_symtable", init_symtable},
    {"array", initarray},
    {"cmath", initcmath},
    {"math", initmath},
    {"_struct", init_struct},
    {"operator", initoperator},
    {"_random", init_random},
    {"_collections", init_collections},
    {"_heapq", init_heapq},
    {"itertools", inititertools},
    {"strop", initstrop},
    {"_functools", init_functools},
    {"_locale", init_locale},
    {"time", inittime},
    {"datetime", initdatetime},
    {"_bisect", init_bisect},
    {"binascii", initbinascii},
    {"cStringIO", initcStringIO},
    {"cPickle", initcPickle},
    {"_md5", init_md5},
    {"_sha", init_sha},
    {"_sha256", init_sha256},
    {"_sha512", init_sha512},
    {"_json", init_json},
    {"fcntl", initfcntl},
    {"select", initselect},
    {"_socket", init_socket},
    {"_io", init_io},
    {"zlib", initzlib},
    {"gc", initgc},
    {"marshal", PyMarshal_Init},
    {"imp", initimp},
    {"_warnings", _PyWarnings_Init},
    {"__main__", NULL},
    {"__builtin__", NULL},
    {"sys", NULL},
    {"exceptions", NULL},
    {0, 0}
};
