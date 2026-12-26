/* Python 2.7 on arm64 Android (bionic, API 28): the Linux x86-64 configure output next on the include path,
 * with what differs. */
#include_next <pyconfig.h>
#undef VA_LIST_IS_ARRAY              /* AAPCS64: va_list is a struct */
#undef SIZEOF_FPOS_T
#define SIZEOF_FPOS_T 8
#undef SIZEOF_LONG_DOUBLE
#define SIZEOF_LONG_DOUBLE 16
#undef HAVE_GCC_ASM_FOR_X87          /* the x87 control word */
#undef HAVE_LIBINTL_H
#undef HAVE_BIND_TEXTDOMAIN_CODESET
#undef HAVE_GETLOADAVG               /* API 29 */
#undef HAVE_LCHMOD
#undef HAVE_WAIT3
#undef HAVE_CONFSTR
#undef HAVE_CRYPT_H
#undef HAVE_LIBCRYPT
#undef HAVE_FTIME
#undef HAVE_SYS_TIMEB_H
#undef HAVE_TMPNAM_R
#undef HAVE_REALPATH
#undef HAVE_STROPTS_H
#undef HAVE_CTERMID_R
#undef HAVE_NCURSES_H
#undef HAVE_CURSES_H
#undef HAVE_TERM_H
#undef HAVE_GETHOSTBYNAME_R_3_ARG
#undef HAVE_GETHOSTBYNAME_R_5_ARG
#undef HAVE_BROKEN_POSIX_SEMAPHORES
#define HAVE_BROKEN_POSIX_SEMAPHORES 1
#if defined(__cplusplus) && defined(__clang__)
/* Python 2.7's headers say "register", which clang refuses in C++17 */
#pragma clang diagnostic ignored "-Wregister"
#endif
