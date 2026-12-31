#include "github_kasuminova_ssoptimizer_common_font_NativeFontRasterizer.h"
#include "github_kasuminova_ssoptimizer_common_runtime_NativeRuntime.h"

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <exception>
#include <filesystem>
#include <limits>
#include <memory>
#include <string>
#include <vector>

#ifdef _WIN32
#include <windows.h>
#endif

#include <jni.h>

#if defined(SSOPTIMIZER_HAVE_FREETYPE) && __has_include(<ft2build.h>)
#include <ft2build.h>
#include FT_FREETYPE_H
#include FT_GLYPH_H
#include FT_MULTIPLE_MASTERS_H
#include FT_OUTLINE_H
#include FT_SFNT_NAMES_H
#include FT_STROKER_H
#include FT_TRUETYPE_IDS_H
#include FT_TRUETYPE_TABLES_H
#define SSOPTIMIZER_NATIVE_FREETYPE_AVAILABLE 1
#else
#define SSOPTIMIZER_NATIVE_FREETYPE_AVAILABLE 0
#endif

namespace {

constexpr const char* NATIVE_GLYPH_BITMAP_CLASS = "github/kasuminova/ssoptimizer/common/font/NativeGlyphBitmap";
constexpr const char* NATIVE_FONT_FACE_INFO_CLASS = "github/kasuminova/ssoptimizer/common/font/NativeFontFaceInfo";

#if SSOPTIMIZER_NATIVE_FREETYPE_AVAILABLE
struct MappedFontFile {
#ifdef _WIN32
    const FT_Byte* data = nullptr;
    FT_Long size = 0;

    ~MappedFontFile() {
        if (data) UnmapViewOfFile(data);
    }
#endif
};

struct NativeFaceHandle {
    FT_Library library = nullptr;
    FT_Face    face    = nullptr;
    // FT_Stroker 非线程安全，Java 调用方必须按 face 句柄同步访问。
    FT_Stroker stroker = nullptr;
    bool       antiAlias = true;
    bool       forceAutoHint = false;
    bool       embeddedBitmaps = false;
    int        hintMode  = 0;
    float      gamma = 1.0f;
    float      emboldenPx = 0.0f;
    std::array<unsigned char, 256> gammaLut{};
    MappedFontFile mapped;

