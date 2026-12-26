#ifndef SSOPTIMIZER_GLAD_H
#define SSOPTIMIZER_GLAD_H

#include <stddef.h>
#include <stdint.h>

#if defined(_WIN32) && !defined(APIENTRY) && !defined(__CYGWIN__) && !defined(__SCITECH_SNAP__)
#define APIENTRY __stdcall
#endif
#ifndef APIENTRY
#define APIENTRY
#endif
#ifndef APIENTRYP
#define APIENTRYP APIENTRY *
#endif

#ifdef __cplusplus
extern "C" {
#endif

typedef unsigned int GLenum;
typedef unsigned int GLbitfield;
typedef uint64_t GLuint64;
typedef struct __GLsync *GLsync;

typedef GLsync (APIENTRYP PFNGLFENCESYNCPROC)(GLenum condition, GLbitfield flags);
typedef void (APIENTRYP PFNGLWAITSYNCPROC)(GLsync sync, GLbitfield flags, GLuint64 timeout);
typedef GLenum (APIENTRYP PFNGLCLIENTWAITSYNCPROC)(GLsync sync, GLbitfield flags, GLuint64 timeout);
typedef void (APIENTRYP PFNGLDELETESYNCPROC)(GLsync sync);
typedef void (APIENTRYP PFNGLMEMORYBARRIERPROC)(GLbitfield barriers);

extern PFNGLFENCESYNCPROC glad_glFenceSync;
extern PFNGLWAITSYNCPROC glad_glWaitSync;
extern PFNGLCLIENTWAITSYNCPROC glad_glClientWaitSync;
extern PFNGLDELETESYNCPROC glad_glDeleteSync;
extern PFNGLMEMORYBARRIERPROC glad_glMemoryBarrier;

int gladLoadGL(void);

#ifdef __cplusplus
}
#endif

#endif
