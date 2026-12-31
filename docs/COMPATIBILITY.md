# PixelScale Compatibility Matrix (`v1.4.2` — 35 Targets)

> **Honesty policy:** Only combinations that have been directly executed and verified are marked with a runtime result. Every combination not live-tested in Minecraft is explicitly marked **`test edilmedi`** (not tested). Code-level / compile-time integration notes are listed separately from live playtest status.

## 1. Individual Mods

| Mod | Loaders / Versions Targeted | Code / Build Integration Status | Live Playtest Status (`1.4.2`) | Known Notes |
|---|---|---|---|---|
| **Sodium** | Fabric & NeoForge (`1.20.1` – `26.4.1`) | Config API (`PixelScaleSodiumConfig`) compiled on `1.21.11`, `26.1`–`26.4.1`; `MixinSodiumOptionsGUI` on `1.20.1`–`1.21.8`. | **test edilmedi** *(user test on earlier `1.3.x` build: MC 26.4 Fabric + Sodium `0.9.4+mc26.4` ran on RX 6600 Vulkan)* | Settings page exposes Basic tab + full UI button. |
| **Sodium Extra** | Fabric & NeoForge | No direct mixin conflicts detected statically. | **test edilmedi** | — |
| **Embeddium** | Forge `1.20.1`, `1.21.1` | Mod ID detected by `PixelScaleDiagnostics` (`sodium/embeddium/rubidium`). | **test edilmedi** | — |
| **Iris Shaders** | Fabric & NeoForge (`1.20.1` – `26.4.1`) | `IrisCompatBridge` detects shader pack state live, binds OpenGL `depthtex0`, applies exact `MatrixUtils.undoRevZ` Forward-Z projection sync (`gbufferProjection` post-`renderLevel`) & Vulkan Reverse-Z polarity sync, refines volumetric cloud vectors (Photon/Bliss), and auto-disables Projection Jitter when shaders are active. | **test edilmedi** *(user test on earlier `1.3.x` build: MC 26.4 Fabric + Iris `1.12.4+mc26.4` + ComplementaryUnbound `r5.10.1`)* | Auto-resolver sets `subPixelJitter = OFF` when Iris shaders are active; `negativeMipBias` is OpenGL-only. |
| **Distant Horizons** | Fabric / NeoForge / Forge | No dedicated DH depth-buffer integration yet; `flow_est.frag` adds a code-level contrast heuristic for sky-depth pixels (unverified live) and `known_issues.json` shows an informational warning in Troubleshooting when DH is installed. | **test edilmedi** | Distant LOD terrain renders outside vanilla/Iris `depthtex0`; live mitigation effect is unverified — if horizon warps, test with Depth Reprojection OFF. |
| **Voxy** | Fabric | No dedicated Voxy render-target integration implemented yet. | **test edilmedi** | — |
| **Vitrail** | Fabric | No dedicated Vitrail integration implemented yet. | **test edilmedi** | — |
| **ImmediatelyFast** | Fabric / NeoForge / Forge | No direct mixin target overlap with `GameRenderer` hooks; shared `SamplerCache` mutation removed and `GlStateGuard` preserves `GL_STENCIL_TEST` + `GL_UNPACK_ALIGNMENT`. | **test edilmedi** *(present in user's earlier `1.3.x` MC 26.4 Fabric session: `1.18.0+26.4`)* | — |
| **Create** | Fabric / NeoForge / Forge | No direct mixin conflicts detected statically; bidirectional optical flow handles moving contraptions conceptually, not live-verified on `1.4.2`. | **test edilmedi** | Moving contraptions rely on optical flow rather than depth reprojection alone. |

## 2. Popular Modpacks & Clients

| Environment | Loader / Type | Live Playtest Status (`1.4.2`) | Notes |
|---|---|---|---|
| **Fabulously Optimized** | Fabric | **test edilmedi** *(earlier `1.3.x` run observed)* | Includes Sodium, Iris, ImmediatelyFast. |
| **Simply Optimized** | Fabric | **test edilmedi** | — |
| **All the Mods (ATM9 / ATM10)** | Forge / NeoForge | **test edilmedi** | — |
| **Create Modpacks** | Forge / NeoForge / Fabric | **test edilmedi** | — |
| **Lunar Client** | Third-party launcher | **test edilmedi** | Custom UI/keybinds may override `F7/F8/F9`; use **Video Settings -> PixelScale** or **Controls -> Key Binds**. |
| **Multiplayer Servers** | Client-side only | Anti-cheat: **test edilmedi** | Pure client render mod; sends zero custom network packets. |

## 3. Minecraft Versions, Platforms & Graphics Backends

| Environment | Status (`1.4.2`) | Notes |
|---|---|---|
| **MC `1.20.1`, `1.21.1`, `1.21.4`, `1.21.8`, `1.21.11`, `26.1`–`26.4.1` (35 targets)** | **Supported** (compiled + `PixelScaleMixinAuditTest` passed across all 35 JARs; live `1.4.2` playtest **test edilmedi**). | Fabric (`12`), NeoForge (`11`), Forge (`12`). |
| **MC `1.21.5`, `1.19.2`, `1.16.5`** | **Unsupported** (no build target). | — |
| **Minecraft Bedrock Edition** | **Unsupported** (C++ RenderDragon engine; Java `.jar` mods cannot load). | — |
| **Windows MC `26.4` / `26.4.1` Vulkan (RenderPearl)** | Compile + `RenderPearlVulkanShaderTest` (SPIR-V validation) passed; live `1.4.2` playtest **test edilmedi**. | `negativeMipBias` is intentionally disabled on Vulkan (OpenGL texture hook only). **Developer observation (not a universal guarantee):** on AMD RX 6600 (Vulkan, `1.3.x`), disabling AMD Anti-Lag and enabling Minecraft's experimental DXGI Present resolved FG stutter. |
| **Windows MC `1.20.1` – `26.3` OpenGL 3.3** | Compile + JUnit suite passed; live `1.4.2` playtest **test edilmedi**. | Per-texture `LOCATION_BLOCKS` mip LOD bias (never mutates shared `SamplerCache`), `MatrixUtils.undoRevZ` Forward-Z sync with Iris `depthtex0`, and honest slowest-1% mean `1% Low` telemetry. |
| **macOS / Apple Silicon** | **test edilmedi** | macOS caps OpenGL at 4.1 Core and Vulkan relies on MoltenVK; no live Apple Silicon verification yet. |
| **Linux (Mesa / AMD / NVIDIA)** | **test edilmedi** | — |
| **Android Java Launchers (`MJLauncher` / `MojoLauncher` / `Zalith`)** | **Experimental / test edilmedi** (ANGLE ES 3.0 compile+link+draw verified; 1 earlier user video on `MojoLauncher` `Zink` + `Mali-G925`; Adreno `A73 5G`, `SD 8 Elite`, `Zalith`, `LTW`, `MobileGlues` **test edilmedi**). | Requires **OpenGL ES 3.0+** (`MobileGlues`, `LTW`, or `Zink/Turnip`). Legacy **GL4ES** safely falls back to passthrough with an in-game renderer notice. Mobile now skips unused half-res `Pyr1` allocations via single-pass 4×4 box downsampling. |

## 4. Reporting Compatibility Results

Use **PixelScale Settings -> Diagnostics & Tools -> Copy Diagnostic Report** (or **20s Benchmark -> Copy Result**) when submitting compatibility reports so evidence-backed entries can be added to `core/src/main/resources/assets/pixelscale/known_issues.json`.