    ~NativeFaceHandle() {
        if (stroker) FT_Stroker_Done(stroker);
        if (face) FT_Done_Face(face);
        if (library) FT_Done_FreeType(library);
    }
};

int rounded26_6(const FT_Pos value) {
    if (value >= 0) {
        return static_cast<int>((value + 32) >> 6);
    }
    return -static_cast<int>(((-value) + 32) >> 6);
}

int floor26_6(const FT_Pos value) {
    return static_cast<int>(value >> 6);
}

int ceil26_6(const FT_Pos value) {
    return static_cast<int>((value + 63) >> 6);
}

void buildGammaLut(const float gamma, std::array<unsigned char, 256>& out) {
    if (!std::isfinite(gamma) || std::abs(gamma - 1.0f) < 0.005f) {
        for (int i = 0; i < 256; i++) {
            out[static_cast<size_t>(i)] = static_cast<unsigned char>(i);
        }
        return;
    }
    const double invGamma = 1.0 / static_cast<double>(std::clamp(gamma, 1.0f, 3.0f));
    out[0] = 0;
    out[255] = 255;
    for (int i = 1; i < 255; i++) {
        const double corrected = std::pow(static_cast<double>(i) / 255.0, invGamma) * 255.0;
        const long rounded = std::lround(corrected);
        out[static_cast<size_t>(i)] = static_cast<unsigned char>(std::clamp<long>(rounded, 0L, 255L));
    }
}

FT_Int32 freetypeLoadFlags(const int hintMode,
                           const bool forceAutoHint,
                           const bool antiAlias,
                           const bool embeddedBitmaps) {
    FT_Int32 loadFlags = FT_LOAD_DEFAULT;
    if (forceAutoHint) {
        loadFlags |= FT_LOAD_FORCE_AUTOHINT;
    }
    if (!embeddedBitmaps) {
        loadFlags |= FT_LOAD_NO_BITMAP;
    }

    switch (hintMode) {
        case 1:
            loadFlags |= FT_LOAD_TARGET_LIGHT;
            break;
        case 2:
            loadFlags |= FT_LOAD_TARGET_NORMAL;
            break;
        case 3:
            loadFlags |= FT_LOAD_TARGET_MONO;
            break;
        case 4:
            loadFlags |= FT_LOAD_NO_HINTING;
            break;
        default:
            loadFlags |= antiAlias ? FT_LOAD_TARGET_LIGHT : FT_LOAD_TARGET_MONO;
            break;
    }
    return loadFlags;
}

FT_Render_Mode freetypeRenderMode(const int hintMode,
                                  const bool antiAlias) {
    if (!antiAlias || hintMode == 3) {
        return FT_RENDER_MODE_MONO;
    }
    return FT_RENDER_MODE_NORMAL;
}

std::filesystem::path fontFilePath(JNIEnv* env, jstring value) {
    const jsize length = env->GetStringLength(value);
#ifdef _WIN32
    std::wstring path(length, L'\0');
#else
    std::u16string path(length, u'\0');
#endif
    const jchar* chars = env->GetStringChars(value, nullptr);
    if (!chars) return {};
    std::copy_n(chars, length, path.begin());
    env->ReleaseStringChars(value, chars);
    if (path.find('\0') != path.npos) return {};
#ifdef _WIN32
    // Java 提供规范化绝对路径；长路径需要保留驱动器或 UNC 共享根。
    if (path.size() >= MAX_PATH && !path.starts_with(L"\\\\?\\") && !path.starts_with(L"\\\\.\\")) {
        if (path.starts_with(L"\\\\")) path.replace(0, 2, L"\\\\?\\UNC\\");
        else path.insert(0, L"\\\\?\\");
    }
#endif
    return std::filesystem::path(std::move(path));
}

bool fontFailure(const std::filesystem::path& path, const char* operation, long long code) {
    const auto utf8 = path.u8string();
    std::fprintf(stderr, "[SSOptimizer] font: %s failed (code=%lld), path=%s\n",
                 operation, code, reinterpret_cast<const char*>(utf8.c_str()));
    return false;
}

bool mapFontIfNeeded(const std::filesystem::path& path, MappedFontFile& mapped) {
#ifdef _WIN32
    if (mapped.data != nullptr) return true;
    HANDLE raw = CreateFileW(path.c_str(), GENERIC_READ, FILE_SHARE_READ | FILE_SHARE_DELETE, nullptr,
                             OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL, nullptr);
    if (raw == INVALID_HANDLE_VALUE) return fontFailure(path, "CreateFileW", GetLastError());
    using Handle = std::unique_ptr<void, decltype(&CloseHandle)>;
    Handle file(raw, CloseHandle);
    LARGE_INTEGER size;
    if (!GetFileSizeEx(file.get(), &size)) return fontFailure(path, "GetFileSizeEx", GetLastError());
    if (size.QuadPart <= 0 || size.QuadPart > std::numeric_limits<FT_Long>::max()) {
        return fontFailure(path, "FreeType file size in bytes", size.QuadPart);
    }
    Handle mapping(CreateFileMappingW(file.get(), nullptr, PAGE_READONLY, 0, 0, nullptr), CloseHandle);
    if (!mapping) return fontFailure(path, "CreateFileMappingW", GetLastError());
    mapped.data = static_cast<const FT_Byte*>(MapViewOfFile(mapping.get(), FILE_MAP_READ, 0, 0, 0));
    if (!mapped.data) return fontFailure(path, "MapViewOfFile", GetLastError());
    mapped.size = static_cast<FT_Long>(size.QuadPart);
    return true;
#else
    (void) path;
    (void) mapped;
    return true;
#endif
}

bool openFaceAt(const std::filesystem::path& path,
                const FT_Long faceIndex,
                FT_Library library,
                MappedFontFile& mapped,
                FT_Face& outFace) {
#ifdef _WIN32
    if (!mapFontIfNeeded(path, mapped)) return false;
    const FT_Error status = FT_New_Memory_Face(library, mapped.data, mapped.size, faceIndex, &outFace);
    return status == 0 || fontFailure(path, "FT_New_Memory_Face", status);
#else
    (void) mapped;
    const FT_Error status = FT_New_Face(library, path.c_str(), faceIndex, &outFace);
    return status == 0 || fontFailure(path, "FT_New_Face", status);
#endif
}

constexpr FT_ULong TAG_WGHT = FT_MAKE_TAG('w', 'g', 'h', 't');

void applyVariableWeight(FT_Library library,
                         FT_Face face,
                         const int namedInstanceIndex,
                         const int weightOverride) {
    if (face == nullptr || !FT_HAS_MULTIPLE_MASTERS(face)) {
        return;
    }
    if (namedInstanceIndex > 0) {
        FT_Set_Named_Instance(face, static_cast<FT_UInt>(namedInstanceIndex));
    }
    if (weightOverride <= 0) {
        return;
    }
    FT_MM_Var* mmVar = nullptr;
    if (FT_Get_MM_Var(face, &mmVar) != 0 || mmVar == nullptr) {
        return;
    }
    std::vector<FT_Fixed> coords(mmVar->num_axis, 0);
    if (FT_Get_Var_Design_Coordinates(face, mmVar->num_axis, coords.data()) != 0) {
        for (FT_UInt a = 0; a < mmVar->num_axis; a++) {
            coords[a] = mmVar->axis[a].def;
        }
    }
    bool updated = false;
    for (FT_UInt a = 0; a < mmVar->num_axis; a++) {
        if (mmVar->axis[a].tag == TAG_WGHT) {
            const FT_Fixed requested = static_cast<FT_Fixed>(weightOverride) << 16;
            coords[a] = std::clamp(requested, mmVar->axis[a].minimum, mmVar->axis[a].maximum);
            updated = true;
            break;
        }
    }
    if (updated) {
        FT_Set_Var_Design_Coordinates(face, mmVar->num_axis, coords.data());
    }
    FT_Done_MM_Var(library, mmVar);
}

bool initFace(const std::filesystem::path& fontPath,
              const int faceIndex,
              const int namedInstanceIndex,
              const int weightOverride,
              const float pixelSize,
              const int hintMode,
              const bool forceAutoHint,
              const bool antiAlias,
              const bool embeddedBitmaps,
              const float gamma,
              const float emboldenPx,
              NativeFaceHandle& out) {
    if (fontPath.empty() || !std::isfinite(pixelSize) || pixelSize <= 0.0f) {
        return fontFailure(fontPath, "invalid font path or pixel size", FT_Err_Invalid_Argument);
    }
    FT_Error status = FT_Init_FreeType(&out.library);
    if (status != 0) return fontFailure(fontPath, "FT_Init_FreeType", status);
    if (!openFaceAt(fontPath, static_cast<FT_Long>(std::max(0, faceIndex)), out.library, out.mapped, out.face)) {
        return false;
    }

    applyVariableWeight(out.library, out.face, namedInstanceIndex, weightOverride);
    FT_Select_Charmap(out.face, FT_ENCODING_UNICODE);
    const FT_F26Dot6 charHeight = static_cast<FT_F26Dot6>(std::lround(pixelSize * 64.0f));
    status = FT_Set_Char_Size(out.face, 0, std::max<FT_F26Dot6>(64, charHeight), 72, 72);
    if (status != 0) return fontFailure(fontPath, "FT_Set_Char_Size", status);

    out.antiAlias = antiAlias;
    out.forceAutoHint = forceAutoHint;
    out.embeddedBitmaps = embeddedBitmaps;
    out.hintMode = hintMode;
    out.gamma = std::isfinite(gamma) ? std::clamp(gamma, 1.0f, 3.0f) : 1.0f;
    out.emboldenPx = std::isfinite(emboldenPx) ? std::clamp(emboldenPx, 0.0f, 2.0f) : 0.0f;
    buildGammaLut(out.gamma, out.gammaLut);

    status = FT_Stroker_New(out.library, &out.stroker);
    if (status != 0) {
        fontFailure(fontPath, "FT_Stroker_New", status);
        out.stroker = nullptr;
    }
    return true;
}

bool loadPreparedGlyph(NativeFaceHandle* handle,
                       const jint codePoint,
                       int& outXAdvance) {
    const FT_Int32 loadFlags = freetypeLoadFlags(
            handle->hintMode,
            handle->forceAutoHint,
            handle->antiAlias,
            handle->embeddedBitmaps
    );
    if (FT_Load_Char(handle->face, static_cast<FT_ULong>(codePoint), loadFlags) != 0) {
        return false;
    }

    FT_GlyphSlot slot = handle->face->glyph;
    FT_Pos advance26_6 = slot->advance.x;
    if (handle->emboldenPx > 0.001f
            && slot->format == FT_GLYPH_FORMAT_OUTLINE
            && slot->outline.n_points > 0) {
        // 横向按目标字重增粗，纵向减至 60%，避免小号方块字（CJK）内部留白被垂直笔画堵死。
        const FT_Pos strengthX = static_cast<FT_Pos>(std::lround(handle->emboldenPx * 64.0f));
        const FT_Pos strengthY = static_cast<FT_Pos>(std::lround(handle->emboldenPx * 0.6f * 64.0f));
        if (strengthX > 0 || strengthY > 0) {
            FT_Outline_EmboldenXY(&slot->outline, strengthX, strengthY);
            if (advance26_6 > 0) {
                advance26_6 += strengthX / 2;
            }
        }
    }
    outXAdvance = std::max(0, rounded26_6(advance26_6));
    return true;
}

jobject createGlyphBitmap(JNIEnv* env,
                          const int width,
                          const int height,
                          jintArray argbPixels,
                          const int xOffset,
                          const int yOffset,
                          const int xAdvance) {
    jclass glyphClass = env->FindClass(NATIVE_GLYPH_BITMAP_CLASS);
    if (glyphClass == nullptr) {
        return nullptr;
    }

    jmethodID constructor = env->GetMethodID(glyphClass, "<init>", "(II[IIII)V");
    if (constructor == nullptr) {
        env->DeleteLocalRef(glyphClass);
        return nullptr;
    }

    jobject result = env->NewObject(glyphClass, constructor,
            static_cast<jint>(width),
            static_cast<jint>(height),
            argbPixels,
            static_cast<jint>(xOffset),
            static_cast<jint>(yOffset),
            static_cast<jint>(xAdvance));
    env->DeleteLocalRef(glyphClass);
    return result;
}

struct GrayBitmap {
    int left = 0;
    int top = 0;
    int width = 0;
    int height = 0;
    std::vector<unsigned char> alpha;

