// OpenGL ES 3 bridge for OpenBF2's native Direct3D 9 device (Android port).
// STAGE 0: every operation stops with a [FRONTIER] message; the real ones follow (docs/gles-backend.md).
#include "MetalBridge.h"
#include "DrawBridge.h"
#include <cstdio>
#include <cstdlib>

namespace bf2metal {
[[noreturn]] void frontier(const char* method)
{
    std::fprintf(stderr, "[FRONTIER] %s reached: OpenGL ES operation is unimplemented\n", method);
    std::fflush(stderr);
    std::abort();
}
void mainThread(const char*) {}

Adapter* createAdapter() { frontier("bf2metal::createAdapter"); }
void destroyAdapter(Adapter*) { frontier("bf2metal::destroyAdapter"); }
const char* adapterName(Adapter*) { frontier("bf2metal::adapterName"); }
void adapterPciIds(Adapter*, unsigned& vendor, unsigned& device) { frontier("bf2metal::adapterPciIds"); }
bool supportsBC(Adapter*) { frontier("bf2metal::supportsBC"); }
Frame* createFrame(Adapter*, void* view, unsigned width, unsigned height, bool vsync, bool depth, unsigned samples) { frontier("bf2metal::createFrame"); }
void destroyFrame(Frame*) { frontier("bf2metal::destroyFrame"); }
bool reset(Frame*, unsigned width, unsigned height, bool vsync, bool depth, unsigned samples) { frontier("bf2metal::reset"); }
bool supportsSamples(Adapter*, unsigned samples) { frontier("bf2metal::supportsSamples"); }
unsigned availableTextureMemory(Frame*) { frontier("bf2metal::availableTextureMemory"); }
void dimensions(Frame*, unsigned& width, unsigned& height) { frontier("bf2metal::dimensions"); }
bool resized(Frame*) { frontier("bf2metal::resized"); }
bool healthy(Frame*) { frontier("bf2metal::healthy"); }
bool renderable(Frame*) { frontier("bf2metal::renderable"); }
bool clear(Frame*, unsigned flags, std::uint32_t color, float depth, unsigned stencil) { frontier("bf2metal::clear"); }
PresentResult present(Frame*, void* window, bool doNotWait) { frontier("bf2metal::present"); }
const char* mapState(const RawState&, StateMapping&) { frontier("bf2metal::mapState"); }
VertexLayout* createLayout(const VertexElement*, unsigned) { frontier("bf2metal::createLayout"); }
void destroyLayout(VertexLayout*) { frontier("bf2metal::destroyLayout"); }
unsigned layoutFormat(VertexLayout*, unsigned) { frontier("bf2metal::layoutFormat"); }
bool formatSupported(unsigned format) { frontier("bf2metal::formatSupported"); }
unsigned formatBytes(unsigned format) { frontier("bf2metal::formatBytes"); }
unsigned formatBlock(unsigned format) { frontier("bf2metal::formatBlock"); }
bool formatRenderable(unsigned format) { frontier("bf2metal::formatRenderable"); }
Texture* createTexture(Frame*, unsigned width, unsigned height, unsigned depth, unsigned levels, unsigned kind, unsigned format, unsigned usage, unsigned samples) { frontier("bf2metal::createTexture"); }
void destroyTexture(Texture*) { frontier("bf2metal::destroyTexture"); }
Texture* defaultTarget(Frame*, bool depth) { frontier("bf2metal::defaultTarget"); }
void defaultColorFormat(Frame*, unsigned format) { frontier("bf2metal::defaultColorFormat"); }
bool copyTextureRegion(Frame*,Texture* source,unsigned sourceLevel,unsigned sourceSlice,unsigned x,unsigned y, Texture* destination,unsigned destLevel,unsigned destSlice,unsigned dx,unsigned dy,unsigned width,unsigned height) { frontier("bf2metal::copyTextureRegion"); }
bool copyColor(Frame*, Texture* source, unsigned sx, unsigned sy, Texture* destination, unsigned destLevel, unsigned destSlice, unsigned dx, unsigned dy, unsigned width, unsigned height, bool opaque) { frontier("bf2metal::copyColor"); }
bool transfer(Frame*, Texture*, unsigned level, unsigned slice, void* bytes, unsigned rowPitch, unsigned slicePitch, bool upload) { frontier("bf2metal::transfer"); }
bool uploadRegion(Frame*, Texture*, unsigned level, unsigned slice, unsigned x, unsigned y, unsigned width, unsigned height, const void* bytes, unsigned rowPitch) { frontier("bf2metal::uploadRegion"); }
bool clearTargets(Frame*, Texture* color, unsigned colorLevel, unsigned colorSlice, Texture* depth, unsigned depthLevel, unsigned depthSlice, unsigned flags, std::uint32_t colorValue, float z, unsigned stencil, const ClearRect*, std::size_t count) { frontier("bf2metal::clearTargets"); }
Buffer* createBuffer(Frame*, unsigned length) { frontier("bf2metal::createBuffer"); }
void destroyBuffer(Buffer*) { frontier("bf2metal::destroyBuffer"); }
void* bufferBytes(Buffer*) { frontier("bf2metal::bufferBytes"); }
bool waitIdle(Frame*) { frontier("bf2metal::waitIdle"); }
std::uint64_t submitFence(Frame*) { frontier("bf2metal::submitFence"); }
bool fenceReached(Frame*, std::uint64_t fence) { frontier("bf2metal::fenceReached"); }
bool resample(unsigned format,const void* source,unsigned sw,unsigned sh,unsigned sourcePitch, void* destination,unsigned dw,unsigned dh,unsigned destPitch,bool linear) { frontier("bf2metal::resample"); }
Program* createProgram(Frame*, const ProgramDesc&) { frontier("bf2metal::createProgram"); }
bool backgroundBuilds(Frame*) { frontier("bf2metal::backgroundBuilds"); }
Occlusion* createOcclusion(Frame*) { frontier("bf2metal::createOcclusion"); }
void destroyOcclusion(Occlusion*) { frontier("bf2metal::destroyOcclusion"); }
void occlusionBegin(Occlusion*) { frontier("bf2metal::occlusionBegin"); }
int occlusionResult(Frame*, Occlusion*, bool flush, std::uint64_t& samples) { frontier("bf2metal::occlusionResult"); }
void destroyProgram(Program*) { frontier("bf2metal::destroyProgram"); }
bool draw(Frame*, const DrawCall&, std::string& error) { frontier("bf2metal::draw"); }
}
