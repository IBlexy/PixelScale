# PixelScale v1.2.0 — Modpack Compatibility Matrix, Test Checklist & Native Backend Roadmap

## 1. Automated CI Gate (All 29 Targets)
Every commit runs `.github/workflows/build.yml`:
- **10 Fabric builds** (`1.20.1`, `1.21.1`, `1.21.4`, `1.21.8`, `1.21.11`, `26.1`, `26.1.1`, `26.1.2`, `26.2`, `26.3`)
- **9 NeoForge builds** (`1.21.1` – `26.3`) + **1 Legacy Forge `1.20.1` build**
- **9 Forge builds** (`1.21.1` – `26.3`)
- **`PixelScaleMixinAuditTest`**: Verifies every `@Mixin`, `@Inject`, `@Redirect`, `@ModifyVariable`, and `@Accessor` against the actual target Minecraft bytecode on each loader's classpath.
- **`PixelScaleTest`**: Verifies all 10 GLSL 330 Core shaders, Halton(2,3) projective jitter math, Reverse-Z / `[0,1]` depth conventions, hardware preset classification, GPU-aware dynamic resolution scaling, Iris buffer version sync, and `en_us`/`tr_tr` translation parity.

---

## 2. Major Modpack & Shader Smoke-Test Matrix

| Stack / Modpack | Key Mods | What to Verify |
| :--- | :--- | :--- |
| **Sodium + Iris + Complementary Unbound / Euphoria Patches** | Sodium `0.5–0.9+`, Iris `1.7–1.11+` | Shadow-pass caustics & underwater scattering (`isShadowPassActive`), animated shader water/clouds/auto-exposure (`SystemTimeUniforms` sync), automatic projection-jitter suppression when shaderpack is active. |
| **Create + Flywheel 1.0 / Colorwheel** | Create, Flywheel, Ponder | Rotating contraptions/waterwheels with FG `2x`/`3x`: Forward–Backward optical flow disocclusion repair keeps moving mechanical edges crisp; Ponder scenes maintain native UI text. |
| **Distant Horizons (LOD Terrain)** | Distant Horizons `2.x+` | Far LOD terrain transitions with TSR `67%` + FG `2x`: verify depth reprojection on hybrid near/LOD depth and clean sky boundary (`pureSky` lock). |
| **Physics Mod** | Physics Mod / Pro | Ocean waves, cloth, block-break particles: reactive chroma/luma mask + disocclusion fallback prevent particle smearing. |
| **Heavy RPG / Tech Modpacks** | Prominence II, ATM9/ATM10, Fabulously Optimized | First install starts safely `OFF`; `F8` -> **Auto-Tune Recommended Profile** picks optimal tier; CPU-heavy entity/chunk areas with Dynamic scale keep crisp resolution via async `GL_TIMESTAMP` GPU timing; GUI/Inventory screens automatically pause optical-flow pyramid to save GPU power. |

### Quick In-Game QA Pass (60 Seconds)
1. Press **`F8`** -> click **Auto-Tune Recommended Profile** -> verify GPU name & preset summary appear in gold banner.
2. Hold a sword/pickaxe and swing rapidly while turning camera with **FG 2x / 3x / 4x** -> verify zero jelly/bending on held item and zero ghost sword trail (`hand_mask.frag`).
3. Toggle **`F9` (Split-Screen Compare)** while panning across distant oak leaves & fences at **67% TSR** (Iris OFF) -> verify sub-pixel Halton jitter + negative mipmap LOD bias reconstruct crisp native-like edges on the right half vs raw low-res 1x FPS on the left half.
4. Enable **Corner Overlay HUD** -> verify live `GPU X.Xms`, `1% Low`, and 64-sample color-coded **Mini Frame-Time Graph** render cleanly.
5. Open Inventory (`E`) or Chat (`T`) -> verify crisp 100% native UI and lowered GPU load.

---

## 3. Long-Term Vision: Optional Native Hardware Backend (FSR 3.1 / XeSS JNI)
- **Default Universal Engine (Active Now):** Pure OpenGL 3.3 Core GLSL pipeline works across **Windows, Linux, and macOS** on NVIDIA, AMD, Intel, and Apple Silicon GPUs with zero external DLL/SO dependencies.
- **Optional Future Add-on (`pixelscale-native-vk`):**
  1. Load open-source licensed AMD FidelityFX SDK (`ffx_fsr3_x64.dll` / `.so`) and Intel XeSS SDK via LWJGL/JNI on supported Windows/Linux discrete GPUs.
  2. Share `scaledWorldTarget` color, pre-hand `currDepth`, and PixelScale's `flowSmoothed` / camera motion vectors via `GL_EXT_memory_object` (`glImportMemoryWin32HandleEXT` / `glImportMemoryFdEXT`) to a lightweight Vulkan queue without CPU readback.
  3. Automatic zero-crash fallback to PixelScale's built-in OpenGL 3.3 TSR + Bidirectional Flow engine whenever Vulkan interop or vendor libraries are unavailable.
