#pragma once

#include <cstdint>

#if defined(_WIN32)
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#endif

#include <glad/glad.h>

namespace ssoptimizer::render {

inline void drawColoredTexturedImmediate(const GLfloat* vertices,
                                         const GLfloat* texCoords,
                                         const GLubyte* colors,
                                         const GLsizei vertexCount) {
    glBegin(GL_QUADS);
    for (GLsizei i = 0; i < vertexCount; i++) {
        const int colorIndex = i * 4;
        const int coordIndex = i * 2;
        glColor4ub(colors[colorIndex],
                   colors[colorIndex + 1],
                   colors[colorIndex + 2],
                   colors[colorIndex + 3]);
        glTexCoord2f(texCoords[coordIndex], texCoords[coordIndex + 1]);
        glVertex2f(vertices[coordIndex], vertices[coordIndex + 1]);
    }
    glEnd();
}

}
