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
typedef int GLsizei;
typedef unsigned char GLubyte;
typedef float GLfloat;
typedef uint64_t GLuint64;
typedef struct __GLsync *GLsync;

#define GL_QUADS 0x0007

typedef void (APIENTRYP PFNGLBEGINPROC)(GLenum mode);
typedef void (APIENTRYP PFNGLENDPROC)(void);
typedef void (APIENTRYP PFNGLCOLOR4UBPROC)(GLubyte red, GLubyte green, GLubyte blue, GLubyte alpha);
typedef void (APIENTRYP PFNGLTEXCOORD2FPROC)(GLfloat s, GLfloat t);
typedef void (APIENTRYP PFNGLVERTEX2FPROC)(GLfloat x, GLfloat y);
typedef GLsync (APIENTRYP PFNGLFENCESYNCPROC)(GLenum condition, GLbitfield flags);
typedef void (APIENTRYP PFNGLWAITSYNCPROC)(GLsync sync, GLbitfield flags, GLuint64 timeout);
typedef GLenum (APIENTRYP PFNGLCLIENTWAITSYNCPROC)(GLsync sync, GLbitfield flags, GLuint64 timeout);
typedef void (APIENTRYP PFNGLDELETESYNCPROC)(GLsync sync);
typedef void (APIENTRYP PFNGLMEMORYBARRIERPROC)(GLbitfield barriers);

extern PFNGLBEGINPROC glad_glBegin;
extern PFNGLENDPROC glad_glEnd;
extern PFNGLCOLOR4UBPROC glad_glColor4ub;
extern PFNGLTEXCOORD2FPROC glad_glTexCoord2f;
extern PFNGLVERTEX2FPROC glad_glVertex2f;
extern PFNGLFENCESYNCPROC glad_glFenceSync;
extern PFNGLWAITSYNCPROC glad_glWaitSync;
extern PFNGLCLIENTWAITSYNCPROC glad_glClientWaitSync;
extern PFNGLDELETESYNCPROC glad_glDeleteSync;
extern PFNGLMEMORYBARRIERPROC glad_glMemoryBarrier;

#define glBegin glad_glBegin
#define glEnd glad_glEnd
#define glColor4ub glad_glColor4ub
#define glTexCoord2f glad_glTexCoord2f
#define glVertex2f glad_glVertex2f

int gladLoadGL(void);

#ifdef __cplusplus
}
#endif

#endif
