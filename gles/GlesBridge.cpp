// [CHOSEN, not recovered] OpenGL ES 3 bridge for OpenBF2's native Direct3D 9 device (Android port).
// Implements MetalBridge.h / DrawBridge.h (namespace bf2metal) over OpenGL ES 3.2; see
// docs/gles-backend.md. The device layer (Platform/Gfx/Metal/Device.cpp and its .inc files) is shared
// with the macOS client; shader text arrives as GLSL ES 3 (Effect/NativeMojo.cpp, gles/GlslPatch.inc).
//
// Conventions: every texture and render target is stored top row first (D3D9's addressing), so a
// sample at v = 0 reads the top row; the vertex patch negates y so drawing writes the same way, and
// present blits the back buffer to the window flipped. Viewports and scissors therefore take D3D's
// top-left y unchanged. D3D9's front faces are clockwise; after the y flip they are counter-clockwise.
// StateMapping.colorMask keeps the Metal bit order (red 8, green 4, blue 2, alpha 1): the device
// clears bit 1 for X8 targets (DeviceDraw.inc).
#include "MetalBridge.h"
#include "DrawBridge.h"
#include <SDL3/SDL.h>
#include <GLES3/gl32.h>
#include <algorithm>
#include <cmath>
#include <cerrno>
#include <cstdarg>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <atomic>
#include <deque>
#include <map>
#include <set>
#include <string>
#include <sys/stat.h>
#include <tuple>
#include <unordered_map>
#include <time.h>
#include <vector>