    bool empty() const {
        return width <= 0 || height <= 0 || alpha.empty();
    }
};

GrayBitmap ftBitmapToGray(const FT_Bitmap& bitmap,
                          const int left,
                          const int top) {
    GrayBitmap out;
    out.left = left;
    out.top = top;
    out.width = static_cast<int>(bitmap.width);
    out.height = static_cast<int>(bitmap.rows);
    if (out.width <= 0 || out.height <= 0 || bitmap.buffer == nullptr) {
        out.width = 0;
        out.height = 0;
        return out;
    }

    out.alpha.assign(static_cast<size_t>(out.width) * static_cast<size_t>(out.height), 0);
    const int pitch = std::abs(bitmap.pitch);
    for (int y = 0; y < out.height; y++) {
        const unsigned char* row = bitmap.buffer + static_cast<size_t>(y) * static_cast<size_t>(pitch);
        for (int x = 0; x < out.width; x++) {
            unsigned int alpha = 0;
            if (bitmap.pixel_mode == FT_PIXEL_MODE_MONO) {
                const unsigned char byteValue = row[x >> 3];
                const unsigned char bitMask = static_cast<unsigned char>(0x80u >> (x & 7));
                alpha = (byteValue & bitMask) != 0 ? 255u : 0u;
            } else {
                alpha = row[x];
            }
            out.alpha[static_cast<size_t>(y) * static_cast<size_t>(out.width) + static_cast<size_t>(x)] =
                    static_cast<unsigned char>(alpha);
        }
    }
    return out;
}

void applyGammaLut(GrayBitmap& bitmap, const std::array<unsigned char, 256>& lut) {
    for (unsigned char& alpha : bitmap.alpha) {
        alpha = lut[alpha];
    }
}

jobject grayBitmapToJava(JNIEnv* env,
                         const GrayBitmap& bitmap,
                         const int baseline,
                         const int xAdvance) {
    const int xOffset = bitmap.left;
    const int yOffset = baseline - bitmap.top;

    if (bitmap.empty()) {
        return createGlyphBitmap(env, 0, 0, nullptr, xOffset, yOffset, xAdvance);
    }

    const size_t pixelCount = static_cast<size_t>(bitmap.width) * static_cast<size_t>(bitmap.height);
    std::vector<jint> pixels(pixelCount, 0);
    for (size_t i = 0; i < pixelCount; i++) {
        pixels[i] = static_cast<jint>((static_cast<unsigned int>(bitmap.alpha[i]) << 24) | 0x00FFFFFFu);
    }

    jintArray pixelArray = env->NewIntArray(static_cast<jsize>(pixelCount));
    if (pixelArray == nullptr) {
        return nullptr;
    }
    env->SetIntArrayRegion(pixelArray, 0, static_cast<jsize>(pixelCount), pixels.data());
    if (env->ExceptionCheck()) {
        env->DeleteLocalRef(pixelArray);
        return nullptr;
    }

    jobject result = createGlyphBitmap(env, bitmap.width, bitmap.height, pixelArray, xOffset, yOffset, xAdvance);
    env->DeleteLocalRef(pixelArray);
    return result;
}

jobject rasterizeGlyph(JNIEnv* env,
                       NativeFaceHandle* handle,
                       const jint codePoint,
                       const jint baseline) {
    if (handle == nullptr || handle->face == nullptr) {
        return nullptr;
    }

    int xAdvance = 0;
    if (!loadPreparedGlyph(handle, codePoint, xAdvance)) {
        return nullptr;
    }

    FT_GlyphSlot slot = handle->face->glyph;
    const FT_Render_Mode renderMode = freetypeRenderMode(handle->hintMode, handle->antiAlias);
    if (slot->format != FT_GLYPH_FORMAT_BITMAP) {
        if (FT_Render_Glyph(slot, renderMode) != 0) {
            return nullptr;
        }
    }

    GrayBitmap fill = ftBitmapToGray(slot->bitmap, slot->bitmap_left, slot->bitmap_top);
    if (renderMode != FT_RENDER_MODE_MONO && handle->gamma > 1.005f && !fill.empty()) {
        applyGammaLut(fill, handle->gammaLut);
    }
    return grayBitmapToJava(env, fill, baseline, xAdvance);
}

jobject rasterizeGlyphStroked(JNIEnv* env,
                              NativeFaceHandle* handle,
                              const jint codePoint,
                              const jint baseline,
                              const jfloat strokeWidthPx) {
    if (handle == nullptr || handle->face == nullptr) {
        return nullptr;
    }
    if (!std::isfinite(strokeWidthPx) || strokeWidthPx <= 0.0f || handle->stroker == nullptr) {
        return rasterizeGlyph(env, handle, codePoint, baseline);
    }

    int xAdvance = 0;
    if (!loadPreparedGlyph(handle, codePoint, xAdvance)) {
        return nullptr;
    }

    FT_GlyphSlot slot = handle->face->glyph;

    // FT_Render_Glyph 会将 slot 转为位图，必须在渲染前提取独立轮廓副本。
    FT_Glyph outline = nullptr;
    if (FT_Get_Glyph(slot, &outline) != 0 || outline == nullptr
            || outline->format != FT_GLYPH_FORMAT_OUTLINE) {
        if (outline != nullptr) {
            FT_Done_Glyph(outline);
        }
        outline = nullptr;
    }

    const FT_Render_Mode renderMode = freetypeRenderMode(handle->hintMode, handle->antiAlias);
    if (slot->format != FT_GLYPH_FORMAT_BITMAP) {
        if (FT_Render_Glyph(slot, renderMode) != 0) {
            if (outline != nullptr) {
                FT_Done_Glyph(outline);
            }
            return nullptr;
        }
    }
    GrayBitmap fill = ftBitmapToGray(slot->bitmap, slot->bitmap_left, slot->bitmap_top);
    const auto returnFallbackFill = [&]() -> jobject {
        if (renderMode != FT_RENDER_MODE_MONO && handle->gamma > 1.005f && !fill.empty()) {
            applyGammaLut(fill, handle->gammaLut);
        }
        return grayBitmapToJava(env, fill, baseline, xAdvance);
    };

    if (outline == nullptr) {
        return returnFallbackFill();
    }

    FT_Stroker_Set(handle->stroker,
            static_cast<FT_Fixed>(std::lround(strokeWidthPx * 64.0)),
            FT_STROKER_LINECAP_ROUND,
            FT_STROKER_LINEJOIN_ROUND,
            0);
    if (FT_Glyph_StrokeBorder(&outline, handle->stroker, false, false) != 0) {
        FT_Done_Glyph(outline);
        return returnFallbackFill();
    }
    // destroy=false 保留原轮廓的显式释放责任，避开不同 FreeType 版本对失败路径所有权的含混语义。
    FT_Glyph strokeBitmap = outline;
    if (FT_Glyph_To_Bitmap(&strokeBitmap, renderMode, nullptr, false) != 0) {
        FT_Done_Glyph(outline);
        return returnFallbackFill();
    }
    FT_Done_Glyph(outline);

    const auto* strokedGlyph = reinterpret_cast<FT_BitmapGlyph>(strokeBitmap);
    const GrayBitmap stroke = ftBitmapToGray(strokedGlyph->bitmap, strokedGlyph->left, strokedGlyph->top);
    FT_Done_Glyph(strokeBitmap);

    if (stroke.empty()) {
        return returnFallbackFill();
    }

    const int unionLeft = fill.empty() ? stroke.left : std::min(fill.left, stroke.left);
    const int unionTop = fill.empty() ? stroke.top : std::max(fill.top, stroke.top);
    const int unionRight = fill.empty()
            ? stroke.left + stroke.width
            : std::max(fill.left + fill.width, stroke.left + stroke.width);
    const int unionBottom = fill.empty()
            ? stroke.top - stroke.height
            : std::min(fill.top - fill.height, stroke.top - stroke.height);

    GrayBitmap merged;
    merged.left = unionLeft;
    merged.top = unionTop;
    merged.width = std::max(0, unionRight - unionLeft);
    merged.height = std::max(0, unionTop - unionBottom);
    if (merged.width > 0 && merged.height > 0) {
        merged.alpha.assign(
                static_cast<size_t>(merged.width) * static_cast<size_t>(merged.height), 0);
    }

    const auto blendInto = [&merged](const GrayBitmap& src) {
        if (src.empty()) {
            return;
        }
        for (int sy = 0; sy < src.height; sy++) {
            const int dy = merged.top - (src.top - sy);
            if (dy < 0 || dy >= merged.height) {
                continue;
            }
            const int dxStart = src.left - merged.left;
            for (int sx = 0; sx < src.width; sx++) {
                const int dx = dxStart + sx;
                if (dx < 0 || dx >= merged.width) {
                    continue;
                }
                unsigned char& dst = merged.alpha[
                        static_cast<size_t>(dy) * static_cast<size_t>(merged.width) + static_cast<size_t>(dx)];
                dst = std::max(dst, src.alpha[
                        static_cast<size_t>(sy) * static_cast<size_t>(src.width) + static_cast<size_t>(sx)]);
            }
        }
    };
    blendInto(fill);
    blendInto(stroke);

    return grayBitmapToJava(env, merged, baseline, xAdvance);
}

jintArray measureGlyph(JNIEnv* env,
                       NativeFaceHandle* handle,
                       const jint codePoint,
                       const jint baseline) {
    if (handle == nullptr || handle->face == nullptr) {
        return nullptr;
    }

    int xAdvance = 0;
    if (!loadPreparedGlyph(handle, codePoint, xAdvance)) {
        return nullptr;
    }

    FT_GlyphSlot slot = handle->face->glyph;
    int width = 0;
    int height = 0;
    int xOffset = 0;
    int yOffset = baseline;
    if (slot->format == FT_GLYPH_FORMAT_OUTLINE && slot->outline.n_points > 0) {
        FT_BBox cbox{};
        FT_Outline_Get_CBox(&slot->outline, &cbox);
        if (cbox.xMax > cbox.xMin && cbox.yMax > cbox.yMin) {
            const int left = floor26_6(cbox.xMin);
            const int right = ceil26_6(cbox.xMax);
            const int bottom = floor26_6(cbox.yMin);
            const int top = ceil26_6(cbox.yMax);
            width = std::max(0, right - left);
            height = std::max(0, top - bottom);
            xOffset = left;
            yOffset = baseline - top;
        }
    } else if (slot->format == FT_GLYPH_FORMAT_BITMAP) {
        width = static_cast<int>(slot->bitmap.width);
        height = static_cast<int>(slot->bitmap.rows);
        xOffset = slot->bitmap_left;
        yOffset = baseline - slot->bitmap_top;
    }

    jint values[5] = {
            static_cast<jint>(width),
            static_cast<jint>(height),
            static_cast<jint>(xOffset),
            static_cast<jint>(yOffset),
            static_cast<jint>(xAdvance)
    };
    jintArray result = env->NewIntArray(5);
    if (result == nullptr) {
        return nullptr;
    }
    env->SetIntArrayRegion(result, 0, 5, values);
    return result;
}

jstring cStringToJavaString(JNIEnv* env, const char* text) {
    if (text == nullptr || text[0] == '\0') {
        return env->NewStringUTF("");
    }
    std::vector<jchar> chars;
    for (const unsigned char* p = reinterpret_cast<const unsigned char*>(text); *p != '\0' && chars.size() < 4096; ++p) {
        chars.push_back(static_cast<jchar>(*p));
    }
    return env->NewString(chars.data(), static_cast<jsize>(chars.size()));
}

jstring utf16BeToJavaString(JNIEnv* env, const FT_Byte* bytes, const FT_UInt byteLength) {
    if (bytes == nullptr || byteLength < 2) {
        return env->NewStringUTF("");
    }
    const FT_UInt clampedBytes = std::min<FT_UInt>(byteLength, 65534u);
    const jsize charCount = static_cast<jsize>(clampedBytes / 2);
    std::vector<jchar> chars(static_cast<size_t>(charCount));
    for (jsize i = 0; i < charCount; i++) {
        const size_t offset = static_cast<size_t>(i) * 2;
        chars[static_cast<size_t>(i)] = static_cast<jchar>(
                (static_cast<unsigned int>(bytes[offset]) << 8)
                | static_cast<unsigned int>(bytes[offset + 1]));
    }
    return env->NewString(chars.data(), charCount);
}

int sfntLanguageScore(const FT_SfntName& name, const bool preferChinese) {
    if (name.platform_id == TT_PLATFORM_MICROSOFT
            && (name.encoding_id == TT_MS_ID_UNICODE_CS || name.encoding_id == TT_MS_ID_SYMBOL_CS)) {
        if (preferChinese) {
            if (name.language_id == TT_MS_LANGID_CHINESE_PRC) return 100;
            if (name.language_id == TT_MS_LANGID_CHINESE_TAIWAN
                    || name.language_id == TT_MS_LANGID_CHINESE_HONG_KONG
                    || name.language_id == TT_MS_LANGID_CHINESE_SINGAPORE) return 80;
            if (name.language_id == TT_MS_LANGID_ENGLISH_UNITED_STATES) return 40;
            return 10;
        }
        if (name.language_id == TT_MS_LANGID_ENGLISH_UNITED_STATES) return 100;
        if (name.language_id == TT_MS_LANGID_ENGLISH_UNITED_KINGDOM) return 90;
        return 10;
    }
    if (name.platform_id == TT_PLATFORM_APPLE_UNICODE) {
        return preferChinese ? 5 : 20;
    }
    return -1;
}

jstring readSfntNameByIds(JNIEnv* env,
                          FT_Face face,
                          const FT_UInt primaryNameId,
                          const FT_UInt fallbackNameId,
                          const bool preferChinese,
                          const char* fallbackCString) {
    const FT_UInt count = FT_Get_Sfnt_Name_Count(face);
    int bestPriority = -1;
    FT_SfntName best{};
    for (FT_UInt i = 0; i < count; i++) {
        FT_SfntName entry{};
        if (FT_Get_Sfnt_Name(face, i, &entry) != 0) {
            continue;
        }
        if (entry.name_id != primaryNameId && entry.name_id != fallbackNameId) {
            continue;
        }
        const int langScore = sfntLanguageScore(entry, preferChinese);
        if (langScore < 0 || entry.string == nullptr || entry.string_len < 2) {
            continue;
        }
        const int idBonus = (entry.name_id == primaryNameId && primaryNameId != fallbackNameId) ? 10 : 0;
        const int priority = langScore + idBonus;
        if (priority > bestPriority) {
            bestPriority = priority;
            best = entry;
        }
    }
    if (bestPriority >= 0) {
        return utf16BeToJavaString(env, best.string, best.string_len);
    }
    return cStringToJavaString(env, fallbackCString);
}

int readStaticWeightClass(FT_Face face) {
    if (face == nullptr) {
        return 400;
    }
    const auto* os2 = static_cast<const TT_OS2*>(FT_Get_Sfnt_Table(face, FT_SFNT_OS2));
    if (os2 != nullptr && os2->usWeightClass > 0) {
        return std::clamp<int>(static_cast<int>(os2->usWeightClass), 100, 1000);
    }
    return (face->style_flags & FT_STYLE_FLAG_BOLD) != 0 ? 700 : 400;
}

jobject buildFaceInfoObject(JNIEnv* env,
                            jclass infoClass,
                            jmethodID ctor,
                            const int faceIndex,
                            const int namedInstanceIndex,
                            jstring familyEn,
                            jstring familyLoc,
                            jstring styleEn,
                            jstring styleLoc,
                            jstring postScript,
                            const int weightClass,
                            const bool variableFont,
                            const int minWeight,
                            const int maxWeight,
                            const bool hasCjk) {
    return env->NewObject(infoClass, ctor,
            static_cast<jint>(faceIndex),
            static_cast<jint>(namedInstanceIndex),
            familyEn,
            familyLoc,
            styleEn,
            styleLoc,
            postScript,
            static_cast<jint>(weightClass),
            variableFont ? JNI_TRUE : JNI_FALSE,
            static_cast<jint>(minWeight),
            static_cast<jint>(maxWeight),
            hasCjk ? JNI_TRUE : JNI_FALSE);
}

jobjectArray inspectFontFaces(JNIEnv* env, const std::filesystem::path& path) {
    if (path.empty()) {
        return nullptr;
    }
    FT_Library library = nullptr;
    if (FT_Init_FreeType(&library) != 0 || library == nullptr) {
        return nullptr;
    }
    struct LibraryGuard {
        FT_Library lib;
        ~LibraryGuard() {
            if (lib) FT_Done_FreeType(lib);
        }
    } libGuard{library};

    MappedFontFile mapped;
    FT_Face firstFace = nullptr;
    if (!openFaceAt(path, 0, library, mapped, firstFace) || firstFace == nullptr) {
        return nullptr;
    }

    const FT_Long totalFaces = std::clamp<FT_Long>(firstFace->num_faces, 1L, 64L);
    jclass infoClass = env->FindClass(NATIVE_FONT_FACE_INFO_CLASS);
    if (infoClass == nullptr) {
        FT_Done_Face(firstFace);
        return nullptr;
    }
    jmethodID ctor = env->GetMethodID(
            infoClass,
            "<init>",
            "(IILjava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;IZIIZ)V");
    if (ctor == nullptr) {
        FT_Done_Face(firstFace);
        env->DeleteLocalRef(infoClass);
        return nullptr;
    }

    std::vector<jobject> collected;
    collected.reserve(static_cast<size_t>(totalFaces) * 2u);

    auto cleanupAndReturnNull = [&](FT_Face activeFace, FT_MM_Var* activeMmVar,
                                    jstring s1, jstring s2, jstring s3) -> jobjectArray {
        if (activeMmVar != nullptr) {
            FT_Done_MM_Var(library, activeMmVar);
        }
        if (activeFace != nullptr) {
            FT_Done_Face(activeFace);
        }
        if (firstFace != nullptr) {
            FT_Done_Face(firstFace);
            firstFace = nullptr;
        }
        if (s1 != nullptr) env->DeleteLocalRef(s1);
        if (s2 != nullptr) env->DeleteLocalRef(s2);
        if (s3 != nullptr) env->DeleteLocalRef(s3);
        for (jobject item : collected) {
            env->DeleteLocalRef(item);
        }
        env->DeleteLocalRef(infoClass);
        return nullptr;
    };

    for (FT_Long index = 0; index < totalFaces; index++) {
        FT_Face face = nullptr;
        if (index == 0) {
            face = firstFace;
            firstFace = nullptr;
        } else if (!openFaceAt(path, index, library, mapped, face) || face == nullptr) {
            continue;
        }

        if (env->EnsureLocalCapacity(static_cast<jint>(collected.size()) + 64) != 0) {
            return cleanupAndReturnNull(face, nullptr, nullptr, nullptr, nullptr);
        }

        FT_Select_Charmap(face, FT_ENCODING_UNICODE);
        const bool hasCjk = FT_Get_Char_Index(face, 0x4E2Du) != 0
                && FT_Get_Char_Index(face, 0x661Fu) != 0;
        const int baseWeight = readStaticWeightClass(face);

        jstring familyEn = readSfntNameByIds(env, face, TT_NAME_ID_TYPOGRAPHIC_FAMILY,
                TT_NAME_ID_FONT_FAMILY, false, face->family_name);
        if (env->ExceptionCheck()) {
            return cleanupAndReturnNull(face, nullptr, familyEn, nullptr, nullptr);
        }
        jstring familyLoc = readSfntNameByIds(env, face, TT_NAME_ID_TYPOGRAPHIC_FAMILY,
                TT_NAME_ID_FONT_FAMILY, true, face->family_name);
        if (env->ExceptionCheck()) {
            return cleanupAndReturnNull(face, nullptr, familyEn, familyLoc, nullptr);
        }
        jstring postScript = cStringToJavaString(env, FT_Get_Postscript_Name(face));
        if (env->ExceptionCheck()) {
            return cleanupAndReturnNull(face, nullptr, familyEn, familyLoc, postScript);
        }

        bool hasWghtAxis = false;
        int minWeight = 0;
        int maxWeight = 0;
        int defWeight = baseWeight;
        int wghtAxisIdx = -1;
        FT_MM_Var* mmVar = nullptr;

        if (FT_HAS_MULTIPLE_MASTERS(face) && FT_Get_MM_Var(face, &mmVar) == 0 && mmVar != nullptr) {
            for (FT_UInt a = 0; a < mmVar->num_axis; a++) {
                if (mmVar->axis[a].tag == TAG_WGHT) {
                    wghtAxisIdx = static_cast<int>(a);
                    hasWghtAxis = true;
                    minWeight = std::clamp<int>(static_cast<int>(std::lround(mmVar->axis[a].minimum / 65536.0)), 100, 1000);
                    maxWeight = std::clamp<int>(static_cast<int>(std::lround(mmVar->axis[a].maximum / 65536.0)), minWeight, 1000);
                    defWeight = std::clamp<int>(static_cast<int>(std::lround(mmVar->axis[a].def / 65536.0)), minWeight, maxWeight);
                    break;
                }
            }
        }

        // 始终保留 namedInstanceIndex=0 基准条目，确保可变字体默认轴与静态字体均可直接解析。
        jstring baseStyleEn = readSfntNameByIds(env, face, TT_NAME_ID_TYPOGRAPHIC_SUBFAMILY,
                TT_NAME_ID_FONT_SUBFAMILY, false, face->style_name);
        if (env->ExceptionCheck()) {
            if (baseStyleEn) env->DeleteLocalRef(baseStyleEn);
            return cleanupAndReturnNull(face, mmVar, familyEn, familyLoc, postScript);
        }
        jstring baseStyleLoc = readSfntNameByIds(env, face, TT_NAME_ID_TYPOGRAPHIC_SUBFAMILY,
                TT_NAME_ID_FONT_SUBFAMILY, true, face->style_name);
        if (env->ExceptionCheck()) {
            if (baseStyleEn) env->DeleteLocalRef(baseStyleEn);
            if (baseStyleLoc) env->DeleteLocalRef(baseStyleLoc);
            return cleanupAndReturnNull(face, mmVar, familyEn, familyLoc, postScript);
        }
        jobject baseItem = buildFaceInfoObject(env, infoClass, ctor,
                static_cast<int>(index),
                0,
                familyEn, familyLoc, baseStyleEn, baseStyleLoc, postScript,
                hasWghtAxis ? defWeight : baseWeight,
                hasWghtAxis, minWeight, maxWeight, hasCjk);
        if (baseStyleEn) env->DeleteLocalRef(baseStyleEn);
        if (baseStyleLoc) env->DeleteLocalRef(baseStyleLoc);
        if (env->ExceptionCheck()) {
            if (baseItem) env->DeleteLocalRef(baseItem);
            return cleanupAndReturnNull(face, mmVar, familyEn, familyLoc, postScript);
        }
        if (baseItem != nullptr) {
            collected.push_back(baseItem);
        }

        if (mmVar != nullptr) {
            const FT_UInt namedCount = std::min<FT_UInt>(mmVar->num_namedstyles, 24u);
            if (namedCount > 0) {
                if (env->EnsureLocalCapacity(static_cast<jint>(collected.size() + namedCount + 32)) != 0) {
                    return cleanupAndReturnNull(face, mmVar, familyEn, familyLoc, postScript);
                }
                for (FT_UInt n = 0; n < namedCount; n++) {
                    const FT_Var_Named_Style& ns = mmVar->namedstyle[n];
                    const int instWeight = (wghtAxisIdx >= 0 && ns.coords != nullptr)
                            ? std::clamp<int>(static_cast<int>(std::lround(ns.coords[wghtAxisIdx] / 65536.0)), 100, 1000)
                            : defWeight;
                    jstring instStyleEn = readSfntNameByIds(env, face, ns.strid, ns.strid, false, face->style_name);
                    if (env->ExceptionCheck()) {
                        if (instStyleEn) env->DeleteLocalRef(instStyleEn);
                        return cleanupAndReturnNull(face, mmVar, familyEn, familyLoc, postScript);
                    }
                    jstring instStyleLoc = readSfntNameByIds(env, face, ns.strid, ns.strid, true, face->style_name);
                    if (env->ExceptionCheck()) {
                        if (instStyleEn) env->DeleteLocalRef(instStyleEn);
                        if (instStyleLoc) env->DeleteLocalRef(instStyleLoc);
                        return cleanupAndReturnNull(face, mmVar, familyEn, familyLoc, postScript);
                    }
                    jstring instPs = ns.psid != 0xFFFFu && ns.psid != 0u
                            ? readSfntNameByIds(env, face, ns.psid, ns.psid, false, FT_Get_Postscript_Name(face))
                            : postScript;
                    if (env->ExceptionCheck()) {
                        if (instStyleEn) env->DeleteLocalRef(instStyleEn);
                        if (instStyleLoc) env->DeleteLocalRef(instStyleLoc);
                        if (instPs && instPs != postScript) env->DeleteLocalRef(instPs);
                        return cleanupAndReturnNull(face, mmVar, familyEn, familyLoc, postScript);
                    }
                    jobject item = buildFaceInfoObject(env, infoClass, ctor,
                            static_cast<int>(index),
                            static_cast<int>(n + 1),
                            familyEn, familyLoc, instStyleEn, instStyleLoc, instPs,
                            instWeight, hasWghtAxis, minWeight, maxWeight, hasCjk);
                    if (instStyleEn) env->DeleteLocalRef(instStyleEn);
                    if (instStyleLoc) env->DeleteLocalRef(instStyleLoc);
                    if (instPs && instPs != postScript) env->DeleteLocalRef(instPs);
                    if (env->ExceptionCheck()) {
                        if (item) env->DeleteLocalRef(item);
                        return cleanupAndReturnNull(face, mmVar, familyEn, familyLoc, postScript);
                    }
                    if (item != nullptr) {
                        collected.push_back(item);
                    }
                }
            }
            FT_Done_MM_Var(library, mmVar);
        }

        FT_Done_Face(face);
        if (familyEn) env->DeleteLocalRef(familyEn);
        if (familyLoc) env->DeleteLocalRef(familyLoc);
        if (postScript) env->DeleteLocalRef(postScript);
    }
    if (firstFace) {
        FT_Done_Face(firstFace);
    }

    jobjectArray result = env->NewObjectArray(static_cast<jsize>(collected.size()), infoClass, nullptr);
    env->DeleteLocalRef(infoClass);
    if (result == nullptr) {
        for (jobject item : collected) {
            env->DeleteLocalRef(item);
        }
        return nullptr;
    }
    for (size_t i = 0; i < collected.size(); i++) {
        env->SetObjectArrayElement(result, static_cast<jsize>(i), collected[i]);
        env->DeleteLocalRef(collected[i]);
    }
    return result;
}
#endif

}

