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
#include <array>
#include <atomic>
#include <cmath>
#include <cerrno>
#include <cstdarg>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <ctime>
#include <deque>
#include <map>
#include <set>
#include <string>
#include <thread>
#include <tuple>
#include <vector>
#include <sys/stat.h>

namespace bf2metal {

static std::atomic<bool> g_appPaused{false};
static std::atomic<bool> g_perfReset{false};
static std::atomic<int> g_perfFpsX10{0};
static std::atomic<int> g_perfFrameMsX10{0};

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
// Block rows [firstRow, endRow) into `out`: RGBA8, or RGB5_A1 (GL_UNSIGNED_SHORT_5_5_5_1) when `rgb5a1`.
static void decodeBlockRows(unsigned f, const unsigned char* src, unsigned pitch, unsigned width, unsigned height, bool rgb5a1,
                            unsigned char* out, unsigned firstRow, unsigned endRow)
{
    const unsigned bw = (width + 3) / 4, size = formatBytes(f), texel = rgb5a1 ? 2 : 4;
    unsigned char px[16][4];
    for (unsigned by = firstRow; by < endRow; ++by)
        for (unsigned bx = 0; bx < bw; ++bx) {
            decodeBlock(f, src + std::size_t(by) * pitch + std::size_t(bx) * size, px);
            for (unsigned y = 0; y < 4; ++y)
                for (unsigned x = 0; x < 4; ++x) {
                    const unsigned X = bx * 4 + x, Y = by * 4 + y;
                    if (X >= width || Y >= height) continue;
                    unsigned char* o = out + (std::size_t(Y) * width + X) * texel;
                    const unsigned char* p = px[y * 4 + x];
                    if (rgb5a1) {
                        const std::uint16_t v = std::uint16_t(((p[0] >> 3) << 11) | ((p[1] >> 3) << 6) | ((p[2] >> 3) << 1) | (p[3] >> 7));
                        std::memcpy(o, &v, 2);
                    } else {
                        std::memcpy(o, p, 4);
                    }
                }
        }
}
// A DXT image -> RGBA8 or RGB5_A1. Textures of 256x256 and more are split by block rows over up to four
// threads: a phone unpacks every texture of a level while it loads (Mali has no S3TC), and streamed ones
// mid-game, on one core before. The uploading thread decodes the first part itself and joins the rest.
static void decodeBlocks(unsigned f, const unsigned char* src, unsigned pitch, unsigned width, unsigned height, bool rgb5a1,
                         std::vector<unsigned char>& rgba)
{
    rgba.resize(std::size_t(width) * height * (rgb5a1 ? 2 : 4));
    const unsigned bh = (height + 3) / 4;
    static const unsigned cores = std::max(1u, std::min(4u, std::thread::hardware_concurrency()));
    const unsigned threads = std::size_t(width) * height >= 256u * 256u ? std::min(cores, bh) : 1u;
    if (threads <= 1) {
        decodeBlockRows(f, src, pitch, width, height, rgb5a1, rgba.data(), 0, bh);
        return;
    }
    const unsigned step = (bh + threads - 1) / threads;
    std::vector<std::thread> helpers;
    for (unsigned t = 1; t < threads; ++t) {
        const unsigned first = t * step, end = std::min(bh, first + step);
        if (first < end) helpers.emplace_back(decodeBlockRows, f, src, pitch, width, height, rgb5a1, rgba.data(), first, end);
    }
    decodeBlockRows(f, src, pitch, width, height, rgb5a1, rgba.data(), 0, std::min(bh, step));
    for (std::thread& helper : helpers) helper.join();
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

// ------------------------------------------------------------------------------------------ GL state cache
// What the context is known to hold. Every state call of this file goes through these functions, so a value
// that is already set is not sent to the driver again: D3D9 draws describe their whole state, and sending all
// of it was 60-100 driver calls per draw (Project Reality draws over a thousand objects a frame).
// BF2_GLES_NO_CACHE=1 sends everything, to compare. DrawStats counts for the [perf] log line.
struct DrawStats { double draws = 0, triangles = 0, programs = 0, constants = 0, textures = 0, bytes = 0; };
static DrawStats gStats;
namespace gs {
static bool gOff = false;
struct Attrib { GLuint buffer = 0; GLint size = 0; GLenum type = 0; GLboolean normalized = 0; GLsizei stride = 0; std::uintptr_t offset = 0; };
struct Values {
    signed char caps[6];
    bool viewportKnown, depthRangeKnown, scissorKnown, blendFuncKnown, blendEqKnown, blendColorKnown, polygonKnown, activeKnown, programKnown,
         vaoKnown, arrayKnown, elementKnown, drawFboKnown, readFboKnown;
    GLint viewport[4]; float depthRange[2]; GLint scissor[4];
    int colorMask, depthMask; GLenum depthFunc, frontFace, cullFace; GLint stencilMask;
    GLenum blendFunc[4], blendEq[2]; float blendColor[4], polygon[2];
    GLuint stencil[2][6]; bool stencilKnown[2];
    unsigned active; GLuint program, vao, array, element, drawFbo, readFbo;
    GLuint texture[32][3]; bool textureKnown[32][3];
    GLuint sampler[32]; bool samplerKnown[32];
    signed char attribOn[16]; bool attribKnown[16], attribDefault[16]; Attrib attrib[16];
};
static Values v;
static void forget()
{
    v = Values{};
    std::fill(std::begin(v.caps), std::end(v.caps), -1);
    std::fill(std::begin(v.attribOn), std::end(v.attribOn), -1);
    v.colorMask = v.depthMask = -1;
    v.stencilMask = -1;
}
static bool same(bool known) { return known && !gOff; }
static void capability(GLenum cap, bool on)
{
    int i = 0;
    switch (cap) {
    case GL_BLEND: i = 0; break; case GL_DEPTH_TEST: i = 1; break; case GL_STENCIL_TEST: i = 2; break;
    case GL_CULL_FACE: i = 3; break; case GL_POLYGON_OFFSET_FILL: i = 4; break; default: i = 5; break; // GL_SCISSOR_TEST
    }
    if (same(v.caps[i] == (on ? 1 : 0))) return;
    v.caps[i] = on ? 1 : 0;
    on ? glEnable(cap) : glDisable(cap);
}
static void viewport(GLint x, GLint y, GLsizei w, GLsizei h)
{
    const GLint n[4] = {x, y, w, h};
    if (same(v.viewportKnown && !std::memcmp(n, v.viewport, sizeof n))) return;
    std::memcpy(v.viewport, n, sizeof n); v.viewportKnown = true;
    glViewport(x, y, w, h);
}
static void depthRange(float a, float b)
{
    if (same(v.depthRangeKnown && v.depthRange[0] == a && v.depthRange[1] == b)) return;
    v.depthRange[0] = a; v.depthRange[1] = b; v.depthRangeKnown = true;
    glDepthRangef(a, b);
}
static void scissor(GLint x, GLint y, GLsizei w, GLsizei h)
{
    const GLint n[4] = {x, y, w, h};
    if (same(v.scissorKnown && !std::memcmp(n, v.scissor, sizeof n))) return;
    std::memcpy(v.scissor, n, sizeof n); v.scissorKnown = true;
    glScissor(x, y, w, h);
}
static void colorMask(bool r, bool g, bool b, bool a)
{
    const int n = (r ? 1 : 0) | (g ? 2 : 0) | (b ? 4 : 0) | (a ? 8 : 0);
    if (same(v.colorMask == n)) return;
    v.colorMask = n;
    glColorMask(r, g, b, a);
}
static void depthMask(bool on) { if (same(v.depthMask == int(on))) return; v.depthMask = int(on); glDepthMask(on ? GL_TRUE : GL_FALSE); }
static void depthFunc(GLenum f) { if (same(v.depthFunc == f)) return; v.depthFunc = f; glDepthFunc(f); }
static void frontFace(GLenum f) { if (same(v.frontFace == f)) return; v.frontFace = f; glFrontFace(f); }
static void cullFace(GLenum f) { if (same(v.cullFace == f)) return; v.cullFace = f; glCullFace(f); }
static void stencilMask(GLuint m) { if (same(v.stencilMask == GLint(m & 0xff))) return; v.stencilMask = GLint(m & 0xff); glStencilMask(m); }
static void blendFunc(GLenum a, GLenum b, GLenum c, GLenum d)
{
    const GLenum n[4] = {a, b, c, d};
    if (same(v.blendFuncKnown && !std::memcmp(n, v.blendFunc, sizeof n))) return;
    std::memcpy(v.blendFunc, n, sizeof n); v.blendFuncKnown = true;
    glBlendFuncSeparate(a, b, c, d);
}
static void blendEquation(GLenum a, GLenum b)
{
    if (same(v.blendEqKnown && v.blendEq[0] == a && v.blendEq[1] == b)) return;
    v.blendEq[0] = a; v.blendEq[1] = b; v.blendEqKnown = true;
    glBlendEquationSeparate(a, b);
}
static void blendColor(const float* c)
{
    if (same(v.blendColorKnown && !std::memcmp(c, v.blendColor, sizeof v.blendColor))) return;
    std::memcpy(v.blendColor, c, sizeof v.blendColor); v.blendColorKnown = true;
    glBlendColor(c[0], c[1], c[2], c[3]);
}
static void polygonOffset(float a, float b)
{
    if (same(v.polygonKnown && v.polygon[0] == a && v.polygon[1] == b)) return;
    v.polygon[0] = a; v.polygon[1] = b; v.polygonKnown = true;
    glPolygonOffset(a, b);
}
static void stencil(int side, GLenum func, GLint ref, GLuint mask, GLenum fail, GLenum depthFail, GLenum pass)
{
    const GLuint n[6] = {func, GLuint(ref), mask, fail, depthFail, pass};
    if (same(v.stencilKnown[side] && !std::memcmp(n, v.stencil[side], sizeof n))) return;
    std::memcpy(v.stencil[side], n, sizeof n); v.stencilKnown[side] = true;
    const GLenum face = side ? GL_BACK : GL_FRONT;
    glStencilFuncSeparate(face, func, ref, mask);
    glStencilOpSeparate(face, fail, depthFail, pass);
}
static void useProgram(GLuint p) { if (same(v.programKnown && v.program == p)) return; v.program = p; v.programKnown = true; ++gStats.programs; glUseProgram(p); }
static void active(unsigned unit) { if (same(v.activeKnown && v.active == unit)) return; v.active = unit; v.activeKnown = true; glActiveTexture(GL_TEXTURE0 + unit); }
static unsigned slotOf(GLenum target) { return target == GL_TEXTURE_CUBE_MAP ? 1 : target == GL_TEXTURE_3D ? 2 : 0; }
static void texture(unsigned unit, GLenum target, GLuint id)
{
    const unsigned k = slotOf(target);
    if (same(v.textureKnown[unit][k] && v.texture[unit][k] == id)) return;
    active(unit);
    v.texture[unit][k] = id; v.textureKnown[unit][k] = true;
    ++gStats.textures;
    glBindTexture(target, id);
}
// For uploads and storage: unit 0, as the calls that follow act on the active unit's texture.
static void textureForEdit(GLenum target, GLuint id) { active(0); texture(0, target, id); }
static void bindSampler(unsigned unit, GLuint id)
{
    if (same(v.samplerKnown[unit] && v.sampler[unit] == id)) return;
    v.sampler[unit] = id; v.samplerKnown[unit] = true;
    glBindSampler(unit, id);
}
static void framebuffer(GLenum target, GLuint id)
{
    const bool draw = target != GL_READ_FRAMEBUFFER, read = target != GL_DRAW_FRAMEBUFFER;
    if (same((!draw || (v.drawFboKnown && v.drawFbo == id)) && (!read || (v.readFboKnown && v.readFbo == id)))) return;
    if (draw) { v.drawFbo = id; v.drawFboKnown = true; }
    if (read) { v.readFbo = id; v.readFboKnown = true; }
    glBindFramebuffer(target, id);
}
static void vertexArray(GLuint id) { if (same(v.vaoKnown && v.vao == id)) return; v.vao = id; v.vaoKnown = true; glBindVertexArray(id); }
static void buffer(GLenum target, GLuint id)
{
    GLuint& at = target == GL_ELEMENT_ARRAY_BUFFER ? v.element : v.array;
    bool& known = target == GL_ELEMENT_ARRAY_BUFFER ? v.elementKnown : v.arrayKnown;
    if (same(known && at == id)) return;
    at = id; known = true;
    glBindBuffer(target, id);
}
static void attribOn(unsigned reg, bool on)
{
    if (same(v.attribOn[reg] == (on ? 1 : 0))) return;
    v.attribOn[reg] = on ? 1 : 0;
    on ? glEnableVertexAttribArray(reg) : glDisableVertexAttribArray(reg);
}
static void attribDefault(unsigned reg)
{
    if (same(v.attribDefault[reg])) return;
    v.attribDefault[reg] = true;
    glVertexAttrib4f(reg, 0, 0, 0, 1);
}
static void attribPointer(unsigned reg, GLuint id, GLint size, GLenum type, GLboolean normalized, GLsizei stride, std::uintptr_t offset)
{
    Attrib& a = v.attrib[reg];
    if (same(v.attribKnown[reg] && a.buffer == id && a.size == size && a.type == type && a.normalized == normalized && a.stride == stride &&
             a.offset == offset)) return;
    buffer(GL_ARRAY_BUFFER, id);
    a.buffer = id; a.size = size; a.type = type; a.normalized = normalized; a.stride = stride; a.offset = offset;
    v.attribKnown[reg] = true;
    glVertexAttribPointer(reg, size, type, normalized, stride, reinterpret_cast<const void*>(offset));
}
// A deleted object leaves the context's bindings, and its name may be given to a new one.
static void deletedTexture(GLuint id)
{
    for (auto& unit : v.textureKnown)
        for (bool& known : unit)
            if (v.texture[&unit - v.textureKnown][&known - unit] == id) known = false;
}
static void deletedBuffer(GLuint id)
{
    if (v.array == id) v.arrayKnown = false;
    if (v.element == id) v.elementKnown = false;
    for (unsigned r = 0; r < 16; ++r) if (v.attrib[r].buffer == id) v.attribKnown[r] = false;
}
static void deletedFramebuffer(GLuint id)
{
    if (v.drawFbo == id) v.drawFboKnown = false;
    if (v.readFbo == id) v.readFboKnown = false;
}
static void deletedProgram(GLuint id) { if (v.program == id) v.programKnown = false; }
} // namespace gs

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
// bytes is the processor's copy; a draw sends what was written since the last one. The engine appends a few
// hundred bytes at a time (a letter, a HUD picture) to buffers of a megabyte, with D3D's promise that nothing
// in use is overwritten: only those bytes go to OpenGL. A write without that promise sends the whole buffer,
// which glBufferData puts in new storage if the old one is in use.
struct Range {
    std::size_t from = 0, to = 0;
    bool empty() const { return from >= to; }
    void add(std::size_t a, std::size_t b) { if (empty()) { from = a; to = b; } else { from = std::min(from, a); to = std::max(to, b); } }
};
struct Buffer {
    std::vector<unsigned char> bytes;
    GLuint id = 0;
    bool whole = true, discarded = false; // send everything; take new storage before the next bytes
    Range written;                        // locked with a size
    Range open, openSent;                 // locked to the end, size unknown: draws send what they read of it
};
struct VertexLayout { std::vector<VertexElement> elements; };
struct Program {
    ProgramDesc desc;
    GLuint shader = 0;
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
    // the uniform values this program holds (a program keeps them): only changed ones are sent
    std::vector<std::uint8_t> vertexSent, fragmentSent;
    struct Small { bool known = false; float value[8] = {}; } fixupSent, alphaSent, factorSent, fogSent;
    int bgraSent = -1;
};
using FboKey = std::tuple<GLuint, unsigned, unsigned, GLuint, unsigned, unsigned>;
using SamplerKey = std::array<std::uint32_t, 10>; // address x3, min/mag/mip filter, anisotropy, min LOD bits, border, mipmapped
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
    std::map<std::pair<const Program*, const Program*>, Linked> programs;
    std::map<SamplerKey, GLuint> samplers;
    Occlusion* counting = nullptr;
    // the last draw's program pair and framebuffer, and each unit's last sampler: found without a map lookup
    const Program *lastVertex = nullptr, *lastFragment = nullptr;
    Linked* lastLinked = nullptr;
    struct { bool known = false; SamplerKey key{}; GLuint id = 0; } lastSampler[32];
    bool lastFboKnown = false;
    FboKey lastFboKey{};
    GLuint lastFbo = 0;
    unsigned long frames = 0;
    // event-query fences (submitFence), oldest first; ids at or below fenceDone have signalled
    std::deque<std::pair<std::uint64_t, GLsync>> fences;
    std::uint64_t fenceSerial = 0, fenceDone = 0;
};
static Frame* gFrame = nullptr; // the one device frame; textures and programs carry no frame pointer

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
    if (f->lastFboKnown && f->lastFboKey == key) { gs::framebuffer(GL_FRAMEBUFFER, f->lastFbo); return f->lastFbo; }
    f->lastFboKnown = true; f->lastFboKey = key;
    auto it = f->fbos.find(key);
    if (it != f->fbos.end()) { gs::framebuffer(GL_FRAMEBUFFER, it->second); return f->lastFbo = it->second; }
    GLuint fbo = 0;
    glGenFramebuffers(1, &fbo);
    gs::framebuffer(GL_FRAMEBUFFER, fbo);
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
    return f->lastFbo = fbo;
}
// A deleted texture's name may be reused: framebuffers that named it are dropped.
static void forgetTexture(Frame* f, GLuint id)
{
    if (!f || !id) return;
    f->lastFboKnown = false;
    for (auto it = f->fbos.begin(); it != f->fbos.end();) {
        if (std::get<0>(it->first) == id || std::get<3>(it->first) == id) {
            gs::deletedFramebuffer(it->second);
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
    gs::textureForEdit(t.target, t.id);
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
        if (t->id) { forgetTexture(f, t->id); gs::deletedTexture(t->id); glDeleteTextures(1, &t->id); t->id = 0; }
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
    if (t->id) { forgetTexture(gFrame, t->id); gs::deletedTexture(t->id); glDeleteTextures(1, &t->id); }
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
    gs::textureForEdit(target, id);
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
    gs::gOff = std::getenv("BF2_GLES_NO_CACHE") != nullptr;
    gs::forget();
    SDL_GL_SetSwapInterval(vsync ? 1 : 0);
    // the GPU and its driver for bug reports from other phones (GL_VERSION carries the driver's own version)
    glesLog("gpu: %s (%s), driver %s, swap interval %d", reinterpret_cast<const char*>(glGetString(GL_RENDERER)),
            reinterpret_cast<const char*>(glGetString(GL_VENDOR)), reinterpret_cast<const char*>(glGetString(GL_VERSION)), vsync ? 1 : 0);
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
    gFrame = f;
    f->window = window; f->context = context; f->width = width; f->height = height; f->vsync = vsync; f->depthBuffer = depth;
    glGenVertexArrays(1, &f->vao);
    gs::vertexArray(f->vao);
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
    for (auto& e : f->programs) if (e.second.program) glDeleteProgram(e.second.program);
    for (auto& e : f->fbos) glDeleteFramebuffers(1, &e.second);
    for (auto& e : f->samplers) glDeleteSamplers(1, &e.second);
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
    backTargets(f);
    return true;
}
unsigned availableTextureMemory(Frame*) { return 1024u * 1024u * 1024u; }
void dimensions(Frame* f, unsigned& width, unsigned& height) { width = f->width; height = f->height; }
bool resized(Frame*) { return false; }
bool healthy(Frame*) { return true; }
bool renderable(Frame*) { return true; }

static void clearBound(unsigned flags, std::uint32_t color, float z, unsigned stencil)
{
    GLbitfield bits = 0;
    if (flags & 1) {
        gs::colorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
        glClearColor(((color >> 16) & 255) / 255.0f, ((color >> 8) & 255) / 255.0f, (color & 255) / 255.0f, (color >> 24) / 255.0f);
        bits |= GL_COLOR_BUFFER_BIT;
    }
    if (flags & 2) { gs::depthMask(true); glClearDepthf(z); bits |= GL_DEPTH_BUFFER_BIT; }
    if (flags & 4) { gs::stencilMask(0xff); glClearStencil(GLint(stencil)); bits |= GL_STENCIL_BUFFER_BIT; }
    if (bits) glClear(bits);
}
bool clear(Frame* f, unsigned flags, std::uint32_t color, float depth, unsigned stencil)
{
    if (!f->depthBuffer) flags &= 1u;
    framebuffer(f, &f->color, 0, 0, f->depthBuffer ? &f->depthTex : nullptr, 0, 0);
    gs::capability(GL_SCISSOR_TEST, false);
    clearBound(flags, color, depth, stencil);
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
        gs::capability(GL_SCISSOR_TEST, false);
        clearBound(flags, colorValue, z, stencil);
        return true;
    }
    gs::capability(GL_SCISSOR_TEST, true);
    for (std::size_t i = 0; i < count; ++i) {
        gs::scissor(GLint(rects[i].x), GLint(rects[i].y), GLsizei(rects[i].width), GLsizei(rects[i].height));
        clearBound(flags, colorValue, z, stencil);
    }
    return true;
}
static void stopCounting(Frame* f)
{
    if (!f->counting) return;
    glEndQuery(GL_ANY_SAMPLES_PASSED);
    f->counting = nullptr;
}
// Every 10 s one log line of where a frame's time goes, so that a player's log tells a slow processor (cpu near
// the frame time) from a slow graphics chip (cpu well below it, with the rest spent waiting in the swap).
static double clockMs(clockid_t id) { timespec t{}; clock_gettime(id, &t); return double(t.tv_sec) * 1000.0 + double(t.tv_nsec) / 1e6; }
static void perfNote(double swapMs)
{
    static double windowStart = 0, last = 0, cpuStart = 0, swap = 0, worst = 0;
    static unsigned frames = 0, slow = 0;
    if (g_perfReset.exchange(false, std::memory_order_relaxed)) {
        windowStart = last = cpuStart = swap = worst = 0;
        frames = slow = 0;
        gStats = DrawStats{};
    }
    const double now = clockMs(CLOCK_MONOTONIC);
    if (last > 0) {
        const double msNow = now - last;
        if (msNow > 0 && msNow < 5000) {
            g_perfFrameMsX10.store(int(msNow * 10 + 0.5), std::memory_order_relaxed);
            g_perfFpsX10.store(int(10000 / msNow + 0.5), std::memory_order_relaxed);
        }
        worst = std::max(worst, msNow); if (msNow > 50) ++slow; ++frames; swap += swapMs;
    }
    else { windowStart = now; cpuStart = clockMs(CLOCK_THREAD_CPUTIME_ID); gStats = DrawStats{}; }
    last = now;
    if (now - windowStart < 10000 || !frames) return;
    const double cpu = clockMs(CLOCK_THREAD_CPUTIME_ID), n = frames;
    glesLog("[perf] %.1f fps, frame %.1f ms (worst %.0f, %u over 50), cpu %.1f, swap %.1f | per frame: %.0f draws, %.0fk triangles, "
            "%.0f programs, %.0f constant sets, %.0f textures, %.0f KB to buffers", n * 1000 / (now - windowStart), (now - windowStart) / n,
            worst, slow, (cpu - cpuStart) / n, swap / n, gStats.draws / n, gStats.triangles / n / 1000, gStats.programs / n,
            gStats.constants / n, gStats.textures / n, gStats.bytes / n / 1024);
    windowStart = now; cpuStart = cpu; swap = worst = 0; frames = slow = 0;
    gStats = DrawStats{};
}
PresentResult present(Frame* f, void* window, bool)
{
    auto* target = window ? static_cast<SDL_Window*>(window) : f->window;
    if (g_appPaused.load(std::memory_order_relaxed)) return PresentResult::ok;
    stopCounting(f);
    int w = 0, h = 0;
    SDL_GetWindowSizeInPixels(target, &w, &h);
    if (f->depthBuffer && f->depthTex.id) {
        framebuffer(f, &f->color, 0, 0, &f->depthTex, 0, 0);
        const GLenum attachment = f->depthTex.gl.stencil ? GL_DEPTH_STENCIL_ATTACHMENT : GL_DEPTH_ATTACHMENT;
        glInvalidateFramebuffer(GL_FRAMEBUFFER, 1, &attachment);
    }
    const GLuint from = framebuffer(f, &f->color, 0, 0, nullptr, 0, 0);
    gs::framebuffer(GL_READ_FRAMEBUFFER, from);
    gs::framebuffer(GL_DRAW_FRAMEBUFFER, 0);
    gs::capability(GL_SCISSOR_TEST, false);
    gs::colorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
    // The back buffer keeps its aspect inside the window (black bars).
    const double scale = std::min(double(w) / f->width, double(h) / f->height);
    const int dw = int(f->width * scale + 0.5), dh = int(f->height * scale + 0.5), dx = (w - dw) / 2, dy = (h - dh) / 2;
    glClearColor(0, 0, 0, 1);
    glClear(GL_COLOR_BUFFER_BIT);
    glBlitFramebuffer(0, 0, GLint(f->width), GLint(f->height), dx, dy + dh, dx + dw, dy, GL_COLOR_BUFFER_BIT, GL_LINEAR);
    const double before = clockMs(CLOCK_MONOTONIC);
    SDL_GL_SwapWindow(target);
    perfNote(clockMs(CLOCK_MONOTONIC) - before);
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
    gs::textureForEdit(t->target, t->id);
    std::vector<unsigned char> rows;
    for (unsigned k = 0; k < d; ++k) {
        const unsigned char* src = bytes + std::size_t(k) * image;
        if (formatBlock(t->format) > 1) {
            decodeBlocks(t->format, src, pitch, w, h, t->gl.type == GL_UNSIGNED_SHORT_5_5_5_1, rows);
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
    gs::framebuffer(GL_FRAMEBUFFER, f->readFbo);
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
    if (s->gl.depth || d->gl.depth) {
        if (s->gl.internal != d->gl.internal) return false;
        const GLuint from = framebuffer(f, nullptr, 0, 0, s, sl, ss);
        const GLuint to = framebuffer(f, nullptr, 0, 0, d, dl, ds);
        gs::framebuffer(GL_READ_FRAMEBUFFER, from);
        gs::framebuffer(GL_DRAW_FRAMEBUFFER, to);
        gs::capability(GL_SCISSOR_TEST, false);
        glBlitFramebuffer(GLint(x), GLint(y), GLint(x + width), GLint(y + height), GLint(dx), GLint(dy), GLint(dx + width), GLint(dy + height),
                          GL_DEPTH_BUFFER_BIT | (s->gl.stencil ? GL_STENCIL_BUFFER_BIT : 0), GL_NEAREST);
        return true;
    }
    if (formatBlock(s->format) > 1 || formatBlock(d->format) > 1) {
        // DXT: copy the kept blocks; whole levels only (the engine copies full mip levels).
        auto it = s->blocks.find({sl, ss});
        if (it == s->blocks.end() || x || y || dx || dy) return false;
        const unsigned pitch = ((levelSize(s->width, sl) + 3) / 4) * formatBytes(s->format);
        return transfer(f, d, dl, ds, it->second.data(), pitch, 0, true);
    }
    gs::framebuffer(GL_FRAMEBUFFER, f->readFbo);
    attach(GL_COLOR_ATTACHMENT0, s, sl, ss);
    glReadBuffer(GL_COLOR_ATTACHMENT0);
    gs::textureForEdit(d->target, d->id);
    if (d->target == GL_TEXTURE_3D)
        glCopyTexSubImage3D(d->target, GLint(dl), GLint(dx), GLint(dy), GLint(ds), GLint(x), GLint(y), GLsizei(width), GLsizei(height));
    else glCopyTexSubImage2D(faceTarget(d, ds), GLint(dl), GLint(dx), GLint(dy), GLint(x), GLint(y), GLsizei(width), GLsizei(height));
    attach(GL_COLOR_ATTACHMENT0, nullptr, 0, 0);
    glCheck("copyTextureRegion");
    return true;
}
bool copyColor(Frame* f, Texture* source, unsigned sx, unsigned sy, Texture* destination, unsigned destLevel, unsigned destSlice, unsigned dx,
               unsigned dy, unsigned width, unsigned height, bool opaque)
{
    if (!source || !destination || source->gl.depth || destination->gl.depth) return false;
    if (formatBlock(source->format) > 1 || formatBlock(destination->format) > 1) return false;
    const GLuint from = framebuffer(f, source, 0, 0, nullptr, 0, 0);
    const GLuint to = framebuffer(f, destination, destLevel, destSlice, nullptr, 0, 0);
    gs::framebuffer(GL_READ_FRAMEBUFFER, from);
    gs::framebuffer(GL_DRAW_FRAMEBUFFER, to);
    gs::capability(GL_SCISSOR_TEST, false);
    gs::colorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
    glBlitFramebuffer(GLint(sx), GLint(sy), GLint(sx + width), GLint(sy + height), GLint(dx), GLint(dy), GLint(dx + width), GLint(dy + height),
                      GL_COLOR_BUFFER_BIT, GL_NEAREST);
    if (opaque) {
        gs::framebuffer(GL_FRAMEBUFFER, to);
        gs::capability(GL_SCISSOR_TEST, true);
        gs::scissor(GLint(dx), GLint(dy), GLsizei(width), GLsizei(height));
        gs::colorMask(GL_FALSE, GL_FALSE, GL_FALSE, GL_TRUE);
        glClearColor(0, 0, 0, 1);
        glClear(GL_COLOR_BUFFER_BIT);
        gs::colorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
    }
    glCheck("copyColor");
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
    if (b->id) { gs::deletedBuffer(b->id); glDeleteBuffers(1, &b->id); }
    delete b;
}
void* bufferBytes(Buffer* b) { b->whole = true; return b->bytes.data(); }
const void* bufferRead(Buffer* b) { return b->bytes.data(); }
const void* bufferBytesReadOnly(Buffer* b) { return b->bytes.data(); }
void* lockBuffer(Buffer* b, unsigned offset, unsigned size, bool discard, bool noOverwrite, bool readOnly)
{
    if (readOnly) return b->bytes.data();
    if (discard) {
        b->discarded = true;
        b->whole = false;
        b->written = b->open = b->openSent = Range{};
    } else if (!noOverwrite) b->whole = true;
    if (!b->whole) {
        if (size) b->written.add(offset, std::size_t(offset) + size);
        else { b->open.add(offset, b->bytes.size()); b->openSent = Range{}; }
    }
    return b->bytes.data();
}
static bool unsent(const Buffer* b, Range need)
{
    if (b->whole || !b->written.empty()) return true;
    need.from = std::max(need.from, b->open.from); need.to = std::min(need.to, b->open.to);
    return !need.empty() && (b->openSent.empty() || need.from < b->openSent.from || need.to > b->openSent.to);
}
// need: the bytes the draw reads.
static void sync(Buffer* b, GLenum target, Range need)
{
    if (target == GL_ELEMENT_ARRAY_BUFFER) gs::buffer(target, b->id); // attribPointer binds a vertex buffer when the layout changes
    if (!unsent(b, need)) return;
    gs::buffer(target, b->id);
    glBufferData(target, GLsizeiptr(b->bytes.size()), b->bytes.data(), GL_DYNAMIC_DRAW);
    gStats.bytes += double(b->bytes.size());
    b->whole = b->discarded = false;
    b->written = b->open = b->openSent = Range{};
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
Program* createProgram(Frame*, const ProgramDesc& desc)
{
    auto* p = new Program;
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
    return p;
}
bool backgroundBuilds(Frame*) { return false; }
void destroyProgram(Program* p)
{
    if (!p) return;
    if (gFrame)
        for (auto it = gFrame->programs.begin(); it != gFrame->programs.end();) {
            if (it->first.first == p || it->first.second == p) {
                if (it->second.program) { gs::deletedProgram(it->second.program); glDeleteProgram(it->second.program); }
                gFrame->lastLinked = nullptr;
                it = gFrame->programs.erase(it);
            } else ++it;
        }
    if (p->shader) glDeleteShader(p->shader);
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
static ProgramBinaryHash programBinaryHash(const Program* vs, const Program* fs)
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
    if (!valid || std::find(f->programBinaryFormats.begin(), f->programBinaryFormats.end(), format) == f->programBinaryFormats.end()) return;
    binary.resize(std::size_t(written));
    writeProgramBinary(programBinaryPath(f, hash), hash, format, binary);
}
static Linked* link(Frame* f, const Program* vs, const Program* fs, std::string& error)
{
    if (f->lastLinked && f->lastVertex == vs && f->lastFragment == fs) return f->lastLinked;
    const auto key = std::make_pair(vs, fs);
    auto it = f->programs.find(key);
    if (it != f->programs.end()) {
        if (!it->second.program) error = "program link failed earlier";
        if (!it->second.program) return nullptr;
        f->lastVertex = vs; f->lastFragment = fs;
        return f->lastLinked = &it->second;
    }
    Linked l;
    l.program = glCreateProgram();
    if (f->programBinaryCache) glProgramParameteri(l.program, GL_PROGRAM_BINARY_RETRIEVABLE_HINT, GL_TRUE);
    bool binaryLoaded = false;
    ProgramBinaryHash binaryHash{};
    std::string binaryPath;
    if (f->programBinaryCache) {
        binaryHash = programBinaryHash(vs, fs);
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
    GLint ok = binaryLoaded ? GL_TRUE : GL_FALSE;
    if (!binaryLoaded) {
        if (!f->emptyFragment) {
            f->emptyFragment = glCreateShader(GL_FRAGMENT_SHADER);
            const char* src = "#version 300 es\nprecision highp float;\nlayout(location = 0) out highp vec4 bf2_unused;\nvoid main() { bf2_unused = vec4(0.0); }\n";
            glShaderSource(f->emptyFragment, 1, &src, nullptr);
            glCompileShader(f->emptyFragment);
        }
        glAttachShader(l.program, vs->shader);
        glAttachShader(l.program, fs ? fs->shader : f->emptyFragment);
        for (const auto& in : vs->desc.inputs) glBindAttribLocation(l.program, in.reg, ("bf2_in" + std::to_string(in.reg)).c_str());
        glLinkProgram(l.program);
        glGetProgramiv(l.program, GL_LINK_STATUS, &ok);
    }
    if (!ok) {
        char info[4096] = {};
        glGetProgramInfoLog(l.program, sizeof(info) - 1, nullptr, info);
        error = std::string("link: ") + info;
        glesLog("program link failed: %s\n---- vertex\n%s\n---- pixel\n%s", info, vs->desc.msl.c_str(), fs ? fs->desc.msl.c_str() : "(none)");
        glDeleteProgram(l.program);
        l.program = 0;
        f->programs[key] = l;
        return nullptr;
    }
    if (!binaryLoaded && f->programBinaryCache) saveProgramBinary(f, l.program, binaryHash);
    auto loc = [&](const char* n) { return glGetUniformLocation(l.program, n); };
    l.vf = loc("vs_uniforms_vec4"); l.vi = loc("vs_uniforms_ivec4"); l.vb = loc("vs_uniforms_bool");
    l.pf = loc("ps_uniforms_vec4"); l.pi = loc("ps_uniforms_ivec4"); l.pb = loc("ps_uniforms_bool");
    l.fixup = loc("bf2_fixup"); l.bgra = loc("bf2_bgra"); l.alpha = loc("bf2_alpha"); l.factor = loc("bf2_factor"); l.fog = loc("bf2_fog");
    gs::useProgram(l.program);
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
    f->lastVertex = vs; f->lastFragment = fs;
    return f->lastLinked = &(f->programs[key] = l);
}
// Constants arrive packed as Device's packUniforms lays them out: vec4 floats, ivec4 ints, one byte per bool.
static void constants(const Program* p, GLint f, GLint i, GLint b, const std::vector<std::uint8_t>& bytes, std::vector<std::uint8_t>& sent)
{
    if (!gs::gOff && sent.size() == bytes.size() && (bytes.empty() || !std::memcmp(sent.data(), bytes.data(), bytes.size()))) return;
    sent = bytes;
    ++gStats.constants;
    std::size_t at = 0;
    if (p->floats && f >= 0 && bytes.size() >= at + p->floats * 16u)
        glUniform4fv(f, GLsizei(p->floats), reinterpret_cast<const GLfloat*>(bytes.data() + at));
    at += p->floats * 16u;
    if (p->ints && i >= 0 && bytes.size() >= at + p->ints * 16u)
        glUniform4iv(i, GLsizei(p->ints), reinterpret_cast<const GLint*>(bytes.data() + at));
    at += p->ints * 16u;
    if (p->bools && b >= 0 && bytes.size() >= at + p->bools) {
        GLint v[16] = {};
        const unsigned n = std::min(p->bools, 16u);
        for (unsigned k = 0; k < n; ++k) v[k] = bytes[at + k] != 0;
        glUniform1iv(b, GLsizei(n), v);
    }
}
static void small(GLint at, unsigned vectors, const float* value, Linked::Small& sent)
{
    if (at < 0 || (!gs::gOff && sent.known && !std::memcmp(sent.value, value, vectors * 16))) return;
    std::memcpy(sent.value, value, vectors * 16); sent.known = true;
    glUniform4fv(at, GLsizei(vectors), value);
}
static GLuint sampler(Frame* f, const SamplerMapping& m, bool mipmapped, unsigned unit)
{
    // the sampler's fields as the key (the min LOD by its bits); it was a formatted string, built for every
    // sampler of every draw (a few percent of a frame's CPU time)
    std::uint32_t lod;
    std::memcpy(&lod, &m.minLod, 4);
    const SamplerKey key{m.address[0], m.address[1], m.address[2], m.minFilter, m.magFilter, m.mipFilter, m.anisotropy, lod, m.border,
                         std::uint32_t(mipmapped)};
    auto& last = f->lastSampler[unit];
    if (last.known && last.key == key) return last.id;
    last.known = true; last.key = key;
    auto it = f->samplers.find(key);
    if (it != f->samplers.end()) return last.id = it->second;
    GLuint s = 0;
    glGenSamplers(1, &s);
    glSamplerParameteri(s, GL_TEXTURE_WRAP_S, GLint(m.address[0]));
    glSamplerParameteri(s, GL_TEXTURE_WRAP_T, GLint(m.address[1]));
    glSamplerParameteri(s, GL_TEXTURE_WRAP_R, GLint(m.address[2]));
    glSamplerParameteri(s, GL_TEXTURE_MAG_FILTER, GLint(m.magFilter));
    GLenum minf = m.minFilter;
    if (mipmapped && m.mipFilter == 1) minf = m.minFilter == GL_NEAREST ? GL_NEAREST_MIPMAP_NEAREST : GL_LINEAR_MIPMAP_NEAREST;
    if (mipmapped && m.mipFilter == 2) minf = m.minFilter == GL_NEAREST ? GL_NEAREST_MIPMAP_LINEAR : GL_LINEAR_MIPMAP_LINEAR;
    glSamplerParameteri(s, GL_TEXTURE_MIN_FILTER, GLint(minf));
    glSamplerParameterf(s, GL_TEXTURE_MIN_LOD, m.minLod);
    const float border[4] = {((m.border >> 16) & 255) / 255.0f, ((m.border >> 8) & 255) / 255.0f, (m.border & 255) / 255.0f,
                             (m.border >> 24) / 255.0f};
    glSamplerParameterfv(s, GL_TEXTURE_BORDER_COLOR, border);
    if (m.anisotropy > 1) {
        glSamplerParameterf(s, 0x84FE /* GL_TEXTURE_MAX_ANISOTROPY_EXT */, float(m.anisotropy));
        glGetError(); // an extension: ignored where missing
    }
    f->samplers[key] = s;
    return last.id = s;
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
        gs::texture(unit, target, fits ? t->id : f->unbound[s.kind == 1 ? 1 : s.kind == 2 ? 2 : 0]);
        gs::bindSampler(unit, sampler(f, c.state.sampler[index], fits && t->levels > 1, unit));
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
    if (!o->queries.empty()) glDeleteQueries(GLsizei(o->queries.size()), o->queries.data());
    o->queries.clear();
}
void destroyOcclusion(Occlusion* o)
{
    if (!o) return;
    dropQueries(o);
    delete o;
}
void occlusionBegin(Occlusion* o) { dropQueries(o); }
int occlusionResult(Frame* f, Occlusion* o, bool, std::uint64_t& samples)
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
        if (!ready) {
            return 0;
        }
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
    if (!c.vertex || !c.vertex->shader) { error = "vertex shader: " + (c.vertex ? c.vertex->error : std::string("missing")); return false; }
    const auto& s = c.state;
    const Program* fragment = c.fragment;
    if (fragment && !fragment->shader) { error = "pixel shader: " + fragment->error; return false; }
    Linked* l = link(f, c.vertex, fragment, error);
    if (!l) return false;

    // occlusion: one ANY_SAMPLES_PASSED query per run of draws counted for the same D3D query
    if (c.occlusion != f->counting) {
        stopCounting(f);
        if (c.occlusion) {
            GLuint q = 0;
            glGenQueries(1, &q);
            if (c.occlusion->queries.empty()) c.occlusion->issued = f->frames;
            c.occlusion->queries.push_back(q);
            glBeginQuery(GL_ANY_SAMPLES_PASSED, q);
            f->counting = c.occlusion;
        }
    }

    framebuffer(f, c.color, c.colorLevel, c.colorSlice, c.depth, c.depthLevel, c.depthSlice);
    gs::viewport(GLint(c.viewport[0]), GLint(c.viewport[1]), GLsizei(c.viewport[2]), GLsizei(c.viewport[3]));
    gs::depthRange(float(c.viewport[4]), float(c.viewport[5]));
    gs::capability(GL_SCISSOR_TEST, true);
    gs::scissor(GLint(c.scissor[0]), GLint(c.scissor[1]), GLsizei(c.scissor[2]), GLsizei(c.scissor[3]));
    gs::colorMask((s.colorMask & 8) != 0, (s.colorMask & 4) != 0, (s.colorMask & 2) != 0, (s.colorMask & 1) != 0);
    if (s.blend) {
        gs::capability(GL_BLEND, true);
        gs::blendFunc(s.srcRGB, s.dstRGB, s.srcAlpha, s.dstAlpha);
        gs::blendEquation(s.blendRGB, s.blendAlpha);
        gs::blendColor(s.blendColor);
    } else gs::capability(GL_BLEND, false);
    if (c.depth) {
        gs::capability(GL_DEPTH_TEST, true);
        gs::depthFunc(s.depthCompare);
        gs::depthMask(s.depthWrite);
    } else gs::capability(GL_DEPTH_TEST, false);
    if (s.stencil && c.depth && c.depth->gl.stencil) {
        gs::capability(GL_STENCIL_TEST, true);
        // after the y flip D3D's clockwise front faces are OpenGL's counter-clockwise front faces
        gs::stencil(0, s.front.compare, GLint(s.stencilRef), s.stencilReadMask, s.front.fail, s.front.depthFail, s.front.pass);
        gs::stencil(1, s.back.compare, GLint(s.stencilRef), s.stencilReadMask, s.back.fail, s.back.depthFail, s.back.pass);
        gs::stencilMask(s.stencilWriteMask);
    } else gs::capability(GL_STENCIL_TEST, false);
    gs::frontFace(GL_CCW);
    if (s.cull) { gs::capability(GL_CULL_FACE, true); gs::cullFace(s.cull); }
    else gs::capability(GL_CULL_FACE, false);
    if (s.depthBias != 0 || s.slopeBias != 0) {
        gs::capability(GL_POLYGON_OFFSET_FILL, true);
        gs::polygonOffset(s.slopeBias, s.depthBias * c.depthBiasUnits);
    } else gs::capability(GL_POLYGON_OFFSET_FILL, false);

    gs::useProgram(l->program);
    constants(c.vertex, l->vf, l->vi, l->vb, c.vertexConstants, l->vertexSent);
    small(l->fixup, 1, c.vertexFixup, l->fixupSent);
    if (fragment) {
        constants(fragment, l->pf, l->pi, l->pb, c.fragmentConstants, l->fragmentSent);
        small(l->alpha, 1, c.fragmentAlpha, l->alphaSent);
        small(l->factor, 1, c.fragmentFactor, l->factorSent);
        small(l->fog, 2, c.fragmentFog, l->fogSent);
    }
    bindTextures(f, c, c.vertex);
    if (fragment) bindTextures(f, c, fragment);

    // vertex inputs: each shader input register reads the declaration element of its usage/index
    gs::vertexArray(f->vao);
    GLint bgra = 0;
    bool uploaded[16] = {};
    // the vertices this draw reads, worked out only for a buffer whose written part is not known
    bool counted = false;
    std::int64_t firstVertex = 0, lastVertex = -1;
    auto vertices = [&](const DrawStream& st) {
        if (st.buffer->open.empty() || !st.stride) return Range{0, st.buffer->bytes.size()};
        if (!counted) {
            counted = true;
            if (!c.indexSize) { firstVertex = c.first; lastVertex = std::int64_t(c.first) + c.count - 1; }
            else {
                const auto* at = c.indexBuffer ? c.indexBuffer->bytes.data() + c.indexOffset : static_cast<const unsigned char*>(c.indexBytes);
                std::uint32_t low = UINT32_MAX, high = 0;
                for (unsigned i = 0; i < c.count; ++i) {
                    std::uint32_t v = 0;
                    if (c.indexSize == 2) { std::uint16_t w; std::memcpy(&w, at + i * 2, 2); v = w; } else std::memcpy(&v, at + i * 4, 4);
                    low = std::min(low, v); high = std::max(high, v);
                }
                firstVertex = std::int64_t(low) + c.baseVertex; lastVertex = std::int64_t(high) + c.baseVertex;
            }
        }
        const std::int64_t size = std::int64_t(st.buffer->bytes.size());
        const std::int64_t from = std::int64_t(st.offset) + firstVertex * st.stride, to = std::int64_t(st.offset) + (lastVertex + 1) * st.stride;
        return Range{std::size_t(std::max<std::int64_t>(0, std::min(from, size))), std::size_t(std::max<std::int64_t>(0, std::min(to, size)))};
    };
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
            gs::attribOn(in.reg, false);
            gs::attribDefault(in.reg);
            continue;
        }
        std::uintptr_t offset = e->offset;
        if (st->buffer) {
            if (!uploaded[e->stream]) sync(st->buffer, GL_ARRAY_BUFFER, vertices(*st));
            uploaded[e->stream] = true;
            offset += st->offset;
        } else {
            gs::buffer(GL_ARRAY_BUFFER, f->scratchVbo[e->stream]);
            if (!uploaded[e->stream]) { glBufferData(GL_ARRAY_BUFFER, GLsizeiptr(st->length), st->bytes, GL_STREAM_DRAW); gStats.bytes += double(st->length); }
            uploaded[e->stream] = true;
        }
        gs::attribOn(in.reg, true);
        gs::attribPointer(in.reg, st->buffer ? st->buffer->id : f->scratchVbo[e->stream], size, type, normalized, GLsizei(st->stride), offset);
        if (e->type == 4) bgra |= GLint(1) << in.reg;
        enabled |= 1u << in.reg;
    }
    for (unsigned r = 0; r < 16; ++r)
        if (!(enabled & (1u << r))) gs::attribOn(r, false);
    if (l->bgra >= 0 && (gs::gOff || l->bgraSent != bgra)) { l->bgraSent = bgra; glUniform1i(l->bgra, bgra); }

    static const GLenum modes[] = {GL_POINTS, GL_POINTS, GL_LINES, GL_LINE_STRIP, GL_TRIANGLES, GL_TRIANGLE_STRIP};
    if (c.primitive < 1 || c.primitive > 5) { error = "primitive type"; return false; }
    const GLenum mode = modes[c.primitive];
    if (!c.indexSize) glDrawArrays(mode, GLint(c.first), GLsizei(c.count));
    else {
        const GLenum type = c.indexSize == 2 ? GL_UNSIGNED_SHORT : GL_UNSIGNED_INT;
        std::uintptr_t offset = 0;
        if (c.indexBuffer) {
            sync(c.indexBuffer, GL_ELEMENT_ARRAY_BUFFER, Range{c.indexOffset, std::size_t(c.indexOffset) + std::size_t(c.count) * c.indexSize});
            offset = c.indexOffset;
        } else {
            gs::buffer(GL_ELEMENT_ARRAY_BUFFER, f->scratchIbo);
            glBufferData(GL_ELEMENT_ARRAY_BUFFER, GLsizeiptr(c.indexLength), c.indexBytes, GL_STREAM_DRAW);
            gStats.bytes += double(c.indexLength);
        }
        if (c.baseVertex) glDrawElementsBaseVertex(mode, GLsizei(c.count), type, reinterpret_cast<const void*>(offset), c.baseVertex);
        else glDrawElements(mode, GLsizei(c.count), type, reinterpret_cast<const void*>(offset));
    }
    ++gStats.draws;
    gStats.triangles += c.primitive == 5 ? std::max(0.0, double(c.count) - 2) : c.primitive == 4 ? double(c.count) / 3 : 0;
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
