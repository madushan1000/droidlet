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

#define _GNU_SOURCE
#include <dirent.h>
#include <link.h>
#include <stdint.h>
#include <string.h>

extern ElfW(Dyn) _DYNAMIC[];
extern struct r_debug *_r_debug_ptr;

/*
 * Android's directory enumerators never surface "." or ".." to Gecko's
 * nsDirEnumerator callers.  glibc's readdir()/readdir64() do return them, and
 * Gecko's IndexedDB quota initialisation treats the "." entry as a malformed
 * database entry, which makes every QuotaManager origin fail to initialise
 * (localStorage, IndexedDB and CacheStorage then all throw NS_ERROR_FAILURE).
 * Hide the two synthetic entries in the bionic wrappers.
 */
static int droidlet_dot_entry(const char* name) {
    return name != NULL &&
           (name[0] == '.' && (name[1] == '\0' || (name[1] == '.' && name[2] == '\0')));
}

struct dirent* bionic_readdir(DIR* dir) {
    struct dirent* entry;
    do {
        entry = readdir(dir);
    } while (entry != NULL && droidlet_dot_entry(entry->d_name));
    return entry;
}

struct dirent64* bionic_readdir64(DIR* dir) {
    struct dirent64* entry;
    do {
        entry = readdir64(dir);
    } while (entry != NULL && droidlet_dot_entry(entry->d_name));
    return entry;
}

int bionic_readdir_r(DIR* dir, struct dirent* entry, struct dirent** result) {
    int status;
    do {
        status = readdir_r(dir, entry, result);
    } while (status == 0 && *result != NULL && droidlet_dot_entry((*result)->d_name));
    return status;
}

int bionic_readdir64_r(DIR* dir, struct dirent64* entry, struct dirent64** result) {
    int status;
    do {
        status = readdir64_r(dir, entry, result);
    } while (status == 0 && *result != NULL && droidlet_dot_entry((*result)->d_name));
    return status;
}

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
