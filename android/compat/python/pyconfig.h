/* [CHOSEN, not recovered] Android port: OpenBF2's Linux x86-64 configure output for Python 2.3
 * (Code/BF2/External/python-embedded/linux/pyconfig.h, next on the include path), with what differs on
 * arm64 Android (bionic, API 28). */
#include_next <pyconfig.h>
#undef VA_LIST_IS_ARRAY              /* AAPCS64: va_list is a struct, copied by assignment */
#undef SIZEOF_FPOS_T
#define SIZEOF_FPOS_T 8              /* bionic: fpos_t is off_t */
#undef HAVE_LIBINTL_H                /* no gettext */
#undef HAVE_BIND_TEXTDOMAIN_CODESET
#undef HAVE_GETLOADAVG               /* API 29 */
#undef HAVE_CONFSTR
#undef HAVE_CRYPT_H
#undef HAVE_LIBCRYPT
#undef HAVE_FTIME                    /* no <sys/timeb.h> */
#undef HAVE_SYS_TIMEB_H
#undef HAVE_TMPNAM_R                 /* glibc only */
#undef HAVE_REALPATH                 /* sysmodule's MAXPATHLEN buffer is below bionic's PATH_MAX */
