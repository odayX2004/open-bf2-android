# OpenGL ES renderer for the Android port

## Why

The target phone (Galaxy A25, Mali-G68, Samsung driver 32.1.0) has Vulkan **1.1** only, no BC (DXT)
texture compression, no 64-bit shader integers and no robustness2. OpenBF2's Linux client draws through
DXVK Native 3.1 (Vulkan 1.4), which cannot run there. The phone's OpenGL ES 3.2 driver is mature, so the
port draws the engine's Direct3D 9 calls through OpenGL ES 3.

## Design

OpenBF2's macOS client does not use DXVK: `engine/Code/BF2/Platform/Gfx/Metal/` implements the engine's
Direct3D 9 subset natively. It is split into

- the **device layer** (plain C++): `Device.cpp`, `FFVertex.cpp`, `Resources.inc`, `StateCache.inc`,
  `Shaders.inc`, `DeviceState.inc`, `DeviceResources.inc`, `DeviceDraw.inc`, `DeviceFallbacks.inc`,
  `FixedFunctionDraw.inc`, `RefTrace.inc` — state tracking, resources, draws, fixed-function emulation;
- the **bridge** (Objective-C++/Metal): `MetalBridge.h`, `DrawBridge.h`, implemented by `MetalBridge.mm`
  with `StateMapping.inc`, `ResourceBridge.inc`, `ShaderPrebuild.inc`, `DrawBridge.inc`, `MenuBridge.inc`.

The port reuses the device layer on Linux/Android and adds an OpenGL ES 3 implementation of the bridge
(`gles/GlesBridge.cpp`, namespace `bf2metal`). Shaders: MojoShader `glsles3` output instead of `metal`,
with the same patches `Shaders.inc` makes to the Metal text (alpha test, fog, sampler kinds, LOD bias,
viewport fix-up), done on GLSL.

- BC1/2/3 textures are unpacked to RGBA8 on upload (the A25 has no S3TC); the bridge reports BC support
  so `Direct3DCreate9` accepts the device.
- The back buffer is an offscreen colour + depth texture pair; `present` blits it to the window
  (y-flipped) and swaps. Readbacks, StretchRect and copies then work on textures uniformly.
- SDL3 creates the window with `SDL_WINDOW_OPENGL` (ES 3.x context) instead of `SDL_WINDOW_VULKAN`.

Build switch: `-DBF2_LINUX_GLES=ON` (with `BF2_LINUX_CLIENT=ON`) links the device layer + GLES bridge in
place of `bf2_dxvk_forward`; D3DX (`bf2_dxvk_d3dx`) and the effect facade stay.

## Testing on the PC

The baseline DXVK client runs on the PC (`tools/build_linux_baseline.sh`); reference shots are in
`reference/` (menu, Gulf of Oman loading, spawn screen). The GLES client is tested the same way through
Mesa's OpenGL ES 3.2 and compared with those shots before anything runs on the phone.

## MojoShader glsles3 fix-ups (gles/GlslPatch.inc)

- vs_1_x `oFog` is declared `vec4 io_11_1` but written as a scalar: it becomes the float `io_11_0`.
- vs_1_x `mov a0, r` assigns a float to `ivec4 vs_a0`: wrapped in `int(floor(...))` (D3D9/Wine SM1).
- ps_1_1-1_3 texture coordinates are copied in a global initialiser from an undeclared `io_5_N`:
  declared as inputs and copied at the start of `main`.
- Vertex inputs are `vs_vN` (the device expects `vN`); VPOS reads the `vposFlip` uniform (1, 0).

## Status

- [x] Baseline DXVK client on the PC with the player's data (menu, Gulf of Oman with bots)
- [x] Device layer compiles on Linux with a stub bridge (the client reaches `bf2metal::createAdapter`)
- [x] Bridge written: frame/present/clear, formats (DXT unpacked), textures, buffers, layouts, states,
      programs (GLSL ES 3 via MojoShader `glsles3` + `gles/GlslPatch.inc`), draws, occlusion
- [x] Fixed-function vertex/pixel generators emit GLSL (FFVertex.cpp `vertexGlsl`, DeviceDraw.inc)
- [x] Menu renders on the PC through Mesa OpenGL ES 3.2 (login screen, video background, fonts)
- [ ] In-game rendering (Gulf of Oman)
- [ ] Android build (NDK arm64, SDL3 Android, data import, touch controls)
- [ ] Game options: all map sizes with bots, LAN, multiplayer with bots (co-op), bot count
