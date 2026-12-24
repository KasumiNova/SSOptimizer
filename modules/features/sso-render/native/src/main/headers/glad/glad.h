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
typedef unsigned int GLuint;
typedef int GLint;
typedef int GLsizei;
typedef unsigned char GLubyte;
typedef float GLfloat;
typedef uint64_t GLuint64;
typedef ptrdiff_t GLintptr;
typedef ptrdiff_t GLsizeiptr;
typedef struct __GLsync *GLsync;

#define GL_ONE 1
#define GL_TRIANGLES 0x0004
#define GL_TRIANGLE_FAN 0x0006
#define GL_QUADS 0x0007
#define GL_QUAD_STRIP 0x0008
#define GL_SRC_ALPHA 0x0302
#define GL_BLEND 0x0BE2
#define GL_TEXTURE_2D 0x0DE1
#define GL_UNSIGNED_BYTE 0x1401
#define GL_UNSIGNED_SHORT 0x1403
#define GL_FLOAT 0x1406
#define GL_VERTEX_ARRAY 0x8074
#define GL_COLOR_ARRAY 0x8076
#define GL_TEXTURE_COORD_ARRAY 0x8078
#define GL_ARRAY_BUFFER 0x8892
#define GL_ELEMENT_ARRAY_BUFFER 0x8893
#define GL_ARRAY_BUFFER_BINDING 0x8894
#define GL_ELEMENT_ARRAY_BUFFER_BINDING 0x8895
#define GL_STREAM_DRAW 0x88E0
#define GL_CURRENT_BIT 0x00000001
#define GL_CLIENT_VERTEX_ARRAY_BIT 0x00000002
#define GL_ENABLE_BIT 0x00002000
#define GL_COLOR_BUFFER_BIT 0x00004000
#define GL_TEXTURE_BIT 0x00040000

typedef void (APIENTRYP PFNGLBEGINPROC)(GLenum mode);
typedef void (APIENTRYP PFNGLENDPROC)(void);
typedef void (APIENTRYP PFNGLBINDBUFFERPROC)(GLenum target, GLuint buffer);
typedef void (APIENTRYP PFNGLBUFFERDATAPROC)(GLenum target, GLsizeiptr size, const void *data, GLenum usage);
typedef void (APIENTRYP PFNGLBUFFERSUBDATAPROC)(GLenum target, GLintptr offset, GLsizeiptr size, const void *data);
typedef void (APIENTRYP PFNGLBINDTEXTUREPROC)(GLenum target, GLuint texture);
typedef void (APIENTRYP PFNGLBLENDFUNCPROC)(GLenum sfactor, GLenum dfactor);
typedef void (APIENTRYP PFNGLCOLOR4UBPROC)(GLubyte red, GLubyte green, GLubyte blue, GLubyte alpha);
typedef void (APIENTRYP PFNGLCOLORPOINTERPROC)(GLint size, GLenum type, GLsizei stride, const void *pointer);
typedef void (APIENTRYP PFNGLDRAWARRAYSPROC)(GLenum mode, GLint first, GLsizei count);
typedef void (APIENTRYP PFNGLDRAWELEMENTSPROC)(GLenum mode, GLsizei count, GLenum type, const void *indices);
typedef void (APIENTRYP PFNGLENABLEPROC)(GLenum cap);
typedef void (APIENTRYP PFNGLENABLECLIENTSTATEPROC)(GLenum array);
typedef void (APIENTRYP PFNGLGETINTEGERVPROC)(GLenum pname, GLint *data);
typedef void (APIENTRYP PFNGLPOPATTRIBPROC)(void);
typedef void (APIENTRYP PFNGLPOPCLIENTATTRIBPROC)(void);
typedef void (APIENTRYP PFNGLPUSHATTRIBPROC)(GLbitfield mask);
typedef void (APIENTRYP PFNGLPUSHCLIENTATTRIBPROC)(GLbitfield mask);
typedef void (APIENTRYP PFNGLTEXCOORD2FPROC)(GLfloat s, GLfloat t);
typedef void (APIENTRYP PFNGLTEXCOORDPOINTERPROC)(GLint size, GLenum type, GLsizei stride, const void *pointer);
typedef void (APIENTRYP PFNGLVERTEX2FPROC)(GLfloat x, GLfloat y);
typedef void (APIENTRYP PFNGLVERTEXPOINTERPROC)(GLint size, GLenum type, GLsizei stride, const void *pointer);
typedef GLsync (APIENTRYP PFNGLFENCESYNCPROC)(GLenum condition, GLbitfield flags);
typedef void (APIENTRYP PFNGLWAITSYNCPROC)(GLsync sync, GLbitfield flags, GLuint64 timeout);
typedef GLenum (APIENTRYP PFNGLCLIENTWAITSYNCPROC)(GLsync sync, GLbitfield flags, GLuint64 timeout);
typedef void (APIENTRYP PFNGLDELETESYNCPROC)(GLsync sync);
typedef void (APIENTRYP PFNGLMEMORYBARRIERPROC)(GLbitfield barriers);

