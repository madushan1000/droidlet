/*
 * Point the bionic linker's GDB support at the host loader's struct r_debug.
 *
 * subprojects/bionic_translation keeps _r_debug_ptr null until the main
 * executable fills it in, because only the main executable is guaranteed to
 * have DT_DEBUG populated by the host loader.  The shim linker dereferences
 * _r_debug_ptr from apkenv_notify_gdb_of_load() on the first bionic dlopen(),
 * so without this constructor the first app JNI library load segfaults.
 *
 * This mirrors subprojects/bionic_translation/main_executable/bionic_compat.c
 * without the ARM-only TLS slot definition (x86_64 glibc already places the
 * stack guard where bionic expects it).
 */

#include <link.h>
#include <stdint.h>

extern ElfW(Dyn) _DYNAMIC[];
extern struct r_debug *_r_debug_ptr;

__attribute__((constructor)) static void droidlet_init_bionic_r_debug(void) {
#ifdef __GLIBC__
    /* glibc exports _r_debug and fills it in before constructors run. */
    _r_debug_ptr = &_r_debug;
#else
    for (const ElfW(Dyn)* dyn = _DYNAMIC; dyn->d_tag != DT_NULL; ++dyn) {
        if (dyn->d_tag == DT_DEBUG) {
            _r_debug_ptr = (struct r_debug*)(uintptr_t)dyn->d_un.d_ptr;
            break;
        }
    }
#endif
}
