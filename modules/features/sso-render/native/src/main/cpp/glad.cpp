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
PFNGLBINDBUFFERPROC glad_glBindBuffer = NULL;
PFNGLBUFFERDATAPROC glad_glBufferData = NULL;
PFNGLBUFFERSUBDATAPROC glad_glBufferSubData = NULL;
PFNGLBINDTEXTUREPROC glad_glBindTexture = NULL;
PFNGLBLENDFUNCPROC glad_glBlendFunc = NULL;
PFNGLCOLOR4UBPROC glad_glColor4ub = NULL;
PFNGLCOLORPOINTERPROC glad_glColorPointer = NULL;
PFNGLDRAWARRAYSPROC glad_glDrawArrays = NULL;
PFNGLDRAWELEMENTSPROC glad_glDrawElements = NULL;
PFNGLENABLEPROC glad_glEnable = NULL;
PFNGLENABLECLIENTSTATEPROC glad_glEnableClientState = NULL;
PFNGLGETINTEGERVPROC glad_glGetIntegerv = NULL;
PFNGLPOPATTRIBPROC glad_glPopAttrib = NULL;
PFNGLPOPCLIENTATTRIBPROC glad_glPopClientAttrib = NULL;
PFNGLPUSHATTRIBPROC glad_glPushAttrib = NULL;
PFNGLPUSHCLIENTATTRIBPROC glad_glPushClientAttrib = NULL;
PFNGLTEXCOORD2FPROC glad_glTexCoord2f = NULL;
PFNGLTEXCOORDPOINTERPROC glad_glTexCoordPointer = NULL;
PFNGLVERTEX2FPROC glad_glVertex2f = NULL;
PFNGLVERTEXPOINTERPROC glad_glVertexPointer = NULL;
PFNGLFENCESYNCPROC glad_glFenceSync = NULL;
PFNGLWAITSYNCPROC glad_glWaitSync = NULL;
PFNGLCLIENTWAITSYNCPROC glad_glClientWaitSync = NULL;
PFNGLDELETESYNCPROC glad_glDeleteSync = NULL;
PFNGLMEMORYBARRIERPROC glad_glMemoryBarrier = NULL;

static void* get_proc_fallback(const char *primary, const char *fallback) {
    void *fn = get_proc(primary);
    return fn != NULL ? fn : get_proc(fallback);
}

int gladLoadGL(void) {
    if (!open_gl()) {
        return 0;
    }

    glad_glBegin = (PFNGLBEGINPROC) get_proc("glBegin");
    glad_glEnd = (PFNGLENDPROC) get_proc("glEnd");
    glad_glBindBuffer = (PFNGLBINDBUFFERPROC) get_proc_fallback("glBindBuffer", "glBindBufferARB");
    glad_glBufferData = (PFNGLBUFFERDATAPROC) get_proc_fallback("glBufferData", "glBufferDataARB");
    glad_glBufferSubData = (PFNGLBUFFERSUBDATAPROC) get_proc_fallback("glBufferSubData", "glBufferSubDataARB");
    glad_glBindTexture = (PFNGLBINDTEXTUREPROC) get_proc("glBindTexture");
    glad_glBlendFunc = (PFNGLBLENDFUNCPROC) get_proc("glBlendFunc");
    glad_glColor4ub = (PFNGLCOLOR4UBPROC) get_proc("glColor4ub");
    glad_glColorPointer = (PFNGLCOLORPOINTERPROC) get_proc("glColorPointer");
    glad_glDrawArrays = (PFNGLDRAWARRAYSPROC) get_proc("glDrawArrays");
    glad_glDrawElements = (PFNGLDRAWELEMENTSPROC) get_proc("glDrawElements");
    glad_glEnable = (PFNGLENABLEPROC) get_proc("glEnable");
    glad_glEnableClientState = (PFNGLENABLECLIENTSTATEPROC) get_proc("glEnableClientState");
    glad_glGetIntegerv = (PFNGLGETINTEGERVPROC) get_proc("glGetIntegerv");
    glad_glPopAttrib = (PFNGLPOPATTRIBPROC) get_proc("glPopAttrib");
    glad_glPopClientAttrib = (PFNGLPOPCLIENTATTRIBPROC) get_proc("glPopClientAttrib");
    glad_glPushAttrib = (PFNGLPUSHATTRIBPROC) get_proc("glPushAttrib");
    glad_glPushClientAttrib = (PFNGLPUSHCLIENTATTRIBPROC) get_proc("glPushClientAttrib");
    glad_glTexCoord2f = (PFNGLTEXCOORD2FPROC) get_proc("glTexCoord2f");
    glad_glTexCoordPointer = (PFNGLTEXCOORDPOINTERPROC) get_proc("glTexCoordPointer");
    glad_glVertex2f = (PFNGLVERTEX2FPROC) get_proc("glVertex2f");
    glad_glVertexPointer = (PFNGLVERTEXPOINTERPROC) get_proc("glVertexPointer");

    glad_glFenceSync = (PFNGLFENCESYNCPROC) get_proc("glFenceSync");
    glad_glWaitSync = (PFNGLWAITSYNCPROC) get_proc("glWaitSync");
    glad_glClientWaitSync = (PFNGLCLIENTWAITSYNCPROC) get_proc("glClientWaitSync");
    glad_glDeleteSync = (PFNGLDELETESYNCPROC) get_proc("glDeleteSync");
    glad_glMemoryBarrier = (PFNGLMEMORYBARRIERPROC) get_proc("glMemoryBarrier");

    close_gl();

    return glad_glBegin != NULL
            && glad_glEnd != NULL
            && glad_glBindBuffer != NULL
            && glad_glBufferData != NULL
            && glad_glBufferSubData != NULL
            && glad_glBindTexture != NULL
            && glad_glBlendFunc != NULL
            && glad_glColor4ub != NULL
            && glad_glColorPointer != NULL
            && glad_glDrawArrays != NULL
            && glad_glDrawElements != NULL
            && glad_glEnable != NULL
            && glad_glEnableClientState != NULL
            && glad_glGetIntegerv != NULL
            && glad_glPopAttrib != NULL
            && glad_glPopClientAttrib != NULL
            && glad_glPushAttrib != NULL
            && glad_glPushClientAttrib != NULL
            && glad_glTexCoord2f != NULL
            && glad_glTexCoordPointer != NULL
            && glad_glVertex2f != NULL
            && glad_glVertexPointer != NULL;
}