extern PFNGLBEGINPROC glad_glBegin;
extern PFNGLENDPROC glad_glEnd;
extern PFNGLBINDBUFFERPROC glad_glBindBuffer;
extern PFNGLBUFFERDATAPROC glad_glBufferData;
extern PFNGLBUFFERSUBDATAPROC glad_glBufferSubData;
extern PFNGLBINDTEXTUREPROC glad_glBindTexture;
extern PFNGLBLENDFUNCPROC glad_glBlendFunc;
extern PFNGLCOLOR4UBPROC glad_glColor4ub;
extern PFNGLCOLORPOINTERPROC glad_glColorPointer;
extern PFNGLDRAWARRAYSPROC glad_glDrawArrays;
extern PFNGLDRAWELEMENTSPROC glad_glDrawElements;
extern PFNGLENABLEPROC glad_glEnable;
extern PFNGLENABLECLIENTSTATEPROC glad_glEnableClientState;
extern PFNGLGETINTEGERVPROC glad_glGetIntegerv;
extern PFNGLPOPATTRIBPROC glad_glPopAttrib;
extern PFNGLPOPCLIENTATTRIBPROC glad_glPopClientAttrib;
extern PFNGLPUSHATTRIBPROC glad_glPushAttrib;
extern PFNGLPUSHCLIENTATTRIBPROC glad_glPushClientAttrib;
extern PFNGLTEXCOORD2FPROC glad_glTexCoord2f;
extern PFNGLTEXCOORDPOINTERPROC glad_glTexCoordPointer;
extern PFNGLVERTEX2FPROC glad_glVertex2f;
extern PFNGLVERTEXPOINTERPROC glad_glVertexPointer;
extern PFNGLFENCESYNCPROC glad_glFenceSync;
extern PFNGLWAITSYNCPROC glad_glWaitSync;
extern PFNGLCLIENTWAITSYNCPROC glad_glClientWaitSync;
extern PFNGLDELETESYNCPROC glad_glDeleteSync;
extern PFNGLMEMORYBARRIERPROC glad_glMemoryBarrier;

#define glBegin glad_glBegin
#define glEnd glad_glEnd
#define glBindBuffer glad_glBindBuffer
#define glBufferData glad_glBufferData
#define glBufferSubData glad_glBufferSubData
#define glBindTexture glad_glBindTexture
#define glBlendFunc glad_glBlendFunc
#define glColor4ub glad_glColor4ub
#define glColorPointer glad_glColorPointer
#define glDrawArrays glad_glDrawArrays
#define glDrawElements glad_glDrawElements
#define glEnable glad_glEnable
#define glEnableClientState glad_glEnableClientState
#define glGetIntegerv glad_glGetIntegerv
#define glPopAttrib glad_glPopAttrib
#define glPopClientAttrib glad_glPopClientAttrib
#define glPushAttrib glad_glPushAttrib
#define glPushClientAttrib glad_glPushClientAttrib
#define glTexCoord2f glad_glTexCoord2f
#define glTexCoordPointer glad_glTexCoordPointer
#define glVertex2f glad_glVertex2f
#define glVertexPointer glad_glVertexPointer

int gladLoadGL(void);

#ifdef __cplusplus
}
#endif

#endif
