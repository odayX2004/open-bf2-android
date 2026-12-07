# Galaxy A32 4G compatibility and performance notes

## Device target

The Galaxy A32 4G uses a MediaTek Helio G80 and Mali-G52 MC2 GPU. The 4G model is distinct from the A32 5G; do not assume a profile tested on one applies to the other. The Android graphics driver is supplied by the device firmware. OpenBF2 uses the system OpenGL ES driver through SDL and its GLES bridge; installing a separate PC-style GPU driver is not part of this port.

The app currently requires OpenGL ES 3.2 (`AndroidManifest.xml`). Confirm the actual device/firmware and driver in the game log before changing that requirement. The GLES bridge logs the GL vendor, renderer, version and implementation limits at startup.

## Preserve quality while diagnosing performance

Keep **Medium** as the initial profile. The existing profile already disables antialiasing and dynamic shadows below High and loads textures at half size on Medium; moving to Low reduces detail further. Avoid forcing Low, changing shader precision, reducing the game simulation rate, or applying model-specific undocumented driver switches as a first response.

The Android launch log records the device model, Android version, available RAM and chosen graphics preset. The GLES bridge records GPU/driver details and reports GL errors and texture-memory estimates. For a useful A32 report, collect `Android/data/io.github.sami16kazah.openbf2/files/openbf2.log` after a repeatable run and include:

- the full model identifier (for example, SM-A325F, SM-A325M or SM-A325N), Android/One UI version, and game build;
- the map, game mode, player/bot count, graphics preset and whether the phone was charging;
- whether the symptom is low FPS, periodic stutter, a visual glitch, overheating, or an Android process kill;
- the matching `[android]`, `[GLES]`, `[memory]`, `[crash]` and `[bots]` log lines.

Compare the same map, location, bot count and play duration after a cold start and after the phone has warmed up. This distinguishes GPU/CPU cost from thermal throttling and shader/asset loading. Do not compare different maps or bot counts as if they were a controlled performance test.

## Safe optimization order

1. Reproduce and classify the issue from the device log; check for shader compile/link failures, GL errors, texture allocation failures, memory pressure and process exit reason first.
2. If the problem is GPU-bound, measure frame time before changing render scale. The app already caps its internal render height at 720 pixels and scales to the display; lowering that cap can improve fill-rate but makes the image softer, so it must be an explicit, reversible option and compared on the phone.
3. If the problem is CPU-bound, identify whether it comes from bot simulation, texture decoding/uploads, draw submission or Java input/control polling. Reduce bot count only as a diagnostic; do not silently change bot skill or game behavior.
4. If the problem is heat/battery, record sustained frame time and temperature over a fixed session. Prefer a measured frame-rate/power policy that retains the Medium assets over global quality reduction. Validate that the selected sync policy does not create pacing stutter on the actual firmware.
5. Change one item at a time, repeat the same test, and keep a rollback path. A GLES state-cache or shader change needs visual regression checks because a small state mistake can cause rendering glitches.

## Validation status

The repository's Android runtime was previously reported working on a Galaxy A25, not on the Galaxy A32 4G. The A32-specific profile has not been physically tested in this repository. Hardware specifications alone do not prove driver correctness, stable frame rate, battery savings or freedom from glitches; those claims require an A32 run and its logs.