namespace bf2metal {

std::atomic<bool> g_appPaused{false};
static std::atomic<int> g_perfFpsX10{0};
static std::atomic<int> g_perfFrameMsX10{0};
static std::atomic<bool> g_perfReset{false};

[[noreturn]] void frontier(const char* method)
{
    std::fprintf(stderr, "[FRONTIER] %s reached: OpenGL ES operation is unimplemented\n", method);
    std::fflush(stderr);
    std::abort();
}
void mainThread(const char*) {}

static void glesLog(const char* fmt, ...) __attribute__((format(printf, 1, 2)));
static void glesLog(const char* fmt, ...)
{
    va_list a;
    va_start(a, fmt);
    std::fprintf(stderr, "[GLES] ");
    std::vfprintf(stderr, fmt, a);
    std::fputc('\n', stderr);
    va_end(a);
    std::fflush(stderr);
}
static bool traceGl()
{
    static const bool on = std::getenv("BF2_GLES_TRACE") != nullptr;
    return on;
}
static void glCheck(const char* where)
{
    if (!traceGl()) return;
    for (GLenum e = glGetError(); e != GL_NO_ERROR; e = glGetError()) glesLog("GL error 0x%04x after %s", unsigned(e), where);
}
// Errors the driver raised since the last check, in the log without BF2_GLES_TRACE: a phone's log is
// often the only report (out of memory on a texture shows as a missing texture). At most 64 lines.
static void glReport(const char* where)
{
    static unsigned reported = 0;
    for (GLenum e = glGetError(); e != GL_NO_ERROR; e = glGetError())
        if (reported < 64) {
            ++reported;
            glesLog("GL error 0x%04x (%s) after %s%s", unsigned(e), e == GL_OUT_OF_MEMORY ? "out of memory" : e == GL_INVALID_OPERATION ? "invalid operation"
                    : e == GL_INVALID_VALUE ? "invalid value" : e == GL_INVALID_ENUM ? "invalid enum" : "other", where,
                    reported == 64 ? " (no more GL errors are logged)" : "");
        }
}

// ------------------------------------------------------------------------------------------ formats
static constexpr unsigned fourCC(char a, char b, char c, char d)
{
    return unsigned(a) | (unsigned(b) << 8) | (unsigned(c) << 16) | (unsigned(d) << 24);
}
static constexpr unsigned kDXT1 = fourCC('D', 'X', 'T', '1'), kDXT3 = fourCC('D', 'X', 'T', '3'), kDXT5 = fourCC('D', 'X', 'T', '5');

unsigned formatBlock(unsigned f) { return f == kDXT1 || f == kDXT3 || f == kDXT5 ? 4 : 1; }
unsigned formatBytes(unsigned f)
{
    switch (f) {
    case 20: return 3;
    case 21: case 22: case 31: case 32: case 33: case 34: case 35: case 75: case 112: case 114: return 4;
    case 23: case 24: case 25: case 26: case 30: case 51: case 80: case 81: case 111: return 2;
    case 28: case 50: return 1;
    case 36: case 113: case 115: return 8;
    case 116: return 16;
    default:
        if (f == kDXT1) return 8;
        if (f == kDXT3 || f == kDXT5) return 16;
        return 0;
    }
}
bool formatSupported(unsigned f) { return formatBytes(f) != 0; }
bool formatRenderable(unsigned f) { return formatSupported(f) && formatBlock(f) == 1; }

// How a D3D format is stored in OpenGL ES. Formats without a direct OpenGL ES twin (16-bit packed,
// luminance, alpha-only, 16-bit unorm, DXT) are converted on the CPU to RGBA8 or RGBA16F, full RGBA.
struct GlFormat {
    GLenum internal = GL_RGBA8, format = GL_RGBA, type = GL_UNSIGNED_BYTE;
    unsigned bytes = 4; // per pixel of the GL upload
    enum Kind { RGBA8, Float, Half, Depth, Packed1010102 } kind = RGBA8;
    bool depth = false, stencil = false;
    GLint swizzle[4] = {GL_RED, GL_GREEN, GL_BLUE, GL_ALPHA};
};
static GlFormat glFormat(unsigned f)
{
    GlFormat g;
    // DXT1 is kept as RGB5_A1, half of RGBA8: its colours are 5:6:5 and its alpha one bit anyway. Phone
    // memory does not hold a level's textures unpacked to RGBA8.
    if (f == kDXT1) { g.internal = GL_RGB5_A1; g.type = GL_UNSIGNED_SHORT_5_5_5_1; g.bytes = 2; return g; }
    switch (f) {
    case 31: g.internal = GL_RGB10_A2; g.type = GL_UNSIGNED_INT_2_10_10_10_REV; g.kind = GlFormat::Packed1010102; break;
    case 34: case 36: case 81: case 113:
        g.internal = GL_RGBA16F; g.type = GL_HALF_FLOAT; g.bytes = 8; g.kind = GlFormat::Half; break;
    // D3D9 reads the channels an R/RG float format lacks as 1.
    case 111: g.internal = GL_R16F; g.format = GL_RED; g.type = GL_HALF_FLOAT; g.bytes = 2; g.kind = GlFormat::Half;
        g.swizzle[1] = g.swizzle[2] = GL_ONE; break;
    case 112: g.internal = GL_RG16F; g.format = GL_RG; g.type = GL_HALF_FLOAT; g.bytes = 4; g.kind = GlFormat::Half;
        g.swizzle[2] = GL_ONE; break;
    case 114: g.internal = GL_R32F; g.format = GL_RED; g.type = GL_FLOAT; g.bytes = 4; g.kind = GlFormat::Float;
        g.swizzle[1] = g.swizzle[2] = GL_ONE; break;
    case 115: g.internal = GL_RG32F; g.format = GL_RG; g.type = GL_FLOAT; g.bytes = 8; g.kind = GlFormat::Float;
        g.swizzle[2] = GL_ONE; break;
    case 116: g.internal = GL_RGBA32F; g.type = GL_FLOAT; g.bytes = 16; g.kind = GlFormat::Float; break;
    case 75: g.internal = GL_DEPTH24_STENCIL8; g.format = GL_DEPTH_STENCIL; g.type = GL_UNSIGNED_INT_24_8;
        g.depth = g.stencil = true; g.kind = GlFormat::Depth; break;
    case 80: g.internal = GL_DEPTH_COMPONENT16; g.format = GL_DEPTH_COMPONENT; g.type = GL_UNSIGNED_SHORT; g.bytes = 2;
        g.depth = true; g.kind = GlFormat::Depth; break;
    default: break;
    }
    return g;
}

static std::uint16_t toHalf(float v)
{
    std::uint32_t x;
    std::memcpy(&x, &v, 4);
    const std::uint32_t sign = (x >> 16) & 0x8000u;
    const int e = int((x >> 23) & 0xff);
    std::uint32_t mant = x & 0x7fffffu;
    if (e == 0xff) return std::uint16_t(sign | 0x7c00u | (mant ? 0x200u : 0));
    const int exp = e - 127 + 15;
    if (exp <= 0) {
        if (exp < -10) return std::uint16_t(sign);
        mant |= 0x800000u;
        const int shift = 14 - exp;
        return std::uint16_t(sign | ((mant + (1u << (shift - 1))) >> shift));
    }
    if (exp >= 31) return std::uint16_t(sign | 0x7c00u);
    std::uint32_t h = sign | (std::uint32_t(exp) << 10) | (mant >> 13);
    if (mant & 0x1000u) ++h;
    return std::uint16_t(h);
}
static float fromHalf(std::uint16_t h)
{
    const std::uint32_t sign = std::uint32_t(h & 0x8000u) << 16;
    std::uint32_t exp = (h >> 10) & 0x1f, mant = h & 0x3ffu, x;
    if (exp == 0) {
        if (!mant) x = sign;
        else {
            exp = 127 - 15 + 1;
            while (!(mant & 0x400u)) { mant <<= 1; --exp; }
            mant &= 0x3ffu;
            x = sign | (exp << 23) | (mant << 13);
        }
    } else if (exp == 31) x = sign | 0x7f800000u | (mant << 13);
    else x = sign | ((exp - 15 + 127) << 23) | (mant << 13);
    float v;
    std::memcpy(&v, &x, 4);
    return v;
}

// One D3D-packed pixel <-> RGBA.
static unsigned expand(unsigned v, unsigned max) { return (v * 255 + max / 2) / max; }
static void decodeD3D(unsigned f, const unsigned char* d, double* c)
{
    c[0] = c[1] = c[2] = 0; c[3] = 1;
    std::uint32_t v = 0;
    std::memcpy(&v, d, std::min(4u, formatBytes(f)));
    switch (f) {
    case 20: c[0] = d[2] / 255.0; c[1] = d[1] / 255.0; c[2] = d[0] / 255.0; break;
    case 21: case 22: c[0] = d[2] / 255.0; c[1] = d[1] / 255.0; c[2] = d[0] / 255.0; c[3] = f == 22 ? 1.0 : d[3] / 255.0; break;
    case 32: case 33: c[0] = d[0] / 255.0; c[1] = d[1] / 255.0; c[2] = d[2] / 255.0; c[3] = f == 33 ? 1.0 : d[3] / 255.0; break;
    case 23: c[0] = expand((v >> 11) & 31, 31) / 255.0; c[1] = expand((v >> 5) & 63, 63) / 255.0; c[2] = expand(v & 31, 31) / 255.0; break;
    case 24: case 25:
        c[0] = expand((v >> 10) & 31, 31) / 255.0; c[1] = expand((v >> 5) & 31, 31) / 255.0; c[2] = expand(v & 31, 31) / 255.0;
        c[3] = f == 24 ? 1.0 : ((v & 0x8000u) ? 1.0 : 0.0); break;
    case 26: case 30:
        c[0] = expand((v >> 8) & 15, 15) / 255.0; c[1] = expand((v >> 4) & 15, 15) / 255.0; c[2] = expand(v & 15, 15) / 255.0;
        c[3] = f == 30 ? 1.0 : expand(v >> 12, 15) / 255.0; break;
    case 28: c[0] = c[1] = c[2] = 0.0; c[3] = d[0] / 255.0; break;
    case 50: c[0] = c[1] = c[2] = d[0] / 255.0; break;
    case 51: c[0] = c[1] = c[2] = d[0] / 255.0; c[3] = d[1] / 255.0; break;
    case 31: c[0] = (v & 1023) / 1023.0; c[1] = ((v >> 10) & 1023) / 1023.0; c[2] = ((v >> 20) & 1023) / 1023.0; c[3] = (v >> 30) / 3.0; break;
    case 35: c[2] = (v & 1023) / 1023.0; c[1] = ((v >> 10) & 1023) / 1023.0; c[0] = ((v >> 20) & 1023) / 1023.0; c[3] = (v >> 30) / 3.0; break;
    case 34: { std::uint16_t s[2]; std::memcpy(s, d, 4); c[0] = s[0] / 65535.0; c[1] = s[1] / 65535.0; c[2] = 1; break; }
    case 36: { std::uint16_t s[4]; std::memcpy(s, d, 8); for (int i = 0; i < 4; ++i) c[i] = s[i] / 65535.0; break; }
    case 81: { std::uint16_t s; std::memcpy(&s, d, 2); c[0] = c[1] = c[2] = s / 65535.0; break; }
    case 111: case 112: case 113: {
        const unsigned n = formatBytes(f) / 2;
        for (unsigned i = 0; i < n; ++i) { std::uint16_t h; std::memcpy(&h, d + 2 * i, 2); c[i] = fromHalf(h); }
        for (unsigned i = n; i < 3; ++i) c[i] = 1;
        break;
    }
    case 114: case 115: case 116: {
        const unsigned n = formatBytes(f) / 4;
        for (unsigned i = 0; i < n; ++i) { float x; std::memcpy(&x, d + 4 * i, 4); c[i] = x; }
        for (unsigned i = n; i < 3; ++i) c[i] = 1;
        break;
    }
    default: break;
    }
}
static unsigned unorm(double v, unsigned max) { return unsigned(std::max(0.0, std::min(1.0, v)) * max + 0.5); }
static void encodeD3D(unsigned f, unsigned char* d, const double* c)
{
    std::uint32_t v = 0;
    switch (f) {
    case 20: d[2] = std::uint8_t(unorm(c[0], 255)); d[1] = std::uint8_t(unorm(c[1], 255)); d[0] = std::uint8_t(unorm(c[2], 255)); return;
    case 21: case 22:
        d[2] = std::uint8_t(unorm(c[0], 255)); d[1] = std::uint8_t(unorm(c[1], 255)); d[0] = std::uint8_t(unorm(c[2], 255));
        d[3] = f == 22 ? 255 : std::uint8_t(unorm(c[3], 255)); return;
    case 32: case 33:
        d[0] = std::uint8_t(unorm(c[0], 255)); d[1] = std::uint8_t(unorm(c[1], 255)); d[2] = std::uint8_t(unorm(c[2], 255));
        d[3] = f == 33 ? 255 : std::uint8_t(unorm(c[3], 255)); return;
    case 23: v = (unorm(c[0], 31) << 11) | (unorm(c[1], 63) << 5) | unorm(c[2], 31); break;
    case 24: case 25: v = (unorm(c[0], 31) << 10) | (unorm(c[1], 31) << 5) | unorm(c[2], 31) | ((f == 24 || c[3] >= 0.5) ? 0x8000u : 0); break;
    case 26: case 30: v = (unorm(c[0], 15) << 8) | (unorm(c[1], 15) << 4) | unorm(c[2], 15) | ((f == 30 ? 15 : unorm(c[3], 15)) << 12); break;
    case 28: d[0] = std::uint8_t(unorm(c[3], 255)); return;
    case 50: d[0] = std::uint8_t(unorm(c[0], 255)); return;
    case 51: d[0] = std::uint8_t(unorm(c[0], 255)); d[1] = std::uint8_t(unorm(c[3], 255)); return;
    case 31: v = unorm(c[0], 1023) | (unorm(c[1], 1023) << 10) | (unorm(c[2], 1023) << 20) | (unorm(c[3], 3) << 30); break;
    case 35: v = unorm(c[2], 1023) | (unorm(c[1], 1023) << 10) | (unorm(c[0], 1023) << 20) | (unorm(c[3], 3) << 30); break;
    case 34: { std::uint16_t s[2] = {std::uint16_t(unorm(c[0], 65535)), std::uint16_t(unorm(c[1], 65535))}; std::memcpy(d, s, 4); return; }
    case 36: { std::uint16_t s[4]; for (int i = 0; i < 4; ++i) s[i] = std::uint16_t(unorm(c[i], 65535)); std::memcpy(d, s, 8); return; }
    case 81: { std::uint16_t s = std::uint16_t(unorm(c[0], 65535)); std::memcpy(d, &s, 2); return; }
    case 111: case 112: case 113:
        for (unsigned i = 0; i < formatBytes(f) / 2; ++i) { std::uint16_t h = toHalf(float(c[i])); std::memcpy(d + 2 * i, &h, 2); }
        return;
    case 114: case 115: case 116:
        for (unsigned i = 0; i < formatBytes(f) / 4; ++i) { float x = float(c[i]); std::memcpy(d + 4 * i, &x, 4); }
        return;
    default: return;
    }
    std::memcpy(d, &v, formatBytes(f));
}

// A D3D-packed row -> a GL upload row (glFormat(f) layout).
static void toGlRow(unsigned f, const GlFormat& g, const unsigned char* src, unsigned char* dst, unsigned width)
{
    const unsigned in = formatBytes(f);
    switch (f) {
    case 21: case 22:
        for (unsigned x = 0; x < width; ++x, src += 4, dst += 4) { dst[0] = src[2]; dst[1] = src[1]; dst[2] = src[0]; dst[3] = f == 22 ? 255 : src[3]; }
        return;
    case 32: case 33:
        for (unsigned x = 0; x < width; ++x, src += 4, dst += 4) { std::memcpy(dst, src, 4); if (f == 33) dst[3] = 255; }
        return;
    case 31: case 111: case 112: case 113: case 114: case 115: case 116:
        std::memcpy(dst, src, std::size_t(width) * in);
        return;
    default: break;
    }
    for (unsigned x = 0; x < width; ++x, src += in, dst += g.bytes) {
        double c[4];
        decodeD3D(f, src, c);
        if (g.kind == GlFormat::Half) for (int i = 0; i < 4; ++i) { std::uint16_t h = toHalf(float(c[i])); std::memcpy(dst + 2 * i, &h, 2); }
        else for (int i = 0; i < 4; ++i) dst[i] = std::uint8_t(unorm(c[i], 255));
    }
}
// A GL readback row (RGBA8, or RGBA float when `floats`) -> a D3D-packed row.
static void fromGlRow(unsigned f, bool floats, const unsigned char* src, unsigned char* dst, unsigned width)
{
    const unsigned out = formatBytes(f);
    for (unsigned x = 0; x < width; ++x, dst += out) {
        double c[4];
        if (floats) { float v[4]; std::memcpy(v, src + 16 * std::size_t(x), 16); for (int i = 0; i < 4; ++i) c[i] = v[i]; }
        else for (int i = 0; i < 4; ++i) c[i] = src[4 * std::size_t(x) + i] / 255.0;
        encodeD3D(f, dst, c);
    }
}

// DXT1/3/5 block -> 4x4 RGBA8 (the target GPU has no S3TC).
static void colorBlock(const unsigned char* b, unsigned char out[16][4], bool dxt1)
{
    const unsigned c0 = b[0] | (b[1] << 8), c1 = b[2] | (b[3] << 8);
    unsigned char p[4][4];
    auto rgb = [](unsigned c, unsigned char* o) {
        o[0] = std::uint8_t(expand((c >> 11) & 31, 31)); o[1] = std::uint8_t(expand((c >> 5) & 63, 63));
        o[2] = std::uint8_t(expand(c & 31, 31)); o[3] = 255;
    };
    rgb(c0, p[0]);
    rgb(c1, p[1]);
    if (!dxt1 || c0 > c1) {
        for (int i = 0; i < 3; ++i) {
            p[2][i] = std::uint8_t((2 * p[0][i] + p[1][i] + 1) / 3);
            p[3][i] = std::uint8_t((p[0][i] + 2 * p[1][i] + 1) / 3);
        }
        p[2][3] = p[3][3] = 255;
    } else {
        for (int i = 0; i < 3; ++i) { p[2][i] = std::uint8_t((p[0][i] + p[1][i]) / 2); p[3][i] = 0; }
        p[2][3] = 255; p[3][3] = 0;
    }
    const std::uint32_t bits = std::uint32_t(b[4]) | (std::uint32_t(b[5]) << 8) | (std::uint32_t(b[6]) << 16) | (std::uint32_t(b[7]) << 24);
    for (int i = 0; i < 16; ++i) std::memcpy(out[i], p[(bits >> (2 * i)) & 3], 4);
}
static void decodeBlock(unsigned f, const unsigned char* b, unsigned char out[16][4])
{
    if (f == kDXT1) { colorBlock(b, out, true); return; }
    colorBlock(b + 8, out, false);
    if (f == kDXT3) {
        for (int i = 0; i < 16; ++i) out[i][3] = std::uint8_t(((b[i / 2] >> (4 * (i & 1))) & 15) * 17);
        return;
    }
    unsigned a[8];
    a[0] = b[0]; a[1] = b[1];
    if (a[0] > a[1]) for (int i = 1; i < 7; ++i) a[i + 1] = ((7 - i) * a[0] + i * a[1] + 3) / 7;
    else { for (int i = 1; i < 5; ++i) a[i + 1] = ((5 - i) * a[0] + i * a[1] + 2) / 5; a[6] = 0; a[7] = 255; }
    std::uint64_t bits = 0;
    for (int i = 0; i < 6; ++i) bits |= std::uint64_t(b[2 + i]) << (8 * i);
    for (int i = 0; i < 16; ++i) out[i][3] = std::uint8_t(a[(bits >> (3 * i)) & 7]);
}
static void decodeBlocks(unsigned f, const unsigned char* src, unsigned pitch, unsigned width, unsigned height, std::vector<unsigned char>& rgba)
{
    rgba.assign(std::size_t(width) * height * 4, 0);
    const unsigned bw = (width + 3) / 4, bh = (height + 3) / 4, size = formatBytes(f);
    unsigned char px[16][4];
    auto* pixels = reinterpret_cast<std::uint32_t*>(rgba.data());
    for (unsigned by = 0; by < bh; ++by)
        for (unsigned bx = 0; bx < bw; ++bx) {
            decodeBlock(f, src + std::size_t(by) * pitch + std::size_t(bx) * size, px);
            for (unsigned y = 0; y < 4; ++y)
                for (unsigned x = 0; x < 4; ++x) {
                    const unsigned X = bx * 4 + x, Y = by * 4 + y;
                    if (X < width && Y < height) {
                        const unsigned char* source = px[y * 4 + x];
                        std::uint32_t pixel = 0;
                        auto* channels = reinterpret_cast<unsigned char*>(&pixel);
                        channels[0] = source[0]; channels[1] = source[1]; channels[2] = source[2]; channels[3] = source[3];
                        pixels[std::size_t(Y) * width + X] = pixel;
                    }
                }
        }
}

// Decoded RGBA8 texels -> RGB5_A1 (GL_UNSIGNED_SHORT_5_5_5_1), in place.
static void packRgb5a1(std::vector<unsigned char>& rgba, std::size_t texels)
{
    auto* packed = reinterpret_cast<std::uint16_t*>(rgba.data());
    for (std::size_t i = 0; i < texels; ++i) {
        const unsigned char* p = &rgba[i * 4];
        packed[i] = std::uint16_t(((p[0] >> 3) << 11) | ((p[1] >> 3) << 6) | ((p[2] >> 3) << 1) | (p[3] >> 7));
    }
}

// ------------------------------------------------------------------------------------------ memory
// What textures hold (GPU storage, and the DXT blocks kept for read locks), logged in 64 MB steps with
// the process's resident memory: a phone ends a game that outgrows its memory without a crash report.
static std::size_t gTextureBytes = 0, gBlockBytes = 0, gNoted = 0;
static void memoryNote()
{
    const std::size_t total = gTextureBytes + gBlockBytes, step = std::size_t(64) << 20;
    if (total + step < gNoted) gNoted = total;
    if (total < gNoted + step) return;
    gNoted = total;
    long rss = 0;
    if (FILE* status = std::fopen("/proc/self/status", "r")) {
        char line[128];
        while (std::fgets(line, sizeof line, status))
            if (std::sscanf(line, "VmRSS: %ld", &rss) == 1) break;
        std::fclose(status);
    }
    glesLog("memory: textures %zu MB + kept DXT blocks %zu MB, process resident %ld MB", gTextureBytes >> 20, gBlockBytes >> 20, rss >> 10);
}

// ------------------------------------------------------------------------------------------ objects
struct Adapter { std::string name = "OpenGL ES"; };
struct Texture {
    GLuint id = 0;
    GLenum target = GL_TEXTURE_2D;
    unsigned format = 0, width = 0, height = 0, depth = 1, levels = 1, kind = 0;
    GlFormat gl;
    std::size_t bytes = 0; // GPU storage, every level and face
    // DXT: the blocks as uploaded, by level and slice, so that read locks return them.
    std::map<std::pair<unsigned, unsigned>, std::vector<unsigned char>> blocks;
};
struct Buffer {
    std::vector<unsigned char> bytes;
    GLuint id = 0;
    std::size_t gpuAllocatedSize = 0, dirtyStart = 0, dirtyEnd = 0;
    bool pendingDiscard = false, hasDirtyRange = false;
};
struct VertexLayout { std::vector<VertexElement> elements; };
struct Program {
    ProgramDesc desc;
    GLuint shader = 0, noAlphaTestShader = 0;
    std::string error;
    unsigned floats = 0, ints = 0, bools = 0; // uniform array lengths (vec4, ivec4, bool)
};
struct Occlusion {
    Frame* frame = nullptr;
    std::vector<GLuint> queries;
    unsigned long issued = 0; // Frame::frames when the first query of this run began
};
struct Linked {
    GLuint program = 0;
    GLint vf = -1, vi = -1, vb = -1, pf = -1, pi = -1, pb = -1;
    GLint fixup = -1, bgra = -1, alpha = -1, factor = -1, fog = -1;
    std::vector<std::uint8_t> vsFloats, vsInts, vsBools, psFloats, psInts, psBools;
    float fixupValue[4] = {}, alphaValue[4] = {}, factorValue[4] = {}, fogValue[8] = {};
    GLint bgraValue = 0;
    bool vsFloatsKnown = false, vsIntsKnown = false, vsBoolsKnown = false;
    bool psFloatsKnown = false, psIntsKnown = false, psBoolsKnown = false;
    bool fixupKnown = false, alphaKnown = false, factorKnown = false, fogKnown = false, bgraKnown = false;
};
using FboKey = std::tuple<GLuint, unsigned, unsigned, GLuint, unsigned, unsigned>;
using ProgramKey = std::tuple<const Program*, const Program*, bool>;
struct SamplerKey {
    unsigned address[3], minFilter, magFilter, mipFilter, border;
    std::uint32_t minLodBits;
    bool mipmapped;
    bool operator==(const SamplerKey& other) const
    {
        return address[0] == other.address[0] && address[1] == other.address[1] && address[2] == other.address[2] &&
               minFilter == other.minFilter && magFilter == other.magFilter && mipFilter == other.mipFilter && border == other.border &&
               minLodBits == other.minLodBits && mipmapped == other.mipmapped;
    }
};
struct SamplerKeyHash {
    std::size_t operator()(const SamplerKey& key) const
    {
        std::size_t hash = key.minLodBits;
        auto combine = [&hash](std::size_t value) { hash ^= value + std::size_t(0x9e3779b9) + (hash << 6) + (hash >> 2); };
        for (unsigned value : key.address) combine(value);
        combine(key.minFilter); combine(key.magFilter); combine(key.mipFilter); combine(key.border); combine(key.mipmapped);
        return hash;
    }
};
static constexpr GLuint kUnknownTexture = ~GLuint(0);
static constexpr GLuint kUnknownBuffer = ~GLuint(0);
static void invalidateLinkedUniforms(Linked& linked)
{
    linked.vsFloatsKnown = linked.vsIntsKnown = linked.vsBoolsKnown = false;
    linked.psFloatsKnown = linked.psIntsKnown = linked.psBoolsKnown = false;
    linked.fixupKnown = linked.alphaKnown = linked.factorKnown = linked.fogKnown = linked.bgraKnown = false;
}
struct Frame {
    SDL_Window* window = nullptr;
    SDL_GLContext context = nullptr;
    unsigned width = 0, height = 0;
    bool vsync = true, depthBuffer = true;
    bool programBinaryCache = false;
    std::string programBinaryCacheDir;
    std::vector<GLenum> programBinaryFormats;
    Texture color, depthTex;
    GLuint vao = 0, readFbo = 0, scratchVbo[16] = {}, scratchIbo = 0, emptyFragment = 0;
    GLuint unbound[3] = {}; // 2D, cube, 3D
    std::map<FboKey, GLuint> fbos;
    std::map<ProgramKey, Linked> programs;
    std::set<Program*> shaderPrograms;
    std::unordered_map<SamplerKey, GLuint, SamplerKeyHash> samplers;
    std::vector<GLuint> freeQueries;
    FboKey lastFboKey = {};
    bool lastFboKeyKnown = false;
    GLuint currentFbo = 0;
    bool currentFboKnown = false;
    GLuint samplerBindings[32] = {};
    SamplerKey samplerKeyBindings[32] = {};
    bool samplerKeyKnown[32] = {};
    GLuint arrayBufferBinding = kUnknownBuffer, elementBufferBinding = kUnknownBuffer;
    GLint viewport[4] = {};
    GLfloat depthRange[2] = {};
    bool viewportKnown = false, depthRangeKnown = false;
    std::uint16_t enabledAttribsMask = 0;
    bool enabledAttribsKnown = false;
    ProgramKey recentProgramKey = {};
    Linked* recentProgram = nullptr;
    Occlusion* counting = nullptr;
    unsigned long frames = 0;
    GLuint currentProgram = 0;
    bool programKnown = false;
    bool vaoKnown = false;
    bool cullKnown = false, cullEnabled = false, cullFaceKnown = false;
    GLenum cullFace = 0;
    bool stencilEnableKnown = false, stencilEnabled = false;
    bool stencilFrontFuncKnown = false, stencilBackFuncKnown = false;
    bool stencilFrontOpKnown = false, stencilBackOpKnown = false, stencilMaskKnown = false;
    GLenum stencilFrontFunc = 0, stencilBackFunc = 0;
    GLint stencilFrontRef = 0, stencilBackRef = 0;
    GLuint stencilFrontReadMask = 0, stencilBackReadMask = 0, stencilWriteMask = 0;
    GLenum stencilFrontFail = 0, stencilFrontDepthFail = 0, stencilFrontPass = 0;
    GLenum stencilBackFail = 0, stencilBackDepthFail = 0, stencilBackPass = 0;
    bool colorMaskKnown = false;
    GLboolean colorMask[4] = {};
    bool scissorEnableKnown = false, scissorEnabled = false, scissorRectKnown = false;
    GLint scissorRect[4] = {};
    bool polygonOffsetEnableKnown = false, polygonOffsetEnabled = false, polygonOffsetValuesKnown = false;
    GLfloat polygonOffsetFactor = 0, polygonOffsetUnits = 0;
    GLenum activeTexture = 0;
    std::vector<GLuint> textureBindings = std::vector<GLuint>(32u * 3u, kUnknownTexture);
    bool blendKnown = false, blendEnabled = false, blendFuncKnown = false, blendEquationKnown = false, blendColorKnown = false;
    GLenum blendSrcRGB = 0, blendDstRGB = 0, blendSrcAlpha = 0, blendDstAlpha = 0;
    GLenum blendEquationRGB = 0, blendEquationAlpha = 0;
    GLfloat blendColor[4] = {};
    bool depthTestKnown = false, depthTestEnabled = false, depthFuncKnown = false, depthMaskKnown = false;
    GLenum depthFunction = 0;
    GLboolean depthMask = GL_FALSE;
    bool fpsSwapIntervalSet = false, frameDeadlineKnown = false;
    struct timespec frameDeadline = {};
    // event-query fences (submitFence), oldest first; ids at or below fenceDone have signalled
    std::deque<std::pair<std::uint64_t, GLsync>> fences;
    std::uint64_t fenceSerial = 0, fenceDone = 0;
};
static Frame* gFrame = nullptr; // the one device frame; textures and programs carry no frame pointer
static void invalidateFramebufferState(Frame* f)
{
    if (!f) return;
    f->currentFboKnown = false;
    f->lastFboKeyKnown = false;
}
static void bindFramebuffer(Frame* f, GLenum target, GLuint id)
{
    if (target == GL_FRAMEBUFFER && f && f->currentFboKnown && f->currentFbo == id) return;
    glBindFramebuffer(target, id);
    if (target == GL_FRAMEBUFFER && f) {
        f->currentFbo = id;
        f->currentFboKnown = true;
        f->lastFboKeyKnown = false;
    } else invalidateFramebufferState(f);
}
static void bindSampler(Frame* f, GLuint unit, GLuint id, const SamplerKey& key)
{
    if (f && unit < 32 && f->samplerBindings[unit] == id &&
        f->samplerKeyKnown[unit] && f->samplerKeyBindings[unit] == key) return;
    glBindSampler(unit, id);
    if (f && unit < 32) {
        f->samplerBindings[unit] = id;
        f->samplerKeyBindings[unit] = key;
        f->samplerKeyKnown[unit] = true;
    }
}
static void bindBuffer(Frame* f, GLenum target, GLuint id)
{
    GLuint* cached = f && target == GL_ARRAY_BUFFER ? &f->arrayBufferBinding :
                     f && target == GL_ELEMENT_ARRAY_BUFFER ? &f->elementBufferBinding : nullptr;
    if (cached && *cached == id) return;
    glBindBuffer(target, id);
    if (cached) *cached = id;
}
static void viewportState(Frame* f, GLint x, GLint y, GLsizei width, GLsizei height)
{
    if (f && f->viewportKnown && f->viewport[0] == x && f->viewport[1] == y
            && f->viewport[2] == width && f->viewport[3] == height) return;
    glViewport(x, y, width, height);
    if (f) {
        f->viewport[0] = x; f->viewport[1] = y; f->viewport[2] = width; f->viewport[3] = height;
        f->viewportKnown = true;
    }
}
static void depthRangeState(Frame* f, GLfloat nearValue, GLfloat farValue)
{
    if (f && f->depthRangeKnown && f->depthRange[0] == nearValue && f->depthRange[1] == farValue) return;
    glDepthRangef(nearValue, farValue);
    if (f) {
        f->depthRange[0] = nearValue; f->depthRange[1] = farValue;
        f->depthRangeKnown = true;
    }
}
static void vertexAttribEnabled(Frame* f, unsigned index, bool enabled)
{
    if (index >= 16) return;
    const std::uint16_t bit = std::uint16_t(1u << index);
    const bool wasEnabled = (f->enabledAttribsMask & bit) != 0;
    if (f->enabledAttribsKnown && wasEnabled == enabled) return;
    if (enabled) glEnableVertexAttribArray(index); else glDisableVertexAttribArray(index);
    if (enabled) f->enabledAttribsMask |= bit; else f->enabledAttribsMask &= std::uint16_t(~bit);
}
static void invalidateGlState(Frame* f)
{
    if (!f) return;
    invalidateFramebufferState(f);
    for (auto& program : f->programs) invalidateLinkedUniforms(program.second);
    std::fill(f->samplerBindings, f->samplerBindings + 32, kUnknownTexture);
    std::fill(f->samplerKeyKnown, f->samplerKeyKnown + 32, false);
    f->arrayBufferBinding = f->elementBufferBinding = kUnknownBuffer;
    f->viewportKnown = f->depthRangeKnown = false;
    f->enabledAttribsMask = 0;
    f->enabledAttribsKnown = false;
    f->programKnown = false;
    f->recentProgram = nullptr;
    f->vaoKnown = false;
    f->cullKnown = false;
    f->cullFaceKnown = false;
    f->stencilEnableKnown = f->stencilFrontFuncKnown = f->stencilBackFuncKnown = false;
    f->stencilFrontOpKnown = f->stencilBackOpKnown = f->stencilMaskKnown = false;
    f->colorMaskKnown = false;
    f->scissorEnableKnown = f->scissorRectKnown = false;
    f->polygonOffsetEnableKnown = f->polygonOffsetValuesKnown = false;
    f->activeTexture = 0;
    std::fill(f->textureBindings.begin(), f->textureBindings.end(), kUnknownTexture);
    f->blendKnown = f->blendFuncKnown = f->blendEquationKnown = f->blendColorKnown = false;
    f->depthTestKnown = f->depthFuncKnown = f->depthMaskKnown = false;
}
static void useProgram(Frame* f, GLuint program)
{
    if (f && f->programKnown && f->currentProgram == program) return;
    glUseProgram(program);
    if (f) { f->currentProgram = program; f->programKnown = true; }
}
static void activeTexture(Frame* f, GLenum unit)
{
    if (f && f->activeTexture == unit) return;
    glActiveTexture(unit);
    if (f) f->activeTexture = unit;
}
static unsigned textureTargetIndex(GLenum target)
{
    return target == GL_TEXTURE_2D ? 0u : target == GL_TEXTURE_CUBE_MAP ? 1u : target == GL_TEXTURE_3D ? 2u : 3u;
}
static void bindTexture(Frame* f, GLenum target, GLuint id)
{
    if (f && !f->activeTexture) activeTexture(f, GL_TEXTURE0);
    const unsigned targetIndex = textureTargetIndex(target);
    const std::size_t unit = f && f->activeTexture >= GL_TEXTURE0 ? std::size_t(f->activeTexture - GL_TEXTURE0) : 32u;
    const std::size_t at = unit * 3u + targetIndex;
    if (f && targetIndex < 3u && at < f->textureBindings.size() && f->textureBindings[at] == id) return;
    glBindTexture(target, id);
    if (f && targetIndex < 3u && at < f->textureBindings.size()) f->textureBindings[at] = id;
}
static void blendEnabled(Frame* f, bool enabled)
{
    if (f && f->blendKnown && f->blendEnabled == enabled) return;
    if (enabled) glEnable(GL_BLEND); else glDisable(GL_BLEND);
    if (f) { f->blendEnabled = enabled; f->blendKnown = true; }
}
static void blendFunction(Frame* f, GLenum srcRGB, GLenum dstRGB, GLenum srcAlpha, GLenum dstAlpha)
{
    if (f && f->blendFuncKnown && f->blendSrcRGB == srcRGB && f->blendDstRGB == dstRGB &&
        f->blendSrcAlpha == srcAlpha && f->blendDstAlpha == dstAlpha) return;
    glBlendFuncSeparate(srcRGB, dstRGB, srcAlpha, dstAlpha);
    if (f) {
        f->blendSrcRGB = srcRGB; f->blendDstRGB = dstRGB;
        f->blendSrcAlpha = srcAlpha; f->blendDstAlpha = dstAlpha; f->blendFuncKnown = true;
    }
}
static void blendEquation(Frame* f, GLenum rgb, GLenum alpha)
{
    if (f && f->blendEquationKnown && f->blendEquationRGB == rgb && f->blendEquationAlpha == alpha) return;
    glBlendEquationSeparate(rgb, alpha);
    if (f) { f->blendEquationRGB = rgb; f->blendEquationAlpha = alpha; f->blendEquationKnown = true; }
}
static void blendColor(Frame* f, const GLfloat color[4])
{
    if (f && f->blendColorKnown && std::equal(color, color + 4, f->blendColor)) return;
    glBlendColor(color[0], color[1], color[2], color[3]);
    if (f) { std::copy(color, color + 4, f->blendColor); f->blendColorKnown = true; }
}
static void depthTestEnabled(Frame* f, bool enabled)
{
    if (f && f->depthTestKnown && f->depthTestEnabled == enabled) return;
    if (enabled) glEnable(GL_DEPTH_TEST); else glDisable(GL_DEPTH_TEST);
    if (f) { f->depthTestEnabled = enabled; f->depthTestKnown = true; }
}
static void depthFunction(Frame* f, GLenum function)
{
    if (f && f->depthFuncKnown && f->depthFunction == function) return;
    glDepthFunc(function);
    if (f) { f->depthFunction = function; f->depthFuncKnown = true; }
}
static void depthWrite(Frame* f, GLboolean enabled)
{
    if (f && f->depthMaskKnown && f->depthMask == enabled) return;
    glDepthMask(enabled);
    if (f) { f->depthMask = enabled; f->depthMaskKnown = true; }
}
static void bindVertexArray(Frame* f)
{
    if (f && f->vaoKnown) return;
    glBindVertexArray(f ? f->vao : 0);
    if (f) {
        f->vaoKnown = true;
        f->arrayBufferBinding = f->elementBufferBinding = kUnknownBuffer;
    }
}
static void cullState(Frame* f, GLenum face)
{
    const bool enabled = face != 0;
    if (!f || !f->cullKnown || f->cullEnabled != enabled) {
        if (enabled) glEnable(GL_CULL_FACE); else glDisable(GL_CULL_FACE);
        if (f) { f->cullEnabled = enabled; f->cullKnown = true; }
    }
    if (enabled && (!f || !f->cullFaceKnown || f->cullFace != face)) {
        glCullFace(face);
        if (f) { f->cullFace = face; f->cullFaceKnown = true; }
    }
}
static void stencilEnabled(Frame* f, bool enabled)
{
    if (f && f->stencilEnableKnown && f->stencilEnabled == enabled) return;
    if (enabled) glEnable(GL_STENCIL_TEST); else glDisable(GL_STENCIL_TEST);
    if (f) { f->stencilEnabled = enabled; f->stencilEnableKnown = true; }
}
static void stencilFunction(Frame* f, GLenum face, GLenum function, GLint ref, GLuint readMask)
{
    const bool front = face == GL_FRONT;
    const bool known = f && (front ? f->stencilFrontFuncKnown : f->stencilBackFuncKnown);
    if (known &&
        (front ? f->stencilFrontFunc == function && f->stencilFrontRef == ref && f->stencilFrontReadMask == readMask
               : f->stencilBackFunc == function && f->stencilBackRef == ref && f->stencilBackReadMask == readMask)) return;
    glStencilFuncSeparate(face, function, ref, readMask);
    if (f) {
        if (front) { f->stencilFrontFunc = function; f->stencilFrontRef = ref; f->stencilFrontReadMask = readMask; f->stencilFrontFuncKnown = true; }
        else { f->stencilBackFunc = function; f->stencilBackRef = ref; f->stencilBackReadMask = readMask; f->stencilBackFuncKnown = true; }
    }
}
static void stencilOperation(Frame* f, GLenum face, GLenum fail, GLenum depthFail, GLenum pass)
{
    const bool front = face == GL_FRONT;
    if (f && (front ? f->stencilFrontOpKnown : f->stencilBackOpKnown) &&
        (front ? f->stencilFrontFail == fail && f->stencilFrontDepthFail == depthFail && f->stencilFrontPass == pass
               : f->stencilBackFail == fail && f->stencilBackDepthFail == depthFail && f->stencilBackPass == pass)) return;
    glStencilOpSeparate(face, fail, depthFail, pass);
    if (f) {
        if (front) { f->stencilFrontFail = fail; f->stencilFrontDepthFail = depthFail; f->stencilFrontPass = pass; }
        else { f->stencilBackFail = fail; f->stencilBackDepthFail = depthFail; f->stencilBackPass = pass; }
        if (front) f->stencilFrontOpKnown = true; else f->stencilBackOpKnown = true;
    }
}
static void stencilWriteMask(Frame* f, GLuint mask)
{
    if (f && f->stencilMaskKnown && f->stencilWriteMask == mask) return;
    glStencilMask(mask);
    if (f) { f->stencilWriteMask = mask; f->stencilMaskKnown = true; }
}
static void colorMask(Frame* f, GLboolean red, GLboolean green, GLboolean blue, GLboolean alpha)
{
    const GLboolean mask[] = {red, green, blue, alpha};
    if (f && f->colorMaskKnown && std::equal(mask, mask + 4, f->colorMask)) return;
    glColorMask(red, green, blue, alpha);
    if (f) { std::copy(mask, mask + 4, f->colorMask); f->colorMaskKnown = true; }
}
static void scissorEnabled(Frame* f, bool enabled)
{
    if (f && f->scissorEnableKnown && f->scissorEnabled == enabled) return;
    if (enabled) glEnable(GL_SCISSOR_TEST); else glDisable(GL_SCISSOR_TEST);
    if (f) { f->scissorEnabled = enabled; f->scissorEnableKnown = true; }
}
static void scissorRect(Frame* f, GLint x, GLint y, GLsizei width, GLsizei height)
{
    const GLint rect[] = {x, y, width, height};
    if (f && f->scissorRectKnown && std::equal(rect, rect + 4, f->scissorRect)) return;
    glScissor(x, y, width, height);
    if (f) { std::copy(rect, rect + 4, f->scissorRect); f->scissorRectKnown = true; }
}
static void polygonOffset(Frame* f, bool enabled, GLfloat factor = 0, GLfloat units = 0)
{
    if (!f || !f->polygonOffsetEnableKnown || f->polygonOffsetEnabled != enabled) {
        if (enabled) glEnable(GL_POLYGON_OFFSET_FILL); else glDisable(GL_POLYGON_OFFSET_FILL);
        if (f) { f->polygonOffsetEnabled = enabled; f->polygonOffsetEnableKnown = true; }
    }
    if (enabled && (!f || !f->polygonOffsetValuesKnown || f->polygonOffsetFactor != factor || f->polygonOffsetUnits != units)) {
        glPolygonOffset(factor, units);
        if (f) { f->polygonOffsetFactor = factor; f->polygonOffsetUnits = units; f->polygonOffsetValuesKnown = true; }
    }
}
static int maxFrameRate()
{
    static const int fps = [] {
        const char* value = std::getenv("OPENBF2_MAX_FPS");
        if (!value) return 30;
        char* end = nullptr;
        const long parsed = std::strtol(value, &end, 10);
        if (end == value || *end != '\0') return 30;
        return parsed == 0 || parsed == 30 || parsed == 45 || parsed == 60 ? int(parsed) : 30;
    }();
    return fps;
}

// ------------------------------------------------------------------------------------------ adapter
Adapter* createAdapter() { return new Adapter; }
void destroyAdapter(Adapter* a) { delete a; }
const char* adapterName(Adapter* a) { return a->name.c_str(); }
void adapterPciIds(Adapter*, unsigned& vendor, unsigned& device)
{
    // OpenGL ES exposes no PCI IDs. BF2 picks shader paths by vendor (ShaderManager: NVIDIA/ATI
    // defines): an unknown vendor selects terrainshader.fx's ps_1_4 assembly, which OpenBF2's
    // effect compiler does not implement. The ATI path is the one the DXVK client runs (AMD 0x1900).
    vendor = 0x1002;
    device = 0x1900;
}
bool supportsBC(Adapter*) { return true; } // unpacked on upload
bool supportsSamples(Adapter*, unsigned samples) { return samples <= 1; }

// ------------------------------------------------------------------------------------------ framebuffers
static void attach(GLenum point, const Texture* t, unsigned level, unsigned slice)
{
    if (!t) { glFramebufferTexture2D(GL_FRAMEBUFFER, point, GL_TEXTURE_2D, 0, 0); return; }
    if (t->target == GL_TEXTURE_CUBE_MAP) glFramebufferTexture2D(GL_FRAMEBUFFER, point, GL_TEXTURE_CUBE_MAP_POSITIVE_X + slice, t->id, GLint(level));
    else if (t->target == GL_TEXTURE_3D) glFramebufferTextureLayer(GL_FRAMEBUFFER, point, t->id, GLint(level), GLint(slice));
    else glFramebufferTexture2D(GL_FRAMEBUFFER, point, GL_TEXTURE_2D, t->id, GLint(level));
}
static GLuint framebuffer(Frame* f, const Texture* color, unsigned cl, unsigned cs, const Texture* depth, unsigned dl, unsigned ds)
{
    const FboKey key{color ? color->id : 0u, cl, cs, depth ? depth->id : 0u, dl, ds};
    if (f->lastFboKeyKnown && f->currentFboKnown && f->lastFboKey == key) return f->currentFbo;
    auto it = f->fbos.find(key);
    if (it != f->fbos.end()) {
        bindFramebuffer(f, GL_FRAMEBUFFER, it->second);
        f->lastFboKey = key;
        f->lastFboKeyKnown = true;
        return it->second;
    }
    GLuint fbo = 0;
    glGenFramebuffers(1, &fbo);
    bindFramebuffer(f, GL_FRAMEBUFFER, fbo);
    attach(GL_COLOR_ATTACHMENT0, color, cl, cs);
    if (depth) attach(depth->gl.stencil ? GL_DEPTH_STENCIL_ATTACHMENT : GL_DEPTH_ATTACHMENT, depth, dl, ds);
    const GLenum buffer = color ? GL_COLOR_ATTACHMENT0 : GL_NONE;
    glDrawBuffers(1, &buffer);
    glReadBuffer(buffer);
    const GLenum status = glCheckFramebufferStatus(GL_FRAMEBUFFER);
    if (status != GL_FRAMEBUFFER_COMPLETE)
        glesLog("framebuffer incomplete 0x%04x: colour format %u %ux%u kind %u levels %u (level %u slice %u), depth format %u %ux%u",
                unsigned(status), color ? color->format : 0u, color ? color->width : 0u, color ? color->height : 0u, color ? color->kind : 0u,
                color ? color->levels : 0u, cl, cs, depth ? depth->format : 0u, depth ? depth->width : 0u, depth ? depth->height : 0u);
    f->fbos[key] = fbo;
    f->lastFboKey = key;
    f->lastFboKeyKnown = true;
    return fbo;
}
// A deleted texture's name may be reused: framebuffers that named it are dropped.
static void forgetTexture(Frame* f, GLuint id)
{
    if (!f || !id) return;
    for (GLuint& bound : f->textureBindings) if (bound == id) bound = kUnknownTexture;
    invalidateFramebufferState(f);
    for (auto it = f->fbos.begin(); it != f->fbos.end();) {
        if (std::get<0>(it->first) == id || std::get<3>(it->first) == id) {
            glDeleteFramebuffers(1, &it->second);
            it = f->fbos.erase(it);
        } else ++it;
    }
}

// ------------------------------------------------------------------------------------------ textures
static void makeTexture(Texture& t)
{
    glReport("the calls before a texture's storage");
    glGenTextures(1, &t.id);
    bindTexture(gFrame, t.target, t.id);
    if (t.target == GL_TEXTURE_3D)
        glTexStorage3D(t.target, GLsizei(t.levels), t.gl.internal, GLsizei(t.width), GLsizei(t.height), GLsizei(t.depth));
    else glTexStorage2D(t.target, GLsizei(t.levels), t.gl.internal, GLsizei(t.width), GLsizei(t.height));
    glTexParameteri(t.target, GL_TEXTURE_SWIZZLE_R, t.gl.swizzle[0]);
    glTexParameteri(t.target, GL_TEXTURE_SWIZZLE_G, t.gl.swizzle[1]);
    glTexParameteri(t.target, GL_TEXTURE_SWIZZLE_B, t.gl.swizzle[2]);
    glTexParameteri(t.target, GL_TEXTURE_SWIZZLE_A, t.gl.swizzle[3]);
    glTexParameteri(t.target, GL_TEXTURE_MAX_LEVEL, GLint(t.levels) - 1);
    if (GLenum e = glGetError(); e != GL_NO_ERROR)
        glesLog("texture storage %ux%ux%u, %u levels, format %u: GL error 0x%04x%s (the texture stays empty)", t.width, t.height, t.depth,
                t.levels, t.format, unsigned(e), e == GL_OUT_OF_MEMORY ? " out of memory" : "");
}
// D3D9: a windowed back buffer of width or height 0 takes the window's client size.
static void windowSize(Frame* f)
{
    if (f->width && f->height) return;
    int w = 0, h = 0;
    SDL_GetWindowSizeInPixels(f->window, &w, &h);
    if (!f->width) f->width = unsigned(std::max(1, w));
    if (!f->height) f->height = unsigned(std::max(1, h));
}
static void backTargets(Frame* f)
{
    windowSize(f);
    for (Texture* t : {&f->color, &f->depthTex})
        if (t->id) { forgetTexture(f, t->id); glDeleteTextures(1, &t->id); t->id = 0; }
    const unsigned colorFormat = f->color.format ? f->color.format : 22;
    f->color = Texture{};
    f->color.format = colorFormat; f->color.gl = glFormat(colorFormat);
    f->color.width = f->width; f->color.height = f->height;
    makeTexture(f->color);
    f->depthTex = Texture{};
    if (f->depthBuffer) {
        f->depthTex.format = 75; f->depthTex.gl = glFormat(75);
        f->depthTex.width = f->width; f->depthTex.height = f->height;
        makeTexture(f->depthTex);
    }
}
Texture* createTexture(Frame*, unsigned w, unsigned h, unsigned d, unsigned levels, unsigned kind, unsigned f, unsigned, unsigned)
{
    if (!formatSupported(f) || !w || !h) return nullptr;
    auto* t = new Texture;
    t->format = f; t->gl = glFormat(f); t->width = w; t->height = h; t->depth = std::max(1u, d);
    t->levels = std::max(1u, levels); t->kind = kind;
    t->target = kind == 5 ? GL_TEXTURE_CUBE_MAP : kind == 4 ? GL_TEXTURE_3D : GL_TEXTURE_2D;
    makeTexture(*t);
    for (unsigned l = 0; l < t->levels; ++l)
        t->bytes += std::size_t(std::max(1u, w >> l)) * std::max(1u, h >> l) * (kind == 4 ? std::max(1u, t->depth >> l) : 1u) * t->gl.bytes;
    if (kind == 5) t->bytes *= 6;
    gTextureBytes += t->bytes;
    memoryNote();
    return t;
}
void destroyTexture(Texture* t)
{
    if (!t) return;
    gTextureBytes -= t->bytes;
    for (auto& b : t->blocks) gBlockBytes -= b.second.size();
    if (t->id) { forgetTexture(gFrame, t->id); glDeleteTextures(1, &t->id); }
    delete t;
}
Texture* defaultTarget(Frame* f, bool depth) { return depth ? (f->depthBuffer ? &f->depthTex : nullptr) : &f->color; }
void defaultColorFormat(Frame* f, unsigned format)
{
    if (f->color.format == format) return;
    f->color.format = format;
    backTargets(f);
}
static unsigned levelSize(unsigned v, unsigned level) { return std::max(1u, v >> level); }

// ------------------------------------------------------------------------------------------ frame
static GLuint unboundTexture(GLenum target)
{
    GLuint id = 0;
    glGenTextures(1, &id);
    bindTexture(gFrame, target, id);
    const unsigned char black[4] = {0, 0, 0, 255};
    if (target == GL_TEXTURE_CUBE_MAP)
        for (unsigned i = 0; i < 6; ++i) glTexImage2D(GL_TEXTURE_CUBE_MAP_POSITIVE_X + i, 0, GL_RGBA8, 1, 1, 0, GL_RGBA, GL_UNSIGNED_BYTE, black);
    else if (target == GL_TEXTURE_3D) glTexImage3D(target, 0, GL_RGBA8, 1, 1, 1, 0, GL_RGBA, GL_UNSIGNED_BYTE, black);
    else glTexImage2D(target, 0, GL_RGBA8, 1, 1, 0, GL_RGBA, GL_UNSIGNED_BYTE, black);
    glTexParameteri(target, GL_TEXTURE_MAX_LEVEL, 0);
    return id;
}
Frame* createFrame(Adapter*, void* view, unsigned width, unsigned height, bool vsync, bool depth, unsigned)
{
    auto* window = static_cast<SDL_Window*>(view);
    if (!window) return nullptr;
    SDL_GLContext context = SDL_GL_CreateContext(window);
    if (!context) { glesLog("SDL_GL_CreateContext: %s", SDL_GetError()); return nullptr; }
    SDL_GL_MakeCurrent(window, context);
    SDL_GL_SetSwapInterval(vsync ? 1 : 0);
    glesLog("%s / %s / %s", reinterpret_cast<const char*>(glGetString(GL_VENDOR)), reinterpret_cast<const char*>(glGetString(GL_RENDERER)),
            reinterpret_cast<const char*>(glGetString(GL_VERSION)));
    auto* f = new Frame;
    GLint binaryFormats = 0;
    glGetIntegerv(GL_NUM_PROGRAM_BINARY_FORMATS, &binaryFormats);
    if (binaryFormats > 0) {
        std::vector<GLint> formats(static_cast<std::size_t>(binaryFormats), 0);
        glGetIntegerv(GL_PROGRAM_BINARY_FORMATS, formats.data());
        f->programBinaryFormats.reserve(formats.size());
        for (GLint format : formats) f->programBinaryFormats.push_back(GLenum(format));
    }
    const char* cacheHome = std::getenv("XDG_CACHE_HOME");
    if (binaryFormats > 0 && !f->programBinaryFormats.empty() && cacheHome && *cacheHome) {
        f->programBinaryCacheDir = cacheHome;
        if (f->programBinaryCacheDir.back() != '/') f->programBinaryCacheDir += '/';
        f->programBinaryCacheDir += "gles_programs";
        struct stat cacheStatus = {};
        const bool cacheHomeReady = mkdir(cacheHome, 0700) == 0 || errno == EEXIST;
        if (cacheHomeReady && (mkdir(f->programBinaryCacheDir.c_str(), 0700) == 0 || errno == EEXIST) &&
            stat(f->programBinaryCacheDir.c_str(), &cacheStatus) == 0 && S_ISDIR(cacheStatus.st_mode))
            f->programBinaryCache = true;
        else
            f->programBinaryCacheDir.clear();
    }
    f->samplers.reserve(32);
    gFrame = f;
    invalidateGlState(f);
    f->window = window; f->context = context; f->width = width; f->height = height; f->vsync = vsync; f->depthBuffer = depth;
    glGenVertexArrays(1, &f->vao);
    bindVertexArray(f);
    glGenFramebuffers(1, &f->readFbo);
    glGenBuffers(16, f->scratchVbo);
    glGenBuffers(1, &f->scratchIbo);
    f->unbound[0] = unboundTexture(GL_TEXTURE_2D);
    f->unbound[1] = unboundTexture(GL_TEXTURE_CUBE_MAP);
    f->unbound[2] = unboundTexture(GL_TEXTURE_3D);
    glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
    glPixelStorei(GL_PACK_ALIGNMENT, 1);
    // D3D9 starts with D3DRS_DITHERENABLE off and the device never turns it on; OpenGL ES starts with
    // dithering on, which some drivers apply to 8-bit targets as a shimmering noise.
    glDisable(GL_DITHER);
    glFrontFace(GL_CCW);
    {
        GLint size = 0, units = 0, vertexUnits = 0, combined = 0, vsVectors = 0, fsVectors = 0, varyings = 0, attribs = 0;
        glGetIntegerv(GL_MAX_TEXTURE_SIZE, &size);
        glGetIntegerv(GL_MAX_TEXTURE_IMAGE_UNITS, &units);
        glGetIntegerv(GL_MAX_VERTEX_TEXTURE_IMAGE_UNITS, &vertexUnits);
        glGetIntegerv(GL_MAX_COMBINED_TEXTURE_IMAGE_UNITS, &combined);
        glGetIntegerv(GL_MAX_VERTEX_UNIFORM_VECTORS, &vsVectors);
        glGetIntegerv(GL_MAX_FRAGMENT_UNIFORM_VECTORS, &fsVectors);
        glGetIntegerv(GL_MAX_VARYING_VECTORS, &varyings);
        glGetIntegerv(GL_MAX_VERTEX_ATTRIBS, &attribs);
        glesLog("limits: texture %d, units %d fragment / %d vertex / %d combined, uniform vectors %d vertex / %d fragment, varyings %d, attributes %d",
                size, units, vertexUnits, combined, vsVectors, fsVectors, varyings, attribs);
        GLint hp[2] = {}, precision = 0;
        glGetShaderPrecisionFormat(GL_FRAGMENT_SHADER, GL_HIGH_FLOAT, hp, &precision);
        glesLog("fragment highp float: range 2^%d, precision 2^-%d", hp[1], precision);
    }
    backTargets(f);
    glReport("createFrame");
    return f;
}
void destroyFrame(Frame* f)
{
    if (!f) return;
    f->recentProgram = nullptr;
    for (auto& e : f->programs) if (e.second.program) glDeleteProgram(e.second.program);
    f->programs.clear();
    for (Program* p : f->shaderPrograms) {
        if (p->shader) { glDeleteShader(p->shader); p->shader = 0; }
        if (p->noAlphaTestShader) { glDeleteShader(p->noAlphaTestShader); p->noAlphaTestShader = 0; }
    }
    f->shaderPrograms.clear();
    for (auto& e : f->fbos) glDeleteFramebuffers(1, &e.second);
    for (auto& e : f->samplers) glDeleteSamplers(1, &e.second);
    if (!f->freeQueries.empty()) glDeleteQueries(GLsizei(f->freeQueries.size()), f->freeQueries.data());
    for (auto& e : f->fences) glDeleteSync(e.second);
    for (Texture* t : {&f->color, &f->depthTex}) if (t->id) glDeleteTextures(1, &t->id);
    if (gFrame == f) gFrame = nullptr;
    if (f->context) SDL_GL_DestroyContext(f->context);
    delete f;
}
bool reset(Frame* f, unsigned width, unsigned height, bool vsync, bool depth, unsigned)
{
    f->width = width; f->height = height; f->vsync = vsync; f->depthBuffer = depth;
    SDL_GL_SetSwapInterval(vsync ? 1 : 0);
    f->fpsSwapIntervalSet = false;
    f->frameDeadlineKnown = false;
    glFrontFace(GL_CCW);
    backTargets(f);
    invalidateGlState(f);
    return true;
}
unsigned availableTextureMemory(Frame*) { return 1024u * 1024u * 1024u; }
void dimensions(Frame* f, unsigned& width, unsigned& height) { width = f->width; height = f->height; }
bool resized(Frame*) { return false; }
bool healthy(Frame*) { return true; }
bool renderable(Frame*) { return true; }

static void clearBound(Frame* f, unsigned flags, std::uint32_t color, float z, unsigned stencil)
{
    GLbitfield bits = 0;
    if (flags & 1) {
        colorMask(f, GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
        glClearColor(((color >> 16) & 255) / 255.0f, ((color >> 8) & 255) / 255.0f, (color & 255) / 255.0f, (color >> 24) / 255.0f);
        bits |= GL_COLOR_BUFFER_BIT;
    }
    if (flags & 2) { depthWrite(f, GL_TRUE); glClearDepthf(z); bits |= GL_DEPTH_BUFFER_BIT; }
    if (flags & 4) { stencilWriteMask(f, 0xff); glClearStencil(GLint(stencil)); bits |= GL_STENCIL_BUFFER_BIT; }
    if (bits) glClear(bits);
}
bool clear(Frame* f, unsigned flags, std::uint32_t color, float depth, unsigned stencil)
{
    if (!f->depthBuffer) flags &= 1u;
    framebuffer(f, &f->color, 0, 0, f->depthBuffer ? &f->depthTex : nullptr, 0, 0);
    scissorEnabled(f, false);
    clearBound(f, flags, color, depth, stencil);
    return true;
}
bool clearTargets(Frame* f, Texture* color, unsigned cl, unsigned cs, Texture* depth, unsigned dl, unsigned ds, unsigned flags,
                  std::uint32_t colorValue, float z, unsigned stencil, const ClearRect* rects, std::size_t count)
{
    if (!color) flags &= ~1u;
    if (!depth) flags &= ~6u;
    if (depth && !depth->gl.stencil) flags &= ~4u;
    if (!flags) return true;
    framebuffer(f, color, cl, cs, depth, dl, ds);
    if (!count) {
        scissorEnabled(f, false);
        clearBound(f, flags, colorValue, z, stencil);
        return true;
    }
    scissorEnabled(f, true);
    for (std::size_t i = 0; i < count; ++i) {
        scissorRect(f, GLint(rects[i].x), GLint(rects[i].y), GLsizei(rects[i].width), GLsizei(rects[i].height));
        clearBound(f, flags, colorValue, z, stencil);
    }
    return true;
}
static void stopCounting(Frame* f)
{
    if (!f->counting) return;
    glEndQuery(GL_ANY_SAMPLES_PASSED);
    f->counting = nullptr;
}
PresentResult present(Frame* f, void* window, bool)
{
    static timespec previous{};
    static long long elapsedNs = 0, frameNs = 0;
    static unsigned frames = 0;
    static bool started = false;
    if (g_appPaused.load(std::memory_order_relaxed)) return PresentResult::ok;
    if (g_perfReset.exchange(false, std::memory_order_relaxed)) {
        elapsedNs = frameNs = 0;
        frames = 0;
        started = false;
    }
    timespec perfNow{};
    if (clock_gettime(CLOCK_MONOTONIC, &perfNow) == 0) {
        if (!started) {
            previous = perfNow;
            started = true;
        } else {
            const long long delta = (perfNow.tv_sec - previous.tv_sec) * 1000000000LL
                    + perfNow.tv_nsec - previous.tv_nsec;
            previous = perfNow;
            if (delta > 0 && delta <= 300000000LL) {
                elapsedNs += delta;
                frameNs += delta;
                ++frames;
                if (elapsedNs >= 500000000LL && frames) {
                    const int measuredFpsX10 = int((frames * 10000000000LL + elapsedNs / 2) / elapsedNs);
                    const int measuredFrameMsX10 = int((frameNs + frames * 50000LL) / (frames * 100000LL));
                    const int oldFpsX10 = g_perfFpsX10.load(std::memory_order_relaxed);
                    g_perfFpsX10.store(oldFpsX10 ? (oldFpsX10 * 3 + measuredFpsX10) / 4 : measuredFpsX10,
                            std::memory_order_relaxed);
                    g_perfFrameMsX10.store(measuredFrameMsX10, std::memory_order_relaxed);
                    elapsedNs = frameNs = 0;
                    frames = 0;
                }
            } else {
                elapsedNs = frameNs = 0;
                frames = 0;
            }
        }
    }
    const int fps = maxFrameRate();
    if (fps > 0 && !f->fpsSwapIntervalSet) {
        SDL_GL_SetSwapInterval(0);
        f->fpsSwapIntervalSet = true;
    }
    auto* target = window ? static_cast<SDL_Window*>(window) : f->window;
    stopCounting(f);
    int w = 0, h = 0;
    SDL_GetWindowSizeInPixels(target, &w, &h);
    if (f->depthBuffer && f->depthTex.id) {
        framebuffer(f, &f->color, 0, 0, &f->depthTex, 0, 0);
        const GLenum attachment = f->depthTex.gl.stencil ? GL_DEPTH_STENCIL_ATTACHMENT : GL_DEPTH_ATTACHMENT;
        glInvalidateFramebuffer(GL_FRAMEBUFFER, 1, &attachment);
    }
    const GLuint from = framebuffer(f, &f->color, 0, 0, nullptr, 0, 0);
    bindFramebuffer(f, GL_READ_FRAMEBUFFER, from);
    bindFramebuffer(f, GL_DRAW_FRAMEBUFFER, 0);
    scissorEnabled(f, false);
    colorMask(f, GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
    // The back buffer keeps its aspect inside the window (black bars).
    const double scale = std::min(double(w) / f->width, double(h) / f->height);
    int dw = int(f->width * scale + 0.5), dh = int(f->height * scale + 0.5), dx = (w - dw) / 2, dy = (h - dh) / 2;
    if (std::abs(w - dw) <= 4 && std::abs(h - dh) <= 4) {
        dw = w; dh = h; dx = 0; dy = 0;
    }
    glClearColor(0, 0, 0, 1);
    glClear(GL_COLOR_BUFFER_BIT);
    glBlitFramebuffer(0, 0, GLint(f->width), GLint(f->height), dx, dy + dh, dx + dw, dy, GL_COLOR_BUFFER_BIT, GL_LINEAR);
    SDL_GL_SwapWindow(target);
    invalidateFramebufferState(f);
    if (fps > 0) {
        struct timespec now{};
        if (clock_gettime(CLOCK_MONOTONIC, &now) == 0) {
            const long long period = 1000000000LL / fps;
            auto add = [](timespec& value, long long nanoseconds) {
                value.tv_sec += time_t(nanoseconds / 1000000000LL);
                value.tv_nsec += long(nanoseconds % 1000000000LL);
                if (value.tv_nsec >= 1000000000L) { ++value.tv_sec; value.tv_nsec -= 1000000000L; }
            };
            if (!f->frameDeadlineKnown || f->frames < 10) {
                f->frameDeadline = now;
                f->frameDeadlineKnown = true;
            } else {
                timespec next = f->frameDeadline;
                add(next, period);
                if (now.tv_sec > next.tv_sec || (now.tv_sec == next.tv_sec && now.tv_nsec >= next.tv_nsec)) {
                    f->frameDeadline = now;
                } else {
                    int sleepResult;
                    do { sleepResult = clock_nanosleep(CLOCK_MONOTONIC, TIMER_ABSTIME, &next, nullptr); } while (sleepResult == EINTR);
                    f->frameDeadline = next;
                }
            }
        }
    } else {
        f->frameDeadlineKnown = false;
    }
    glReport("the frame's draws");
    ++f->frames;
    return PresentResult::ok;
}

// ------------------------------------------------------------------------------------------ transfers
static GLenum faceTarget(const Texture* t, unsigned slice)
{
    return t->target == GL_TEXTURE_CUBE_MAP ? GL_TEXTURE_CUBE_MAP_POSITIVE_X + slice : t->target;
}
static void uploadRect(Texture* t, unsigned level, unsigned slice, unsigned x, unsigned y, unsigned w, unsigned h, unsigned d,
                       const unsigned char* bytes, unsigned pitch, unsigned image)
{
    bindTexture(gFrame, t->target, t->id);
    thread_local std::vector<unsigned char> rows;
    for (unsigned k = 0; k < d; ++k) {
        const unsigned char* src = bytes + std::size_t(k) * image;
        if (formatBlock(t->format) > 1) {
            decodeBlocks(t->format, src, pitch, w, h, rows);
            if (t->gl.type == GL_UNSIGNED_SHORT_5_5_5_1) packRgb5a1(rows, std::size_t(w) * h);
        } else {
            rows.resize(std::size_t(w) * h * t->gl.bytes);
            for (unsigned r = 0; r < h; ++r) toGlRow(t->format, t->gl, src + std::size_t(r) * pitch, &rows[std::size_t(r) * w * t->gl.bytes], w);
        }
        if (t->target == GL_TEXTURE_3D)
            glTexSubImage3D(t->target, GLint(level), GLint(x), GLint(y), GLint(k), GLsizei(w), GLsizei(h), 1, t->gl.format, t->gl.type, rows.data());
        else
            glTexSubImage2D(faceTarget(t, slice), GLint(level), GLint(x), GLint(y), GLsizei(w), GLsizei(h), t->gl.format, t->gl.type, rows.data());
    }
    glCheck("upload");
}
// A level (every depth slice of a volume, `image` bytes apart) read back into D3D packing.
static bool readback(Frame* f, Texture* t, unsigned level, unsigned slice, unsigned char* bytes, unsigned pitch, unsigned image)
{
    if (t->gl.depth) return false;
    const unsigned w = levelSize(t->width, level), h = levelSize(t->height, level);
    const unsigned d = t->target == GL_TEXTURE_3D ? levelSize(t->depth, level) : 1;
    const bool floats = t->gl.kind == GlFormat::Half || t->gl.kind == GlFormat::Float;
    const unsigned px = floats ? 16 : 4;
    bindFramebuffer(f, GL_FRAMEBUFFER, f->readFbo);
    glReadBuffer(GL_COLOR_ATTACHMENT0);
    std::vector<unsigned char> rgba(std::size_t(w) * h * px);
    for (unsigned k = 0; k < d; ++k) {
        attach(GL_COLOR_ATTACHMENT0, t, level, t->target == GL_TEXTURE_3D ? k : slice);
        glReadPixels(0, 0, GLsizei(w), GLsizei(h), GL_RGBA, floats ? GL_FLOAT : GL_UNSIGNED_BYTE, rgba.data());
        unsigned char* out = bytes + std::size_t(k) * image;
        for (unsigned r = 0; r < h; ++r) fromGlRow(t->format, floats, &rgba[std::size_t(r) * w * px], out + std::size_t(r) * pitch, w);
    }
    attach(GL_COLOR_ATTACHMENT0, nullptr, 0, 0);
    glCheck("readback");
    invalidateFramebufferState(f);
    return true;
}
bool transfer(Frame* f, Texture* t, unsigned level, unsigned slice, void* bytes, unsigned pitch, unsigned image, bool upload)
{
    if (!t || !t->id || level >= t->levels) return false;
    const unsigned w = levelSize(t->width, level), h = levelSize(t->height, level);
    const unsigned d = t->target == GL_TEXTURE_3D ? levelSize(t->depth, level) : 1;
    auto* p = static_cast<unsigned char*>(bytes);
    const bool blocks = formatBlock(t->format) > 1;
    const std::size_t blockRows = (h + 3) / 4;
    const std::size_t size = d > 1 ? std::size_t(image) * (d - 1) + std::size_t(pitch) * blockRows : std::size_t(pitch) * blockRows;
    if (upload) {
        if (blocks) {
            auto& kept = t->blocks[{level, slice}];
            gBlockBytes -= kept.size();
            kept.assign(p, p + size);
            gBlockBytes += kept.size();
            memoryNote();
        }
        uploadRect(t, level, slice, 0, 0, w, h, d, p, pitch, image);
        return true;
    }
    if (blocks) {
        auto it = t->blocks.find({level, slice});
        if (it == t->blocks.end()) std::memset(p, 0, size);
        else std::memcpy(p, it->second.data(), std::min(it->second.size(), size));
        return true;
    }
    return readback(f, t, level, slice, p, pitch, image);
}
bool uploadRegion(Frame*, Texture* t, unsigned level, unsigned slice, unsigned x, unsigned y, unsigned width, unsigned height,
                  const void* bytes, unsigned pitch)
{
    if (!t || !t->id) return false;
    uploadRect(t, level, slice, x, y, width, height, 1, static_cast<const unsigned char*>(bytes), pitch, 0);
    return true;
}
bool copyTextureRegion(Frame* f, Texture* s, unsigned sl, unsigned ss, unsigned x, unsigned y, Texture* d, unsigned dl, unsigned ds,
                       unsigned dx, unsigned dy, unsigned width, unsigned height)
{
    if (!s || !d) return false;
    invalidateFramebufferState(f);
    if (s->gl.depth || d->gl.depth) {
        if (s->gl.internal != d->gl.internal) return false;
        const GLuint from = framebuffer(f, nullptr, 0, 0, s, sl, ss);
        const GLuint to = framebuffer(f, nullptr, 0, 0, d, dl, ds);
        bindFramebuffer(f, GL_READ_FRAMEBUFFER, from);
        bindFramebuffer(f, GL_DRAW_FRAMEBUFFER, to);
        scissorEnabled(f, false);
        glBlitFramebuffer(GLint(x), GLint(y), GLint(x + width), GLint(y + height), GLint(dx), GLint(dy), GLint(dx + width), GLint(dy + height),
                          GL_DEPTH_BUFFER_BIT | (s->gl.stencil ? GL_STENCIL_BUFFER_BIT : 0), GL_NEAREST);
        invalidateFramebufferState(f);
        return true;
    }
    if (formatBlock(s->format) > 1 || formatBlock(d->format) > 1) {
        // DXT: copy the kept blocks; whole levels only (the engine copies full mip levels).
        auto it = s->blocks.find({sl, ss});
        if (it == s->blocks.end() || x || y || dx || dy) return false;
        const unsigned pitch = ((levelSize(s->width, sl) + 3) / 4) * formatBytes(s->format);
        return transfer(f, d, dl, ds, it->second.data(), pitch, 0, true);
    }
    bindFramebuffer(f, GL_FRAMEBUFFER, f->readFbo);
    attach(GL_COLOR_ATTACHMENT0, s, sl, ss);
    glReadBuffer(GL_COLOR_ATTACHMENT0);
    bindTexture(f, d->target, d->id);
    if (d->target == GL_TEXTURE_3D)
        glCopyTexSubImage3D(d->target, GLint(dl), GLint(dx), GLint(dy), GLint(ds), GLint(x), GLint(y), GLsizei(width), GLsizei(height));
    else glCopyTexSubImage2D(faceTarget(d, ds), GLint(dl), GLint(dx), GLint(dy), GLint(x), GLint(y), GLsizei(width), GLsizei(height));
    attach(GL_COLOR_ATTACHMENT0, nullptr, 0, 0);
    glCheck("copyTextureRegion");
    invalidateFramebufferState(f);
    return true;
}
bool copyColor(Frame* f, Texture* source, unsigned sx, unsigned sy, Texture* destination, unsigned destLevel, unsigned destSlice, unsigned dx,
               unsigned dy, unsigned width, unsigned height, bool opaque)
{
    if (!source || !destination || source->gl.depth || destination->gl.depth) return false;
    if (formatBlock(source->format) > 1 || formatBlock(destination->format) > 1) return false;
    const GLuint from = framebuffer(f, source, 0, 0, nullptr, 0, 0);
    const GLuint to = framebuffer(f, destination, destLevel, destSlice, nullptr, 0, 0);
    bindFramebuffer(f, GL_READ_FRAMEBUFFER, from);
    bindFramebuffer(f, GL_DRAW_FRAMEBUFFER, to);
    scissorEnabled(f, false);
    colorMask(f, GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
    glBlitFramebuffer(GLint(sx), GLint(sy), GLint(sx + width), GLint(sy + height), GLint(dx), GLint(dy), GLint(dx + width), GLint(dy + height),
                      GL_COLOR_BUFFER_BIT, GL_NEAREST);
    if (opaque) {
        bindFramebuffer(f, GL_FRAMEBUFFER, to);
        scissorEnabled(f, true);
        scissorRect(f, GLint(dx), GLint(dy), GLsizei(width), GLsizei(height));
        colorMask(f, GL_FALSE, GL_FALSE, GL_FALSE, GL_TRUE);
        glClearColor(0, 0, 0, 1);
        glClear(GL_COLOR_BUFFER_BIT);
        colorMask(f, GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
    }
    glCheck("copyColor");
    invalidateFramebufferState(f);
    return true;
}
bool resample(unsigned f, const void* src, unsigned sw, unsigned sh, unsigned sp, void* dst, unsigned dw, unsigned dh, unsigned dp, bool linear)
{
    if (!formatSupported(f) || formatBlock(f) > 1 || f == 75 || f == 80) return false;
    const unsigned bytes = formatBytes(f);
    const auto* a = static_cast<const unsigned char*>(src);
    auto* b = static_cast<unsigned char*>(dst);
    auto read = [&](int x, int y, double* c) {
        x = std::max(0, std::min(int(sw) - 1, x));
        y = std::max(0, std::min(int(sh) - 1, y));
        decodeD3D(f, a + std::size_t(y) * sp + std::size_t(x) * bytes, c);
    };
    for (unsigned y = 0; y < dh; ++y)
        for (unsigned x = 0; x < dw; ++x) {
            const double u = (x + 0.5) * sw / dw - 0.5, v = (y + 0.5) * sh / dh - 0.5;
            if (!linear) {
                const unsigned sx = std::min(sw - 1, unsigned(std::max(0.0, u + 0.5)));
                const unsigned sy = std::min(sh - 1, unsigned(std::max(0.0, v + 0.5)));
                std::memcpy(b + std::size_t(y) * dp + std::size_t(x) * bytes, a + std::size_t(sy) * sp + std::size_t(sx) * bytes, bytes);
                continue;
            }
            const int x0 = int(std::floor(u)), y0 = int(std::floor(v));
            const double fx = u - x0, fy = v - y0;
            double c[4], p[4][4];
            read(x0, y0, p[0]); read(x0 + 1, y0, p[1]); read(x0, y0 + 1, p[2]); read(x0 + 1, y0 + 1, p[3]);
            for (unsigned i = 0; i < 4; ++i) c[i] = (p[0][i] * (1 - fx) + p[1][i] * fx) * (1 - fy) + (p[2][i] * (1 - fx) + p[3][i] * fx) * fy;
            encodeD3D(f, b + std::size_t(y) * dp + std::size_t(x) * bytes, c);
        }
    return true;
}
// The device waits before a buffer lock that may overwrite data in use (Resources.inc) and before
// ProcessVertices reads buffers (FixedFunctionDraw.inc). Here every buffer is a CPU copy that a draw
// hands to OpenGL with glBufferData, which copies it, so no draw ever reads the copy being written:
// nothing to wait for. A glFinish here stalled the GPU on every such lock and, on a tiled GPU, split
// the frame's render passes.
bool waitIdle(Frame*) { return true; }
// Event queries (the renderer's frame throttle, QueryManager queryWaitDone) poll a GPU fence. Waiting
// for the whole GPU on each poll (glFinish) ran CPU and GPU one after the other every frame.
std::uint64_t submitFence(Frame* f)
{
    GLsync sync = glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
    glFlush();
    const std::uint64_t id = ++f->fenceSerial;
    if (!sync) { f->fenceDone = id; return id; }
    f->fences.emplace_back(id, sync);
    // a fence nobody polls (a released query) is retired once 32 newer ones exist
    while (f->fences.size() > 32) {
        glDeleteSync(f->fences.front().second);
        f->fenceDone = std::max(f->fenceDone, f->fences.front().first);
        f->fences.pop_front();
    }
    return id;
}
bool fenceReached(Frame* f, std::uint64_t fence)
{
    if (fence <= f->fenceDone) return true;
    // fences signal in order: the first one at or past `fence` decides
    for (auto it = f->fences.begin(); it != f->fences.end(); ++it) {
        if (it->first < fence) continue;
        const GLenum r = glClientWaitSync(it->second, GL_SYNC_FLUSH_COMMANDS_BIT, 2000000); // up to 2 ms, then S_FALSE
        if (r == GL_TIMEOUT_EXPIRED) return false;
        if (r == GL_WAIT_FAILED) glFinish();
        const std::uint64_t done = it->first;
        while (!f->fences.empty() && f->fences.front().first <= done) {
            glDeleteSync(f->fences.front().second);
            f->fences.pop_front();
        }
        f->fenceDone = std::max(f->fenceDone, done);
        return true;
    }
    return true;
}

// ------------------------------------------------------------------------------------------ buffers
Buffer* createBuffer(Frame*, unsigned length)
{
    auto* b = new Buffer;
    b->bytes.assign(length, 0);
    glGenBuffers(1, &b->id);
    return b;
}
void destroyBuffer(Buffer* b)
{
    if (!b) return;
    if (gFrame && b->id) {
        if (gFrame->arrayBufferBinding == b->id) gFrame->arrayBufferBinding = kUnknownBuffer;
        if (gFrame->elementBufferBinding == b->id) gFrame->elementBufferBinding = kUnknownBuffer;
    }
    if (b->id) glDeleteBuffers(1, &b->id);
    delete b;
}
static void dirtyBufferRange(Buffer* b, std::size_t start, std::size_t end)
{
    if (end <= start) return;
    if (!b->hasDirtyRange) {
        b->dirtyStart = start;
        b->dirtyEnd = end;
        b->hasDirtyRange = true;
    } else {
        b->dirtyStart = std::min(b->dirtyStart, start);
        b->dirtyEnd = std::max(b->dirtyEnd, end);
    }
}
void* bufferBytes(Buffer* b)
{
    dirtyBufferRange(b, 0, b->bytes.size());
    return b->bytes.data();
}
void* bufferBytes(Buffer* b, unsigned offset, unsigned length)
{
    const std::size_t start = std::min<std::size_t>(offset, b->bytes.size());
    const std::size_t end = start + std::min<std::size_t>(length, b->bytes.size() - start);
    dirtyBufferRange(b, start, end);
    return b->bytes.data() + start;
}
const void* bufferBytesReadOnly(Buffer* b) { return b->bytes.data(); }
void discardBuffer(Buffer* b)
{
    std::fill(b->bytes.begin(), b->bytes.end(), 0);
    b->pendingDiscard = true;
    b->hasDirtyRange = false;
    b->dirtyStart = b->dirtyEnd = 0;
}
static void sync(Frame* f, Buffer* b, GLenum target)
{
    bindBuffer(f, target, b->id);
    const GLsizeiptr fullSize = GLsizeiptr(b->bytes.size());
    if (b->gpuAllocatedSize != b->bytes.size() || b->pendingDiscard) {
        glBufferData(target, fullSize, b->bytes.data(), GL_DYNAMIC_DRAW);
        b->gpuAllocatedSize = b->bytes.size();
    } else if (b->hasDirtyRange && b->dirtyEnd > b->dirtyStart) {
        glBufferSubData(target, GLintptr(b->dirtyStart), GLsizeiptr(b->dirtyEnd - b->dirtyStart),
                        b->bytes.data() + b->dirtyStart);
    }
    b->pendingDiscard = false;
    b->hasDirtyRange = false;
    b->dirtyStart = b->dirtyEnd = 0;
}

// ------------------------------------------------------------------------------------------ states
static unsigned blendFactor(unsigned v)
{
    switch (v) {
    case 1: return GL_ZERO; case 2: return GL_ONE; case 3: return GL_SRC_COLOR; case 4: return GL_ONE_MINUS_SRC_COLOR;
    case 5: return GL_SRC_ALPHA; case 6: return GL_ONE_MINUS_SRC_ALPHA; case 7: return GL_DST_ALPHA; case 8: return GL_ONE_MINUS_DST_ALPHA;
    case 9: return GL_DST_COLOR; case 10: return GL_ONE_MINUS_DST_COLOR; case 11: return GL_SRC_ALPHA_SATURATE;
    case 14: return GL_CONSTANT_COLOR; case 15: return GL_ONE_MINUS_CONSTANT_COLOR;
    default: return ~0u;
    }
}
static unsigned stencilOp(unsigned v)
{
    static const unsigned table[] = {~0u, GL_KEEP, GL_ZERO, GL_REPLACE, GL_INCR, GL_DECR, GL_INVERT, GL_INCR_WRAP, GL_DECR_WRAP};
    return v < 9 ? table[v] : ~0u;
}
static unsigned compareFunc(unsigned d3d)
{
    static const unsigned table[] = {GL_ALWAYS, GL_NEVER, GL_LESS, GL_EQUAL, GL_LEQUAL, GL_GREATER, GL_NOTEQUAL, GL_GEQUAL, GL_ALWAYS};
    return d3d <= 8 ? table[d3d] : GL_ALWAYS;
}
static float stateFloat(std::uint32_t bits) { float f; std::memcpy(&f, &bits, 4); return f; }
static bool compare(unsigned v) { return v >= 1 && v <= 8; }

// The same checks and refusals as the Metal mapping (StateMapping.inc), with OpenGL ES values. The
// device reads colorMask (Metal bit order), alphaTest, clipMask, scissor, srgbWrite and lodBias.
const char* mapState(const RawState& s, StateMapping& m)
{
    m = {};
    const auto* r = s.render;
    if (r[7] > 1) return "IDirect3DDevice9::Draw state D3DRS_ZENABLE (W buffer)";
    if (!compare(r[23])) return "IDirect3DDevice9::Draw state D3DRS_ZFUNC";
    m.depthCompare = r[7] ? compareFunc(r[23]) : GL_ALWAYS;
    m.depthWrite = r[7] && r[14];
    m.blend = r[27] != 0;
    const unsigned sa = r[206] ? r[207] : r[19], da = r[206] ? r[208] : r[20];
    m.srcRGB = blendFactor(r[19]); m.dstRGB = blendFactor(r[20]);
    m.srcAlpha = blendFactor(sa); m.dstAlpha = blendFactor(da);
    // Constant-colour factors use the constant alpha in the alpha channel.
    if (sa == 14) m.srcAlpha = GL_CONSTANT_ALPHA;
    if (sa == 15) m.srcAlpha = GL_ONE_MINUS_CONSTANT_ALPHA;
    if (da == 14) m.dstAlpha = GL_CONSTANT_ALPHA;
    if (da == 15) m.dstAlpha = GL_ONE_MINUS_CONSTANT_ALPHA;
    if (m.srcRGB == ~0u || m.dstRGB == ~0u || m.srcAlpha == ~0u || m.dstAlpha == ~0u) return "IDirect3DDevice9::Draw state blend factor";
    if (r[171] < 1 || r[171] > 5 || (r[206] && (r[209] < 1 || r[209] > 5))) return "IDirect3DDevice9::Draw state blend operation";
    static const unsigned ops[] = {GL_FUNC_ADD, GL_FUNC_ADD, GL_FUNC_SUBTRACT, GL_FUNC_REVERSE_SUBTRACT, GL_MIN, GL_MAX};
    m.blendRGB = ops[r[171]]; m.blendAlpha = ops[r[206] ? r[209] : r[171]];
    if (r[22] < 1 || r[22] > 3) return "IDirect3DDevice9::Draw state D3DRS_CULLMODE";
    m.cull = r[22] == 1 ? 0 : r[22] == 2 ? GL_FRONT : GL_BACK; // D3DCULL_CW culls the (clockwise) front faces
    if (r[8] != 2 && r[8] != 3) return "IDirect3DDevice9::Draw state D3DRS_FILLMODE";
    m.fill = r[8];
    if (r[168] & ~15u) return "IDirect3DDevice9::Draw state D3DRS_COLORWRITEENABLE";
    m.colorMask = ((r[168] & 1) ? 8u : 0u) | ((r[168] & 2) ? 4u : 0u) | ((r[168] & 4) ? 2u : 0u) | ((r[168] & 8) ? 1u : 0u);
    m.stencil = r[52] != 0;
    if (!compare(r[56]) || !compare(r[189])) return "IDirect3DDevice9::Draw state stencil compare";
    m.front = {stencilOp(r[53]), stencilOp(r[54]), stencilOp(r[55]), compareFunc(r[56])};
    m.back = r[185] ? StencilMapping{stencilOp(r[186]), stencilOp(r[187]), stencilOp(r[188]), compareFunc(r[189])} : m.front;
    for (unsigned v : {m.front.fail, m.front.depthFail, m.front.pass, m.back.fail, m.back.depthFail, m.back.pass})
        if (v == ~0u) return "IDirect3DDevice9::Draw state stencil operation";
    m.stencilReadMask = r[58] & 255; m.stencilWriteMask = r[59] & 255; m.stencilRef = r[57] & 255;
    m.alphaTest = r[15] != 0;
    if (!compare(r[25])) return "IDirect3DDevice9::Draw state D3DRS_ALPHAFUNC";
    m.alphaCompare = r[25] - 1; m.alphaRef = (r[24] & 255) / 255.0f;
    m.clipMask = r[152];
    if (m.clipMask & ~63u) return "IDirect3DDevice9::Draw state D3DRS_CLIPPLANEENABLE";
    m.scissor = r[174] != 0; m.srgbWrite = r[194] != 0;
    m.depthBias = stateFloat(r[195]); m.slopeBias = stateFloat(r[175]);
    if (!std::isfinite(m.depthBias) || !std::isfinite(m.slopeBias)) return "IDirect3DDevice9::Draw state depth bias";
    m.blendColor[0] = ((r[193] >> 16) & 255) / 255.0f; m.blendColor[1] = ((r[193] >> 8) & 255) / 255.0f;
    m.blendColor[2] = (r[193] & 255) / 255.0f; m.blendColor[3] = (r[193] >> 24) / 255.0f;
    // D3DTADDRESS_MIRRORONCE has no OpenGL ES twin: mirrored repeat.
    static const unsigned addresses[] = {~0u, GL_REPEAT, GL_MIRRORED_REPEAT, GL_CLAMP_TO_EDGE, GL_CLAMP_TO_BORDER, GL_MIRRORED_REPEAT};
    for (unsigned i = 0; i < 21; ++i) {
        const auto* a = s.sampler[i];
        auto& b = m.sampler[i];
        for (unsigned j = 0; j < 3; ++j) {
            if (a[j + 1] < 1 || a[j + 1] > 5) return "IDirect3DDevice9::Draw state sampler address";
            b.address[j] = addresses[a[j + 1]];
        }
        if (a[5] < 1 || a[5] > 3 || a[6] < 1 || a[6] > 3 || a[7] > 2 || a[10] < 1 || a[10] > 16)
            return "IDirect3DDevice9::Draw state sampler filter/anisotropy";
        b.magFilter = a[5] == 1 ? GL_NEAREST : GL_LINEAR;
        b.minFilter = a[6] == 1 ? GL_NEAREST : GL_LINEAR;
        b.mipFilter = a[7]; // none, point, linear
        b.anisotropy = a[6] == 3 ? a[10] : 1;
        b.minLod = float(a[9]); b.lodBias = stateFloat(a[8]); b.srgb = a[11] != 0;
        if (!std::isfinite(b.lodBias)) return "IDirect3DDevice9::Draw state sampler LOD bias";
        if (a[12] || a[13]) return "IDirect3DDevice9::Draw state sampler element/displacement";
        b.border = a[4]; // D3DCOLOR
    }
    return nullptr;
}

VertexLayout* createLayout(const VertexElement* e, unsigned count)
{
    auto* layout = new VertexLayout;
    for (unsigned i = 0; i < count; ++i) {
        if (e[i].stream >= 16 || e[i].type > 16 || e[i].type == 13 || e[i].type == 14) { delete layout; return nullptr; }
        layout->elements.push_back(e[i]);
    }
    return layout;
}
void destroyLayout(VertexLayout* p) { delete p; }
unsigned layoutFormat(VertexLayout* p, unsigned i) { return i < p->elements.size() ? p->elements[i].type + 1 : 0; }

// ------------------------------------------------------------------------------------------ programs
static unsigned arrayLength(const std::string& text, const std::string& name)
{
    const std::size_t at = text.find(name + "[");
    if (at == std::string::npos) return 0;
    return unsigned(std::strtoul(text.c_str() + at + name.size() + 1, nullptr, 10));
}
Program* createProgram(Frame* frame, const ProgramDesc& desc)
{
    auto* p = new Program;
    if (frame) frame->shaderPrograms.insert(p);
    p->desc = desc;
    const std::string& text = desc.msl;
    const std::string prefix = desc.vertex ? "vs_" : "ps_";
    p->floats = arrayLength(text, prefix + "uniforms_vec4");
    p->ints = arrayLength(text, prefix + "uniforms_ivec4");
    p->bools = arrayLength(text, prefix + "uniforms_bool");
    p->shader = glCreateShader(desc.vertex ? GL_VERTEX_SHADER : GL_FRAGMENT_SHADER);
    const char* source = text.c_str();
    glShaderSource(p->shader, 1, &source, nullptr);
    glCompileShader(p->shader);
    GLint ok = 0;
    glGetShaderiv(p->shader, GL_COMPILE_STATUS, &ok);
    if (!ok) {
        char info[4096] = {};
        glGetShaderInfoLog(p->shader, sizeof(info) - 1, nullptr, info);
        p->error = info;
        glesLog("%s shader compile failed: %s\n----\n%s\n----", desc.vertex ? "vertex" : "pixel", info, source);
        glDeleteShader(p->shader);
        p->shader = 0;
    } else if (std::getenv("BF2_GLES_DUMP")) {
        static unsigned n = 0;
        glesLog("program %u (%s):\n%s", ++n, desc.vertex ? "vertex" : "pixel", source);
    }
    if (!desc.vertex && p->shader) {
        static const char begin[] = "// BF2_ALPHA_TEST_BEGIN";
        static const char end[] = "// BF2_ALPHA_TEST_END";
        const std::size_t first = text.find(begin);
        const std::size_t last = first == std::string::npos ? std::string::npos : text.find(end, first + sizeof(begin) - 1);
        if (first != std::string::npos && last != std::string::npos) {
            std::string opaqueText = text;
            opaqueText.erase(first, last + sizeof(end) - 1 - first);
            p->noAlphaTestShader = glCreateShader(GL_FRAGMENT_SHADER);
            const char* opaqueSource = opaqueText.c_str();
            glShaderSource(p->noAlphaTestShader, 1, &opaqueSource, nullptr);
            glCompileShader(p->noAlphaTestShader);
            GLint opaqueOk = 0;
            glGetShaderiv(p->noAlphaTestShader, GL_COMPILE_STATUS, &opaqueOk);
            if (!opaqueOk) {
                char info[4096] = {};
                glGetShaderInfoLog(p->noAlphaTestShader, sizeof(info) - 1, nullptr, info);
                glesLog("opaque pixel shader compile failed: %s\n----\n%s\n----", info, opaqueSource);
                glDeleteShader(p->noAlphaTestShader);
                p->noAlphaTestShader = 0;
            }
        }
    }
    return p;
}
bool backgroundBuilds(Frame*) { return false; }
void destroyProgram(Program* p)
{
    if (!p) return;
    if (gFrame)
        for (auto it = gFrame->programs.begin(); it != gFrame->programs.end();) {
            if (std::get<0>(it->first) == p || std::get<1>(it->first) == p) {
                if (gFrame->recentProgram == &it->second) gFrame->recentProgram = nullptr;
                if (gFrame->programKnown && gFrame->currentProgram == it->second.program) gFrame->programKnown = false;
                if (it->second.program) glDeleteProgram(it->second.program);
                it = gFrame->programs.erase(it);
            } else ++it;
        }
    if (gFrame && (std::get<0>(gFrame->recentProgramKey) == p || std::get<1>(gFrame->recentProgramKey) == p))
        gFrame->recentProgram = nullptr;
    if (p->shader) glDeleteShader(p->shader);
    if (p->noAlphaTestShader) glDeleteShader(p->noAlphaTestShader);
    if (gFrame) gFrame->shaderPrograms.erase(p);
    delete p;
}
static constexpr std::uint32_t kProgramBinaryMagic = fourCC('B', 'F', '2', 'P');
static constexpr std::uint32_t kMaximumProgramBinarySize = 16u * 1024u * 1024u;
struct ProgramBinaryHash { std::uint64_t first, second; };
static void hashByte(ProgramBinaryHash& hash, unsigned char byte)
{
    hash.first = (hash.first ^ byte) * UINT64_C(1099511628211);
    hash.second = (hash.second ^ byte) * UINT64_C(14029467366897019727);
}
static void hashString(ProgramBinaryHash& hash, const char* text)
{
    const std::uint64_t size = text ? std::strlen(text) : 0;
    for (unsigned i = 0; i != 8; ++i) hashByte(hash, static_cast<unsigned char>(size >> (i * 8)));
    if (text)
        for (std::uint64_t i = 0; i < size; ++i) hashByte(hash, static_cast<unsigned char>(text[i]));
}
static void hashUnsigned(ProgramBinaryHash& hash, unsigned value)
{
    for (unsigned i = 0; i != 4; ++i) hashByte(hash, static_cast<unsigned char>(value >> (i * 8)));
}
static ProgramBinaryHash programBinaryHash(const Program* vs, const Program* fs, bool alphaTest)
{
    ProgramBinaryHash hash{UINT64_C(14695981039346656037), UINT64_C(7809847782465536322)};
    hashString(hash, reinterpret_cast<const char*>(glGetString(GL_VENDOR)));
    hashString(hash, reinterpret_cast<const char*>(glGetString(GL_RENDERER)));
    hashString(hash, reinterpret_cast<const char*>(glGetString(GL_VERSION)));
    hashString(hash, vs->desc.msl.c_str());
    hashString(hash, fs ? fs->desc.msl.c_str() : "");
    hashUnsigned(hash, unsigned(vs->desc.inputs.size()));
    for (const auto& input : vs->desc.inputs) {
        hashUnsigned(hash, input.reg);
        hashUnsigned(hash, input.usage);
        hashUnsigned(hash, input.index);
    }
    hashByte(hash, alphaTest ? 1 : 0);
    return hash;
}
static std::string programBinaryPath(const Frame* f, const ProgramBinaryHash& hash)
{
    char name[48] = {};
    std::snprintf(name, sizeof(name), "%016llx%016llx.bin",
                  static_cast<unsigned long long>(hash.first), static_cast<unsigned long long>(hash.second));
    return f->programBinaryCacheDir + '/' + name;
}
static bool readProgramBinary(const std::string& path, const ProgramBinaryHash& hash, GLenum& format,
                              std::vector<unsigned char>& binary)
{
    std::FILE* file = std::fopen(path.c_str(), "rb");
    if (!file) return false;
    std::uint32_t magic = 0, size = 0;
    std::uint64_t hash1 = 0, hash2 = 0;
    bool valid = std::fread(&magic, sizeof(magic), 1, file) == 1 &&
                 std::fread(&hash1, sizeof(hash1), 1, file) == 1 &&
                 std::fread(&hash2, sizeof(hash2), 1, file) == 1 &&
                 std::fread(&format, sizeof(format), 1, file) == 1 &&
                 std::fread(&size, sizeof(size), 1, file) == 1 &&
                 magic == kProgramBinaryMagic && hash1 == hash.first && hash2 == hash.second &&
                 size > 0 && size <= kMaximumProgramBinarySize;
    if (valid) {
        binary.resize(size);
        valid = std::fread(binary.data(), 1, size, file) == size && std::fgetc(file) == EOF && !std::ferror(file);
    }
    std::fclose(file);
    if (!valid) binary.clear();
    return valid;
}
static bool loadProgramBinary(GLuint program, GLenum format, const std::vector<unsigned char>& binary)
{
    while (glGetError() != GL_NO_ERROR) {}
    glProgramBinary(program, format, binary.data(), GLsizei(binary.size()));
    GLint linked = GL_FALSE;
    glGetProgramiv(program, GL_LINK_STATUS, &linked);
    bool valid = linked == GL_TRUE;
    for (GLenum error = glGetError(); error != GL_NO_ERROR; error = glGetError()) valid = false;
    return valid;
}
static void writeProgramBinary(const std::string& path, const ProgramBinaryHash& hash, GLenum format,
                               const std::vector<unsigned char>& binary)
{
    if (binary.empty() || binary.size() > kMaximumProgramBinarySize) return;
    const std::string temporary = path + ".tmp";
    std::FILE* file = std::fopen(temporary.c_str(), "wb");
    if (!file) return;
    const std::uint32_t magic = kProgramBinaryMagic, size = std::uint32_t(binary.size());
    bool written = std::fwrite(&magic, sizeof(magic), 1, file) == 1 &&
                   std::fwrite(&hash.first, sizeof(hash.first), 1, file) == 1 &&
                   std::fwrite(&hash.second, sizeof(hash.second), 1, file) == 1 &&
                   std::fwrite(&format, sizeof(format), 1, file) == 1 &&
                   std::fwrite(&size, sizeof(size), 1, file) == 1 &&
                   std::fwrite(binary.data(), 1, binary.size(), file) == binary.size();
    if (std::fflush(file) != 0) written = false;
    if (std::fclose(file) != 0) written = false;
    if (!written || std::rename(temporary.c_str(), path.c_str()) != 0) std::remove(temporary.c_str());
}
static void saveProgramBinary(Frame* f, GLuint program, const ProgramBinaryHash& hash)
{
    GLint length = 0;
    glGetProgramiv(program, GL_PROGRAM_BINARY_LENGTH, &length);
    if (length <= 0 || std::uint32_t(length) > kMaximumProgramBinarySize) return;
    std::vector<unsigned char> binary(static_cast<std::size_t>(length), 0);
    GLsizei written = 0;
    GLenum format = 0;
    while (glGetError() != GL_NO_ERROR) {}
    glGetProgramBinary(program, length, &written, &format, binary.data());
    bool valid = written > 0 && std::uint32_t(written) <= kMaximumProgramBinarySize;
    for (GLenum error = glGetError(); error != GL_NO_ERROR; error = glGetError()) valid = false;
    if (!valid) return;
    if (std::find(f->programBinaryFormats.begin(), f->programBinaryFormats.end(), format) == f->programBinaryFormats.end()) return;
    binary.resize(std::size_t(written));
    writeProgramBinary(programBinaryPath(f, hash), hash, format, binary);
}
static Linked* link(Frame* f, const Program* vs, Program* fs, bool alphaTest, std::string& error)
{
    const ProgramKey key{vs, fs, alphaTest};
    if (f->recentProgram && f->recentProgramKey == key) {
        if (!f->recentProgram->program) error = "program link failed earlier";
        return f->recentProgram->program ? f->recentProgram : nullptr;
    }
    auto it = f->programs.find(key);
    if (it != f->programs.end()) {
        f->recentProgramKey = key;
        f->recentProgram = &it->second;
        if (!it->second.program) error = "program link failed earlier";
        return it->second.program ? &it->second : nullptr;
    }
    GLuint fragmentShader = fs ? (!alphaTest && fs->noAlphaTestShader ? fs->noAlphaTestShader : fs->shader) : f->emptyFragment;
    Linked l;
    l.program = glCreateProgram();
    glProgramParameteri(l.program, GL_PROGRAM_BINARY_RETRIEVABLE_HINT, GL_TRUE);
    bool binaryLoaded = false;
    ProgramBinaryHash binaryHash{};
    std::string binaryPath;
    if (f->programBinaryCache) {
        binaryHash = programBinaryHash(vs, fs, alphaTest);
        binaryPath = programBinaryPath(f, binaryHash);
        GLenum format = 0;
        std::vector<unsigned char> binary;
        const bool cachedBinaryValid = readProgramBinary(binaryPath, binaryHash, format, binary);
        const bool formatSupported = std::find(f->programBinaryFormats.begin(), f->programBinaryFormats.end(), format) !=
                                     f->programBinaryFormats.end();
        if (cachedBinaryValid && formatSupported) {
            binaryLoaded = loadProgramBinary(l.program, format, binary);
            if (!binaryLoaded) {
                std::remove(binaryPath.c_str());
                glDeleteProgram(l.program);
                l.program = glCreateProgram();
                glProgramParameteri(l.program, GL_PROGRAM_BINARY_RETRIEVABLE_HINT, GL_TRUE);
            }
        } else {
            std::remove(binaryPath.c_str());
        }
    }
    GLint ok = 0;
    if (!binaryLoaded) {
        if (!f->emptyFragment) {
            f->emptyFragment = glCreateShader(GL_FRAGMENT_SHADER);
            const char* src = "#version 300 es\nprecision highp float;\nlayout(location = 0) out highp vec4 bf2_unused;\nvoid main() { bf2_unused = vec4(0.0); }\n";
            glShaderSource(f->emptyFragment, 1, &src, nullptr);
            glCompileShader(f->emptyFragment);
        }
        glAttachShader(l.program, vs->shader);
        glAttachShader(l.program, fs ? fragmentShader : f->emptyFragment);
        for (const auto& in : vs->desc.inputs) glBindAttribLocation(l.program, in.reg, ("bf2_in" + std::to_string(in.reg)).c_str());
        glLinkProgram(l.program);
        glGetProgramiv(l.program, GL_LINK_STATUS, &ok);
    } else {
        ok = GL_TRUE;
    }
    if (!ok) {
        char info[4096] = {};
        glGetProgramInfoLog(l.program, sizeof(info) - 1, nullptr, info);
        error = std::string("link: ") + info;
        glesLog("program link failed: %s\n---- vertex\n%s\n---- pixel\n%s", info, vs->desc.msl.c_str(), fs ? fs->desc.msl.c_str() : "(none)");
        glDeleteProgram(l.program);
        l.program = 0;
        auto inserted = f->programs.emplace(key, l).first;
        f->recentProgramKey = key;
        f->recentProgram = &inserted->second;
        return nullptr;
    }
    if (!binaryLoaded && f->programBinaryCache) saveProgramBinary(f, l.program, binaryHash);
    auto loc = [&](const char* n) { return glGetUniformLocation(l.program, n); };
    l.vf = loc("vs_uniforms_vec4"); l.vi = loc("vs_uniforms_ivec4"); l.vb = loc("vs_uniforms_bool");
    l.pf = loc("ps_uniforms_vec4"); l.pi = loc("ps_uniforms_ivec4"); l.pb = loc("ps_uniforms_bool");
    l.fixup = loc("bf2_fixup"); l.bgra = loc("bf2_bgra"); l.alpha = loc("bf2_alpha"); l.factor = loc("bf2_factor"); l.fog = loc("bf2_fog");
    useProgram(f, l.program);
    // MojoShader's VPOS reads gl_FragCoord.y * vposFlip.x + vposFlip.y: rows are stored top first already.
    if (const GLint vp = loc("vposFlip"); vp >= 0) glUniform2f(vp, 1.0f, 0.0f);
    for (const auto& s : vs->desc.samplers) {
        const GLint at = loc(("vs_s" + std::to_string(s.slot)).c_str());
        if (at >= 0) glUniform1i(at, GLint(16 + s.slot));
    }
    if (fs)
        for (const auto& s : fs->desc.samplers) {
            const GLint at = loc(("ps_s" + std::to_string(s.slot)).c_str());
            if (at >= 0) glUniform1i(at, GLint(s.slot));
        }
    glCheck("link");
    auto inserted = f->programs.emplace(key, l).first;
    f->recentProgramKey = key;
    f->recentProgram = &inserted->second;
    return f->recentProgram;
}
// Constants arrive packed as Device's packUniforms lays them out: vec4 floats, ivec4 ints, one byte per bool.
static void constants(const Program* p, Linked* l, bool vertex, const std::vector<std::uint8_t>& bytes)
{
    GLint f = vertex ? l->vf : l->pf;
    GLint i = vertex ? l->vi : l->pi;
    GLint b = vertex ? l->vb : l->pb;
    auto& floats = vertex ? l->vsFloats : l->psFloats;
    auto& ints = vertex ? l->vsInts : l->psInts;
    auto& bools = vertex ? l->vsBools : l->psBools;
    bool& floatsKnown = vertex ? l->vsFloatsKnown : l->psFloatsKnown;
    bool& intsKnown = vertex ? l->vsIntsKnown : l->psIntsKnown;
    bool& boolsKnown = vertex ? l->vsBoolsKnown : l->psBoolsKnown;
    std::size_t at = 0;
    const std::size_t floatBytes = std::size_t(p->floats) * 16u;
    if (p->floats && f >= 0 && bytes.size() >= at + floatBytes) {
        const auto* data = bytes.data() + at;
        if (!floatsKnown || floats.size() != floatBytes || std::memcmp(floats.data(), data, floatBytes)) {
            glUniform4fv(f, GLsizei(p->floats), reinterpret_cast<const GLfloat*>(data));
            floats.assign(data, data + floatBytes);
            floatsKnown = true;
        }
    }
    at += p->floats * 16u;
    const std::size_t intBytes = std::size_t(p->ints) * 16u;
    if (p->ints && i >= 0 && bytes.size() >= at + intBytes) {
        const auto* data = bytes.data() + at;
        if (!intsKnown || ints.size() != intBytes || std::memcmp(ints.data(), data, intBytes)) {
            glUniform4iv(i, GLsizei(p->ints), reinterpret_cast<const GLint*>(data));
            ints.assign(data, data + intBytes);
            intsKnown = true;
        }
    }
    at += p->ints * 16u;
    if (p->bools && b >= 0 && bytes.size() >= at + p->bools) {
        const std::size_t boolBytes = std::min(p->bools, 16u);
        const auto* data = bytes.data() + at;
        if (!boolsKnown || bools.size() != boolBytes || std::memcmp(bools.data(), data, boolBytes)) {
            GLint v[16] = {};
            for (std::size_t k = 0; k < boolBytes; ++k) v[k] = data[k] != 0;
            glUniform1iv(b, GLsizei(boolBytes), v);
            bools.assign(data, data + boolBytes);
            boolsKnown = true;
        }
    }
}
static void uniform4(GLint location, const GLfloat value[4], GLfloat cached[4], bool& known)
{
    if (location < 0 || (known && std::memcmp(value, cached, sizeof(GLfloat) * 4) == 0)) return;
    glUniform4fv(location, 1, value);
    std::memcpy(cached, value, sizeof(GLfloat) * 4);
    known = true;
}
static void uniformFog(Linked* l, GLint location, const GLfloat value[8])
{
    if (location < 0 || (l->fogKnown && std::memcmp(value, l->fogValue, sizeof(GLfloat) * 8) == 0)) return;
    glUniform4fv(location, 2, value);
    std::memcpy(l->fogValue, value, sizeof(GLfloat) * 8);
    l->fogKnown = true;
}
static void uniformInt(Linked* l, GLint location, GLint value)
{
    if (location < 0 || (l->bgraKnown && l->bgraValue == value)) return;
    glUniform1i(location, value);
    l->bgraValue = value;
    l->bgraKnown = true;
}
static GLuint sampler(Frame* f, const SamplerMapping& m, bool mipmapped, SamplerKey& key)
{
    key = {};
    std::copy(m.address, m.address + 3, key.address);
    key.minFilter = m.minFilter; key.magFilter = m.magFilter; key.mipFilter = m.mipFilter;
    key.border = m.border; key.mipmapped = mipmapped;
    std::memcpy(&key.minLodBits, &m.minLod, sizeof(key.minLodBits));
    auto it = f->samplers.find(key);
    if (it != f->samplers.end()) return it->second;
    GLuint s = 0;
    glGenSamplers(1, &s);
    glSamplerParameteri(s, GL_TEXTURE_WRAP_S, GLint(m.address[0]));
    glSamplerParameteri(s, GL_TEXTURE_WRAP_T, GLint(m.address[1]));
    glSamplerParameteri(s, GL_TEXTURE_WRAP_R, GLint(m.address[2]));
    glSamplerParameteri(s, GL_TEXTURE_MAG_FILTER, GLint(m.magFilter));
    GLenum minf = m.minFilter;
    if (mipmapped && m.mipFilter == 1) minf = m.minFilter == GL_NEAREST ? GL_NEAREST_MIPMAP_NEAREST : GL_LINEAR_MIPMAP_NEAREST;
    if (mipmapped && m.mipFilter == 2) minf = m.minFilter == GL_NEAREST ? GL_NEAREST_MIPMAP_NEAREST : GL_LINEAR_MIPMAP_NEAREST;
    glSamplerParameteri(s, GL_TEXTURE_MIN_FILTER, GLint(minf));
    glSamplerParameterf(s, GL_TEXTURE_MIN_LOD, m.minLod);
    const float border[4] = {((m.border >> 16) & 255) / 255.0f, ((m.border >> 8) & 255) / 255.0f, (m.border & 255) / 255.0f,
                             (m.border >> 24) / 255.0f};
    glSamplerParameterfv(s, GL_TEXTURE_BORDER_COLOR, border);
    f->samplers[key] = s;
    return s;
}
static void bindTextures(Frame* f, const DrawCall& c, const Program* p)
{
    for (const auto& s : p->desc.samplers) {
        const unsigned index = p->desc.vertex ? 17 + s.slot : s.slot;
        const unsigned unit = p->desc.vertex ? 16 + s.slot : s.slot;
        if (index >= 21) continue;
        const Texture* t = c.textures[index];
        const GLenum target = s.kind == 1 ? GL_TEXTURE_CUBE_MAP : s.kind == 2 ? GL_TEXTURE_3D : GL_TEXTURE_2D;
        const bool fits = t && t->target == target;
        activeTexture(f, GL_TEXTURE0 + unit);
        bindTexture(f, target, fits ? t->id : f->unbound[s.kind == 1 ? 1 : s.kind == 2 ? 2 : 0]);
        SamplerKey key{};
        const GLuint samplerId = sampler(f, c.state.sampler[index], fits && t->levels > 1, key);
        bindSampler(f, unit, samplerId, key);
    }
}
static bool attribute(unsigned type, GLint& size, GLenum& gltype, GLboolean& normalized)
{
    normalized = GL_FALSE;
    switch (type) {
    case 0: size = 1; gltype = GL_FLOAT; return true;
    case 1: size = 2; gltype = GL_FLOAT; return true;
    case 2: size = 3; gltype = GL_FLOAT; return true;
    case 3: size = 4; gltype = GL_FLOAT; return true;
    case 4: size = 4; gltype = GL_UNSIGNED_BYTE; normalized = GL_TRUE; return true; // D3DCOLOR: B,G,R,A, swapped in the shader
    case 5: size = 4; gltype = GL_UNSIGNED_BYTE; return true;
    case 6: size = 2; gltype = GL_SHORT; return true;
    case 7: size = 4; gltype = GL_SHORT; return true;
    case 8: size = 4; gltype = GL_UNSIGNED_BYTE; normalized = GL_TRUE; return true;
    case 9: size = 2; gltype = GL_SHORT; normalized = GL_TRUE; return true;
    case 10: size = 4; gltype = GL_SHORT; normalized = GL_TRUE; return true;
    case 11: size = 2; gltype = GL_UNSIGNED_SHORT; normalized = GL_TRUE; return true;
    case 12: size = 4; gltype = GL_UNSIGNED_SHORT; normalized = GL_TRUE; return true;
    case 15: size = 2; gltype = GL_HALF_FLOAT; return true;
    case 16: size = 4; gltype = GL_HALF_FLOAT; return true;
    default: return false;
    }
}

// ------------------------------------------------------------------------------------------ occlusion
// OpenGL ES answers whether any sample passed, not how many: a visible draw counts as a 64x64 block.
Occlusion* createOcclusion(Frame* f)
{
    auto* o = new Occlusion;
    o->frame = f;
    return o;
}
static void dropQueries(Occlusion* o)
{
    if (o->frame && o->frame->counting == o) stopCounting(o->frame);
    if (o->frame) {
        for (GLuint q : o->queries) {
            if (o->frame->freeQueries.size() < 16) o->frame->freeQueries.push_back(q);
            else glDeleteQueries(1, &q);
        }
    } else if (!o->queries.empty()) {
        glDeleteQueries(GLsizei(o->queries.size()), o->queries.data());
    }
    o->queries.clear();
}
void destroyOcclusion(Occlusion* o)
{
    if (!o) return;
    dropQueries(o);
    delete o;
}
void occlusionBegin(Occlusion* o) { dropQueries(o); }
int occlusionResult(Frame* f, Occlusion* o, bool flush, std::uint64_t& samples)
{
    if (f->counting == o) stopCounting(f);
    samples = 0;
    // The renderer stamps a result with the frame it reads it in, not the frame it measured
    // (Geom/SkyDome.cpp queryReadOcclusionResult), and culls terrain patches that report nothing
    // (QuadPatch.cpp TerrainCuller::filterOccluded). A tiled GPU answers two or three frames late, so
    // a patch hidden then would be culled now as it comes into view: terrain near the player blinks
    // out while walking and turning. A result older than the last frame counts as visible.
    const bool stale = !o->queries.empty() && f->frames > o->issued + 1;
    for (GLuint q : o->queries) {
        GLuint ready = 0;
        glGetQueryObjectuiv(q, GL_QUERY_RESULT_AVAILABLE, &ready);
        if (!ready) return 0;
    }
    for (GLuint q : o->queries) {
        GLuint any = 0;
        glGetQueryObjectuiv(q, GL_QUERY_RESULT, &any);
        if (any) samples += 4096;
    }
    if (stale && !samples) samples = 4096;
    return 1;
}

// ------------------------------------------------------------------------------------------ draw
bool draw(Frame* f, const DrawCall& c, std::string& error)
{
    if (g_appPaused.load(std::memory_order_relaxed)) return true;
    if (!c.vertex || !c.vertex->shader) { error = "vertex shader: " + (c.vertex ? c.vertex->error : std::string("missing")); return false; }
    const auto& s = c.state;
    Program* fragment = c.fragment;
    if (fragment && !fragment->shader) { error = "pixel shader: " + fragment->error; return false; }
    Linked* l = link(f, c.vertex, fragment, s.alphaTest, error);
    if (!l) return false;

    // occlusion: one ANY_SAMPLES_PASSED query per run of draws counted for the same D3D query
    if (c.occlusion != f->counting) {
        stopCounting(f);
        if (c.occlusion) {
            GLuint q = 0;
            if (f->freeQueries.empty()) glGenQueries(1, &q);
            else {
                q = f->freeQueries.back();
                f->freeQueries.pop_back();
            }
            if (c.occlusion->queries.empty()) c.occlusion->issued = f->frames;
            c.occlusion->queries.push_back(q);
            glBeginQuery(GL_ANY_SAMPLES_PASSED, q);
            f->counting = c.occlusion;
        }
    }

    framebuffer(f, c.color, c.colorLevel, c.colorSlice, c.depth, c.depthLevel, c.depthSlice);
    viewportState(f, GLint(c.viewport[0]), GLint(c.viewport[1]), GLsizei(c.viewport[2]), GLsizei(c.viewport[3]));
    depthRangeState(f, float(c.viewport[4]), float(c.viewport[5]));
    scissorEnabled(f, true);
    scissorRect(f, GLint(c.scissor[0]), GLint(c.scissor[1]), GLsizei(c.scissor[2]), GLsizei(c.scissor[3]));
    colorMask(f, (s.colorMask & 8) != 0, (s.colorMask & 4) != 0, (s.colorMask & 2) != 0, (s.colorMask & 1) != 0);
    if (s.blend) {
        blendEnabled(f, true);
        blendFunction(f, s.srcRGB, s.dstRGB, s.srcAlpha, s.dstAlpha);
        blendEquation(f, s.blendRGB, s.blendAlpha);
        blendColor(f, s.blendColor);
    } else blendEnabled(f, false);
    if (c.depth) {
        depthTestEnabled(f, true);
        depthFunction(f, s.depthCompare);
        depthWrite(f, s.depthWrite ? GL_TRUE : GL_FALSE);
    } else depthTestEnabled(f, false);
    if (s.stencil && c.depth && c.depth->gl.stencil) {
        stencilEnabled(f, true);
        // after the y flip D3D's clockwise front faces are OpenGL's counter-clockwise front faces
        stencilFunction(f, GL_FRONT, s.front.compare, GLint(s.stencilRef), s.stencilReadMask);
        stencilFunction(f, GL_BACK, s.back.compare, GLint(s.stencilRef), s.stencilReadMask);
        stencilOperation(f, GL_FRONT, s.front.fail, s.front.depthFail, s.front.pass);
        stencilOperation(f, GL_BACK, s.back.fail, s.back.depthFail, s.back.pass);
        stencilWriteMask(f, s.stencilWriteMask);
    } else stencilEnabled(f, false);
    cullState(f, s.cull);
    polygonOffset(f, s.depthBias != 0 || s.slopeBias != 0, s.slopeBias, s.depthBias * c.depthBiasUnits);

    useProgram(f, l->program);
    constants(c.vertex, l, true, c.vertexConstants);
    uniform4(l->fixup, c.vertexFixup, l->fixupValue, l->fixupKnown);
    if (fragment) {
        constants(fragment, l, false, c.fragmentConstants);
        uniform4(l->alpha, c.fragmentAlpha, l->alphaValue, l->alphaKnown);
        uniform4(l->factor, c.fragmentFactor, l->factorValue, l->factorKnown);
        uniformFog(l, l->fog, c.fragmentFog);
    }
    bindTextures(f, c, c.vertex);
    if (fragment) bindTextures(f, c, fragment);

    // vertex inputs: each shader input register reads the declaration element of its usage/index
    bindVertexArray(f);
    GLint bgra = 0;
    bool uploaded[16] = {};
    unsigned enabled = 0;
    for (const auto& in : c.vertex->desc.inputs) {
        if (in.reg >= 16) continue;
        const VertexElement* e = nullptr;
        if (c.layout)
            for (const auto& x : c.layout->elements)
                if (x.usage == in.usage && x.index == in.index) { e = &x; break; }
        GLint size = 4;
        GLenum type = GL_FLOAT;
        GLboolean normalized = GL_FALSE;
        const DrawStream* st = e ? &c.streams[e->stream] : nullptr;
        if (!e || !attribute(e->type, size, type, normalized) || (!st->buffer && !st->bytes)) {
            glVertexAttrib4f(in.reg, 0, 0, 0, 1);
            continue;
        }
        std::uintptr_t offset = e->offset;
        if (st->buffer) {
            sync(f, st->buffer, GL_ARRAY_BUFFER);
            offset += st->offset;
        } else {
            bindBuffer(f, GL_ARRAY_BUFFER, f->scratchVbo[e->stream]);
            if (!uploaded[e->stream]) glBufferData(GL_ARRAY_BUFFER, GLsizeiptr(st->length), st->bytes, GL_STREAM_DRAW);
            uploaded[e->stream] = true;
        }
        vertexAttribEnabled(f, in.reg, true);
        glVertexAttribPointer(in.reg, size, type, normalized, GLsizei(st->stride), reinterpret_cast<const void*>(offset));
        if (e->type == 4) bgra |= GLint(1) << in.reg;
        enabled |= 1u << in.reg;
    }
    for (unsigned r = 0; r < 16; ++r)
        if (!(enabled & (1u << r))) vertexAttribEnabled(f, r, false);
    f->enabledAttribsKnown = true;
    uniformInt(l, l->bgra, bgra);

    static const GLenum modes[] = {GL_POINTS, GL_POINTS, GL_LINES, GL_LINE_STRIP, GL_TRIANGLES, GL_TRIANGLE_STRIP};
    if (c.primitive < 1 || c.primitive > 5) { error = "primitive type"; return false; }
    const GLenum mode = modes[c.primitive];
    if (!c.indexSize) glDrawArrays(mode, GLint(c.first), GLsizei(c.count));
    else {
        const GLenum type = c.indexSize == 2 ? GL_UNSIGNED_SHORT : GL_UNSIGNED_INT;
        std::uintptr_t offset = 0;
        if (c.indexBuffer) {
            sync(f, c.indexBuffer, GL_ELEMENT_ARRAY_BUFFER);
            offset = c.indexOffset;
        } else {
            bindBuffer(f, GL_ELEMENT_ARRAY_BUFFER, f->scratchIbo);
            glBufferData(GL_ELEMENT_ARRAY_BUFFER, GLsizeiptr(c.indexLength), c.indexBytes, GL_STREAM_DRAW);
        }
        if (c.baseVertex) glDrawElementsBaseVertex(mode, GLsizei(c.count), type, reinterpret_cast<const void*>(offset), c.baseVertex);
        else glDrawElements(mode, GLsizei(c.count), type, reinterpret_cast<const void*>(offset));
    }
    glCheck("draw");
    return true;
}

} // namespace bf2metal

extern "C" void bf2GlesGetPerfStats(int* fpsX10, int* frameMsX10)
{
    if (fpsX10) *fpsX10 = bf2metal::g_perfFpsX10.load(std::memory_order_relaxed);
    if (frameMsX10) *frameMsX10 = bf2metal::g_perfFrameMsX10.load(std::memory_order_relaxed);
}

extern "C" void bf2GlesSetAppPaused(bool paused)
{
    bf2metal::g_appPaused.store(paused, std::memory_order_relaxed);
    bf2metal::g_perfReset.store(true, std::memory_order_relaxed);
}
