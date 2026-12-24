#pragma once

#include <cmath>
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

constexpr float DEG_TO_RAD = 0.017453292519943295769f;
constexpr float TEX_MIN = 0.01f;
constexpr float TEX_MAX = 0.99f;
constexpr float TEX_PAD = 0.01f;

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

inline void computeSinCos(const float angleDeg, float& sinOut, float& cosOut) {
    const float radians = angleDeg * DEG_TO_RAD;
#if defined(__GNUC__) || defined(__clang__)
    __builtin_sincosf(radians, &sinOut, &cosOut);
#else
    sinOut = std::sin(radians);
    cosOut = std::cos(radians);
#endif
}

}
