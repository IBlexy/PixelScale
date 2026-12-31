# PixelScale 1.4.2 — feedback and regression checks

Reports are symptoms. Synthetic GPU and depth selection checks do not establish the cause on the reported hardware.

| Priority | Source and symptom | Next check |
| --- | --- | --- |
| P1 | Instagram, world flickers during play and stops with F7. Fabric 26.3, API 0.170.0, Iris 1.11.7, Complementary Reimagined + Euphoria Patches, RTX 5060 Ti, GPU auto-tune, 2x Flow + Depth, Ultra Quality. Undervolting reported. | On a test machine at stock settings compare FG alone, scaling alone and both, with and without Euphoria. Stop if flicker occurs. Record depth availability and target size. No confirmed cause. |
| P1 | TikTok and Instagram, turning smears the image even at 2x. | Check both screen edges while panning, with a held item and empty hand. Compare native versus scaling. CheckWarp covers only masked edge leakage. |
| P2 | CurseForge and TikTok, FPS counter rises but motion feels choppy or delayed. | Compare actual render intervals and presentation intervals on the same route, fixed refresh rate and cap, FG off vs 2x. Record median and p99 separately. |
| P2 | TikTok, pixelation and text corruption in a large modpack. YouTube, missing Lunar keybinds. | Check GUI at native scale and with scaling. Verify mod loaded and key registration before diagnosing a key conflict. |

## Edge regression

From project root run tools/CheckWarp.java with LWJGL 3.3.3 core, GLFW, OpenGL and matching native jars on the Java classpath. Requires desktop OpenGL 3.3. The hidden window draws synthetic pans at every intermediate step of 2x, 3x and 4x. A masked red hand must never be copied to an uncovered edge. Without masking the red source must remain visible. Both sides and sky/world paths are checked. RX 6600, shader extracted from Fabric 26.3 release JAR 24/48 passed. Shader from patched local JAR 48/48 passed. Pass an optional shader file as the first program argument to compare builds. Fabric test suites passed on 1.20.1 (50), 1.21.4 (50), 26.3 (50) and 26.4.1 (52). This does not reproduce the reported Iris setup.

## Iris depth selection

The main depth target may be cleared before interpolation samples it. IrisCompatBridge now prefers ready pre-hand or pre-translucent copies, rejecting aliases of the main texture and falling back to an early copy when neither is available. PixelScaleTest covers dirty copies, main alias and destroyed targets. The separate Antigravity harness passed 8/8. In-game confirmation with Euphoria is pending. Also check non-sRGB conversion when scaling.