extern "C" JNIEXPORT jint JNICALL
Java_github_kasuminova_ssoptimizer_common_runtime_NativeRuntime_nativeFontAbiVersion(JNIEnv*, jclass) {
    return static_cast<jint>(github_kasuminova_ssoptimizer_common_runtime_NativeRuntime_NATIVE_ABI_VERSION);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_github_kasuminova_ssoptimizer_common_font_NativeFontRasterizer_nativeIsAvailable(JNIEnv* env, jclass clazz) {
    (void) env;
    (void) clazz;
#if SSOPTIMIZER_NATIVE_FREETYPE_AVAILABLE
    FT_Library library = nullptr;
    const FT_Error status = FT_Init_FreeType(&library);
    if (status == 0 && library != nullptr) {
        FT_Done_FreeType(library);
        return JNI_TRUE;
    }
    return JNI_FALSE;
#else
    return JNI_FALSE;
#endif
}

extern "C" JNIEXPORT jlong JNICALL
Java_github_kasuminova_ssoptimizer_common_font_NativeFontRasterizer_nativeCreateFace(JNIEnv* env,
                                                                              jclass clazz,
                                                                              jstring fontPath,
                                                                              jint faceIndex,
                                                                              jint namedInstanceIndex,
                                                                              jint weightOverride,
                                                                              jfloat pixelSize,
                                                                              jint hintMode,
                                                                              jboolean forceAutoHint,
                                                                              jboolean antiAlias,
                                                                              jboolean embeddedBitmaps,
                                                                              jfloat gamma,
                                                                              jfloat emboldenPx) {
    (void) clazz;
#if SSOPTIMIZER_NATIVE_FREETYPE_AVAILABLE
    if (fontPath == nullptr) {
        return 0L;
    }

    try {
        const auto path = fontFilePath(env, fontPath);
        if (env->ExceptionCheck()) return 0L;
        auto handle = std::make_unique<NativeFaceHandle>();
        if (!initFace(path, faceIndex, namedInstanceIndex, weightOverride, pixelSize, hintMode,
                      forceAutoHint == JNI_TRUE, antiAlias == JNI_TRUE,
                      embeddedBitmaps == JNI_TRUE, gamma, emboldenPx, *handle)) return 0L;
        return static_cast<jlong>(reinterpret_cast<std::uintptr_t>(handle.release()));
    } catch (const std::exception& error) {
        std::fprintf(stderr, "[SSOptimizer] font: createFace failed: %s\n", error.what());
        return 0L;
    }
#else
    (void) env;
    (void) fontPath;
    (void) faceIndex;
    (void) namedInstanceIndex;
    (void) weightOverride;
    (void) pixelSize;
    (void) hintMode;
    (void) forceAutoHint;
    (void) antiAlias;
    (void) embeddedBitmaps;
    (void) gamma;
    (void) emboldenPx;
    return 0L;
#endif
}

extern "C" JNIEXPORT jobject JNICALL
Java_github_kasuminova_ssoptimizer_common_font_NativeFontRasterizer_nativeRasterizeGlyph(JNIEnv* env,
                                                                                  jclass clazz,
                                                                                  jlong faceHandle,
                                                                                  jint codePoint,
                                                                                  jint baseline) {
    (void) clazz;
#if SSOPTIMIZER_NATIVE_FREETYPE_AVAILABLE
    auto* handle = reinterpret_cast<NativeFaceHandle*>(static_cast<std::uintptr_t>(faceHandle));
    return rasterizeGlyph(env, handle, codePoint, baseline);
#else
    (void) env;
    (void) faceHandle;
    (void) codePoint;
    (void) baseline;
    return nullptr;
#endif
}

extern "C" JNIEXPORT jobject JNICALL
Java_github_kasuminova_ssoptimizer_common_font_NativeFontRasterizer_nativeRasterizeGlyphStroked(JNIEnv* env,
                                                                                         jclass clazz,
                                                                                         jlong faceHandle,
                                                                                         jint codePoint,
                                                                                         jint baseline,
                                                                                         jfloat strokeWidthPx) {
    (void) clazz;
#if SSOPTIMIZER_NATIVE_FREETYPE_AVAILABLE
    auto* handle = reinterpret_cast<NativeFaceHandle*>(static_cast<std::uintptr_t>(faceHandle));
    return rasterizeGlyphStroked(env, handle, codePoint, baseline, strokeWidthPx);
#else
    (void) env;
    (void) faceHandle;
    (void) codePoint;
    (void) baseline;
    (void) strokeWidthPx;
    return nullptr;
#endif
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_github_kasuminova_ssoptimizer_common_font_NativeFontRasterizer_nativeRasterizeGlyphs(JNIEnv* env,
                                                                                   jclass clazz,
                                                                                   jlong faceHandle,
                                                                                   jintArray codePoints,
                                                                                   jint baseline,
                                                                                   jfloat strokeWidthPx) {
    (void) clazz;
#if SSOPTIMIZER_NATIVE_FREETYPE_AVAILABLE
    if (codePoints == nullptr) {
        return nullptr;
    }

    auto* handle = reinterpret_cast<NativeFaceHandle*>(static_cast<std::uintptr_t>(faceHandle));
    if (handle == nullptr || handle->face == nullptr) {
        return nullptr;
    }

    const jsize count = env->GetArrayLength(codePoints);
    jclass glyphClass = env->FindClass(NATIVE_GLYPH_BITMAP_CLASS);
    if (glyphClass == nullptr) {
        return nullptr;
    }
    jobjectArray result = env->NewObjectArray(count, glyphClass, nullptr);
    if (result == nullptr) {
        env->DeleteLocalRef(glyphClass);
        return nullptr;
    }

    jint* codePointElements = env->GetIntArrayElements(codePoints, nullptr);
    if (codePointElements == nullptr) {
        env->DeleteLocalRef(result);
        env->DeleteLocalRef(glyphClass);
        return nullptr;
    }

    const bool stroked = std::isfinite(strokeWidthPx) && strokeWidthPx > 0.0f;
    for (jsize i = 0; i < count; i++) {
        if (env->PushLocalFrame(16) != 0) {
            env->ReleaseIntArrayElements(codePoints, codePointElements, JNI_ABORT);
            env->DeleteLocalRef(glyphClass);
            return nullptr;
        }
        jobject bitmap = stroked
                ? rasterizeGlyphStroked(env, handle, codePointElements[i], baseline, strokeWidthPx)
                : rasterizeGlyph(env, handle, codePointElements[i], baseline);
        if (env->ExceptionCheck()) {
            env->PopLocalFrame(nullptr);
            env->ReleaseIntArrayElements(codePoints, codePointElements, JNI_ABORT);
            env->DeleteLocalRef(glyphClass);
            return nullptr;
        }
        if (bitmap != nullptr) {
            env->SetObjectArrayElement(result, i, bitmap);
        }
        env->PopLocalFrame(nullptr);
        if (env->ExceptionCheck()) {
            env->ReleaseIntArrayElements(codePoints, codePointElements, JNI_ABORT);
            env->DeleteLocalRef(glyphClass);
            return nullptr;
        }
    }

    env->ReleaseIntArrayElements(codePoints, codePointElements, JNI_ABORT);
    env->DeleteLocalRef(glyphClass);
    return result;
#else
    (void) env;
    (void) faceHandle;
    (void) codePoints;
    (void) baseline;
    (void) strokeWidthPx;
    return nullptr;
#endif
}

extern "C" JNIEXPORT jintArray JNICALL
Java_github_kasuminova_ssoptimizer_common_font_NativeFontRasterizer_nativeMeasureGlyph(JNIEnv* env,
                                                                                 jclass clazz,
                                                                                 jlong faceHandle,
                                                                                 jint codePoint,
                                                                                 jint baseline) {
    (void) clazz;
#if SSOPTIMIZER_NATIVE_FREETYPE_AVAILABLE
    auto* handle = reinterpret_cast<NativeFaceHandle*>(static_cast<std::uintptr_t>(faceHandle));
    return measureGlyph(env, handle, codePoint, baseline);
#else
    (void) env;
    (void) faceHandle;
    (void) codePoint;
    (void) baseline;
    return nullptr;
#endif
}

extern "C" JNIEXPORT jint JNICALL
Java_github_kasuminova_ssoptimizer_common_font_NativeFontRasterizer_nativeGetKerning(JNIEnv* env,
                                                                               jclass clazz,
                                                                               jlong faceHandle,
                                                                               jint leftCodePoint,
                                                                               jint rightCodePoint) {
    (void) env;
    (void) clazz;
#if SSOPTIMIZER_NATIVE_FREETYPE_AVAILABLE
    auto* handle = reinterpret_cast<NativeFaceHandle*>(static_cast<std::uintptr_t>(faceHandle));
    if (handle == nullptr || handle->face == nullptr || !FT_HAS_KERNING(handle->face)) {
        return 0;
    }
    const FT_UInt leftIdx = FT_Get_Char_Index(handle->face, static_cast<FT_ULong>(leftCodePoint));
    const FT_UInt rightIdx = FT_Get_Char_Index(handle->face, static_cast<FT_ULong>(rightCodePoint));
    if (leftIdx == 0 || rightIdx == 0) {
        return 0;
    }
    FT_Vector delta{};
    if (FT_Get_Kerning(handle->face, leftIdx, rightIdx, FT_KERNING_DEFAULT, &delta) != 0) {
        return 0;
    }
    return static_cast<jint>(rounded26_6(delta.x));
#else
    (void) faceHandle;
    (void) leftCodePoint;
    (void) rightCodePoint;
    return 0;
#endif
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_github_kasuminova_ssoptimizer_common_font_NativeFontRasterizer_nativeInspectFontFaces(JNIEnv* env,
                                                                                     jclass clazz,
                                                                                     jstring fontPath) {
    (void) clazz;
#if SSOPTIMIZER_NATIVE_FREETYPE_AVAILABLE
    if (fontPath == nullptr) {
        return nullptr;
    }
    try {
        const auto path = fontFilePath(env, fontPath);
        if (env->ExceptionCheck()) return nullptr;
        return inspectFontFaces(env, path);
    } catch (const std::exception& error) {
        std::fprintf(stderr, "[SSOptimizer] font: inspectFontFaces failed: %s\n", error.what());
        return nullptr;
    }
#else
    (void) env;
    (void) fontPath;
    return nullptr;
#endif
}

extern "C" JNIEXPORT jboolean JNICALL
Java_github_kasuminova_ssoptimizer_common_font_NativeFontRasterizer_nativeHasGlyph(JNIEnv* env,
                                                                             jclass clazz,
                                                                             jlong faceHandle,
                                                                             jint codePoint) {
    (void) env;
    (void) clazz;
#if SSOPTIMIZER_NATIVE_FREETYPE_AVAILABLE
    if (codePoint <= 0) {
        return JNI_FALSE;
    }
    auto* handle = reinterpret_cast<NativeFaceHandle*>(static_cast<std::uintptr_t>(faceHandle));
    if (handle == nullptr || handle->face == nullptr) {
        return JNI_FALSE;
    }
    return FT_Get_Char_Index(handle->face, static_cast<FT_ULong>(codePoint)) != 0 ? JNI_TRUE : JNI_FALSE;
#else
    (void) faceHandle;
    (void) codePoint;
    return JNI_FALSE;
#endif
}

extern "C" JNIEXPORT void JNICALL
Java_github_kasuminova_ssoptimizer_common_font_NativeFontRasterizer_nativeDestroyFace(JNIEnv* env,
                                                                               jclass clazz,
                                                                               jlong faceHandle) {
    (void) env;
    (void) clazz;
#if SSOPTIMIZER_NATIVE_FREETYPE_AVAILABLE
    auto* handle = reinterpret_cast<NativeFaceHandle*>(static_cast<std::uintptr_t>(faceHandle));
    delete handle;
#else
    (void) faceHandle;
#endif
}
