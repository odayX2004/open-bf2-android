# Project Context & Optimization Rules for Samsung Galaxy A32 4G (SM-A325F)

## Target Hardware & Log-Verified Baseline
- Device: Samsung Galaxy A32 4G (SM-A325F, Android 13, 8GB LPDDR4X RAM, eMMC 5.1)
- SoC: MediaTek Helio G80 (12nm, 2x Cortex-A75 @ 2.0GHz, 6x Cortex-A55 @ 1.8GHz, arm64-v8a)
- GPU: ARM Mali-G52 MC2 (2 cores, Bifrost, OpenGL ES 3.2, no native S3TC/DXT)
- Display: 6.4" 1080x2400 @ 90Hz/60Hz (graphics Low currently configures SDL backbuffer to 1600x720 with vsync=0)

## Strict Constraints
1. ZERO gameplay, physics, bot AI, or netcode logic changes.
2. Keep `engine/` git submodule unmodified unless explicitly requested; never rewrite archive I/O with `mmap`.
3. Focus edits ONLY on files explicitly requested (`gles/` and `android/`).
4. Do NOT alter `SurfaceHolder.setFixedSize` out-of-sync with SDL's 1600x720 resolution path or break touch scaling.
5. Never convert DXT1 textures to `GL_RGB565` blindly; scan all 4x4 blocks for `color0 > color1` first so 1-bit alpha textures (like `common_alpha_01_de.dds`) never break.
