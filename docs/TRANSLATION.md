# PixelScale Localization & Translation Guide

PixelScale uses standard Minecraft JSON language files shared across all 32 build targets (`1.20.1` – `26.4`, Fabric / NeoForge / Forge).

## File Location

```
core/src/main/resources/assets/pixelscale/lang/
├── en_us.json   (Reference locale — 215 keys, 100% complete)
└── tr_tr.json   (Turkish — 215 keys, 100% complete)
```

## Contributing a New Language

1. Copy `core/src/main/resources/assets/pixelscale/lang/en_us.json` to `<locale_code>.json` (lowercase, e.g., `de_de.json`, `es_es.json`, `fr_fr.json`, `ja_jp.json`, `ru_ru.json`, `zh_cn.json`).
2. Translate only the JSON string **values**; never rename keys.
3. Preserve all format specifiers (`%s`) and escaped literal percent signs (`%%`, e.g., `"%s: %s%%"` or `"1%% Low"`).
4. Save as UTF-8 without BOM and verify key parity against `en_us.json` (unit test `LocalizationParityTest` validates parity automatically).

## Key Categories (215 Total Keys)

| Prefix / Group | Count | Purpose |
|---|---:|---|
| `key.category.*`, `key.pixelscale.*` | 4 | Keybinding category and F7 / F8 / F9 shortcuts |
| `pixelscale.title`, `mod_name`, `video_button*`, `sodium.*`, `done`, `back`, `state.*`, `status.*` | 11 | Screen titles, Video Settings & Sodium entry buttons, common actions & states |
| `pixelscale.tab.*` | 4 | 4 settings tabs (`basic`, `advanced`, `expert`, `tools`) |
| `pixelscale.profile.*`, `pixelscale.option.profile`, `pixelscale.tooltip.profile` | 8 | Profile switcher (`auto`, `low_end`, `balanced`, `quality`, `battery`, `custom`) |
| `pixelscale.option.*` | 25 | Labels for all 24 settings + Recommended Preset action |
| `pixelscale.tooltip.*` | 25 | Detailed tooltips for all 24 settings + Recommended Preset action |
| `pixelscale.tri.*` | 4 | Tri-state labels (`auto`, `on`, `off`, `auto_resolved`) |
| `pixelscale.impact.*` | 5 | Performance / Quality impact badge labels (`none`, `low`, `medium`, `high`, `badge`) |
| `pixelscale.inactive.*` | 13 | Disabled-control tooltip reason explanations (e.g., `vulkan_unsupported`, `iris_active`, `fg_off`) |
| `pixelscale.fg.*` | 6 | Frame Generation mode names (`off`, `on_2x`, `on_3x`, `on_4x`, `adaptive`, `match_hz`) |
| `pixelscale.upscaler.*` | 4 | Upscaler engine names (`off`, `fsr1`, `fsr3`, `xess`) |
| `pixelscale.fsr.*` | 12 | Quality / scale preset labels (`off`, `native_aa`, `ss_125..200`, `ultra_quality..custom`) |
| `pixelscale.format.*` | 4 | Option/value, percent, and FPS formatting templates |
| `pixelscale.revert.*` | 3 | 10-second Keep / Revert safety prompt and buttons |
| `pixelscale.toast.*`, `pixelscale.chat.*`, `pixelscale.split.*`, `pixelscale.section.*` | 8 | Actionbar toggles, GL failure chat notice, split-screen badges, legacy section headings |
| `pixelscale.tools.*` | 14 | Tools tab buttons and clipboard/feature notices (Diagnostics, Troubleshooting, Wizard, Benchmark, Profile I/O) |
| `pixelscale.guard.*` | 4 | Regression Guard chat notice and 1-click disable banner |
| `pixelscale.wizard.*` | 16 | First-Run Setup Wizard UI and optional 15s A/B test progress/verdicts |
| `pixelscale.trouble.*` | 12 | Troubleshooting screen headers, empty mod-warnings state, and curated observation cards |
| `pixelscale.bench.*` | 17 | 20-second fixed-scene benchmark UI, progress messages, and results |
| `pixelscale.profile_io.*` | 16 | JSON profile export/import diff preview UI and validation error messages |

## Remaining Non-Localized Technical Literals (Audit)

The following strings are intentionally kept as compact technical identifiers / diagnostics rather than translated prose:

1. **F3 Debug & Corner HUD Telemetry (`PixelScaleTelemetry.java`):** Compact technical counters (`[PixelScale]`, `FG 2x`, `1% Low`, `Pass`, `CPU Submit`, `TSR-FSR`, `TSR-XeSS`, `FSR 1.0`, `Native AA 100%`, `MB`, `[Iris]`, `[Vulkan]`, `[OpenGL]`, `3x/4x Rec: 45+ FPS` on L170, and F3 non-GL fallback note on L61) stay pure-Java without `Component` dependencies so telemetry formatting runs headlessly in unit tests and remains copy-paste comparable across bug reports.
2. **Hardware Preset Summary Tag (`PixelScaleConfig.java` / `PixelScaleEngine.java`):** `applyRecommendedPreset()` returns a compact English hardware/preset summary string (e.g., `MAINSTREAM | 1080p -> TSR 67% + FG 2x`) shared with log output.
3. **Clipboard Diagnostic & Benchmark Reports (`PixelScaleDiagnostics.java`, `PixelScaleBenchmarkController.java`):** Plain-text English labels (`Mod Version`, `Backend`, `GPU`, `Mod OFF (10s)`, `Mod ON (10s)`) so issue reports from any locale are immediately readable by maintainers.
4. **Profile Import Diff Keys (`PixelScaleProfileCodec.java`):** Setting field identifiers (`frameGenMode`, `upscaleQuality`, etc.) and enum names (`ON_2X`, `QUALITY`) match the JSON schema verbatim so users can verify exact imported keys.
