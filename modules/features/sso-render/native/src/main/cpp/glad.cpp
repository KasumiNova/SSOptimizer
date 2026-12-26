#include <glad/glad.h>
#include <stddef.h>
#include <stdint.h>

#if defined(_WIN32) || defined(__CYGWIN__)
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef _WINDOWS_
#undef APIENTRY
#endif
#include <windows.h>

static HMODULE libGL = NULL;
typedef void* (APIENTRYP PFNWGLGETPROCADDRESSPROC_PRIVATE)(const char*);
static PFNWGLGETPROCADDRESSPROC_PRIVATE gladGetProcAddressPtr = NULL;

static int open_gl(void) {
    libGL = LoadLibraryW(L"opengl32.dll");
    if (libGL != NULL) {
        void (*tmp)(void) = (void (*)(void)) GetProcAddress(libGL, "wglGetProcAddress");
        gladGetProcAddressPtr = (PFNWGLGETPROCADDRESSPROC_PRIVATE) tmp;
        return gladGetProcAddressPtr != NULL;
    }
    return 0;
}

static void close_gl(void) {
    if (libGL != NULL) {
        FreeLibrary(libGL);
        libGL = NULL;
    }
}

static void* get_proc(const char *namez) {
    if (libGL == NULL) {
        return NULL;
    }
    void *result = NULL;
    if (gladGetProcAddressPtr != NULL) {
        result = gladGetProcAddressPtr(namez);
        uintptr_t addr = (uintptr_t) result;
        if (addr == 1 || addr == 2 || addr == 3 || addr == (uintptr_t) -1) {
            result = NULL;
        }
    }
    if (result == NULL) {
        result = (void*) GetProcAddress(libGL, namez);
    }
    return result;
}
#else
#include <dlfcn.h>

static void *libGL = NULL;
#if !defined(__APPLE__) && !defined(__HAIKU__)
typedef void* (APIENTRYP PFNGLXGETPROCADDRESSPROC_PRIVATE)(const char*);
static PFNGLXGETPROCADDRESSPROC_PRIVATE gladGetProcAddressPtr = NULL;
#endif

static int open_gl(void) {
#ifdef __APPLE__
    static const char *NAMES[] = {
        "../Frameworks/OpenGL.framework/OpenGL",
        "/Library/Frameworks/OpenGL.framework/OpenGL",
        "/System/Library/Frameworks/OpenGL.framework/OpenGL",
        "/System/Library/Frameworks/OpenGL.framework/Versions/Current/OpenGL"
    };
#else
    static const char *NAMES[] = {"libGL.so.1", "libGL.so"};
#endif
    for (size_t i = 0; i < sizeof(NAMES) / sizeof(NAMES[0]); i++) {
        libGL = dlopen(NAMES[i], RTLD_NOW | RTLD_GLOBAL);
        if (libGL != NULL) {
#if defined(__APPLE__) || defined(__HAIKU__)
            return 1;
#else
            gladGetProcAddressPtr = (PFNGLXGETPROCADDRESSPROC_PRIVATE) dlsym(libGL, "glXGetProcAddressARB");
            return gladGetProcAddressPtr != NULL;
#endif
        }
    }
    return 0;
}

static void close_gl(void) {
    if (libGL != NULL) {
        dlclose(libGL);
        libGL = NULL;
    }
}

static void* get_proc(const char *namez) {
    if (libGL == NULL) {
        return NULL;
    }
    void *result = NULL;
#if !defined(__APPLE__) && !defined(__HAIKU__)
    if (gladGetProcAddressPtr != NULL) {
        result = gladGetProcAddressPtr(namez);
    }
#endif
    if (result == NULL) {
        result = dlsym(libGL, namez);
    }
    return result;
}
#endif

PFNGLBEGINPROC glad_glBegin = NULL;
PFNGLENDPROC glad_glEnd = NULL;
PFNGLCOLOR4UBPROC glad_glColor4ub = NULL;
PFNGLTEXCOORD2FPROC glad_glTexCoord2f = NULL;
PFNGLVERTEX2FPROC glad_glVertex2f = NULL;
PFNGLFENCESYNCPROC glad_glFenceSync = NULL;
PFNGLWAITSYNCPROC glad_glWaitSync = NULL;
PFNGLCLIENTWAITSYNCPROC glad_glClientWaitSync = NULL;
PFNGLDELETESYNCPROC glad_glDeleteSync = NULL;
PFNGLMEMORYBARRIERPROC glad_glMemoryBarrier = NULL;

int gladLoadGL(void) {
    if (!open_gl()) {
        return 0;
    }

    glad_glBegin = (PFNGLBEGINPROC) get_proc("glBegin");
    glad_glEnd = (PFNGLENDPROC) get_proc("glEnd");
    glad_glColor4ub = (PFNGLCOLOR4UBPROC) get_proc("glColor4ub");
    glad_glTexCoord2f = (PFNGLTEXCOORD2FPROC) get_proc("glTexCoord2f");
    glad_glVertex2f = (PFNGLVERTEX2FPROC) get_proc("glVertex2f");

    glad_glFenceSync = (PFNGLFENCESYNCPROC) get_proc("glFenceSync");
    glad_glWaitSync = (PFNGLWAITSYNCPROC) get_proc("glWaitSync");
    glad_glClientWaitSync = (PFNGLCLIENTWAITSYNCPROC) get_proc("glClientWaitSync");
    glad_glDeleteSync = (PFNGLDELETESYNCPROC) get_proc("glDeleteSync");
    glad_glMemoryBarrier = (PFNGLMEMORYBARRIERPROC) get_proc("glMemoryBarrier");

    close_gl();

    return glad_glBegin != NULL
            && glad_glEnd != NULL
            && glad_glColor4ub != NULL
            && glad_glTexCoord2f != NULL
            && glad_glVertex2f != NULL;
}
