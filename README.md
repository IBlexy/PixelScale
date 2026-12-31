# PixelScale v1.4.2

**PixelScale**, **PixelKingdom** tarafından Minecraft **1.20.1 – 26.4.1** sürümleri için **Fabric**, **NeoForge** ve **Forge** yükleyicilerine geliştirilmiş; yalnızca 3B dünyayı işleyip HUD/yazıları doğal çözünürlükte koruyan **Client-Side Kare Üretimi (Frame Generation)**, **Ölçekleme** ve **El Korumalı Motion Blur** modudur.

> **Teknik Şeffaflık:** PixelScale resmî NVIDIA DLSS, Intel XeSS veya AMD FSR 3 SDK'larını kullanmaz; kendi özel GLSL / SPIR-V **Derinlik Reprojeksiyonu + Çift Yönlü Optik Akış** kare üretimi, kendi zamansal ölçekleyicisi (**PixelScale TSR** / **TSR-Smooth**) ve uzamsal **AMD FSR 1.0 (EASU + RCAS)** geçişlerini çalıştırır. NVIDIA, AMD ve Intel kartlarda shadersız veya Iris Shaders ile çalışır (FPS artışı donanım ve sahneye göre değişir).

## v1.4.2 Öne Çıkan Özellikler
- **Temiz Başlangıç (`2x FG`, `%100 Native`):** İlk kurulumda otomatik ölçekleme veya profil dayatmadan yalnızca `2x` Kare Üretimi açık gelir; İlk Kurulum Sihirbazı isteğe bağlı 15 sn A/B testi yapılmadan ayar değiştirmez.
- **Katmanlı Sekmeli Ayar Ekranı (`F8` veya Görüntü Ayarları → PixelScale):** Temel, Gelişmiş, Uzman ve Teşhis & Araçlar sekmeleri, riskli değişikliklerde 10 sn **Koru / Geri Al**, **Regresyon Koruması**, **20 sn Sabit Sahne Kıyaslaması**, **JSON Profil İçe/Dışa Aktarma** ve PII temizlemeli **Teşhis Raporu**.
- **Gelişmiş El Korumalı Motion Blur & FG (`hand_mask.frag`, `motion_blur.frag`, `flow_interpolate.frag`):** Tam çözünürlüklü çift kanallı el maskesi ve Vulkan/OpenGL Iris derinlik uyumu.
- **MC `26.4` & `26.4.1` Vulkan (RenderPearl) + `1.20.1 – 26.3` OpenGL 3.3:** Paylaşılan `SamplerCache` koruması, `GlStateGuard` stencil/pixel-store koruması, gerçek en yavaş `%1` ortalaması `1% Low` telemetrisi ve Distant Horizons uzak LOD doku koruması.

## Çoklu Yükleyici & Hedef Sürüm Desteği (`1.20.1` – `26.4.1`, Toplam 35 JAR)

- **Fabric (12 sürüm):** `1.20.1`, `1.21.1`, `1.21.4`, `1.21.8`, `1.21.11`, `26.1`, `26.1.1`, `26.1.2`, `26.2`, `26.3`, `26.4`, `26.4.1`
- **NeoForge (11 sürüm):** `1.21.1`, `1.21.4`, `1.21.8`, `1.21.11`, `26.1`, `26.1.1`, `26.1.2`, `26.2`, `26.3`, `26.4`, `26.4.1` *(Eski NeoForge `1.20.1` kurulumları `mc1.20.1-forge.jar` dosyasını kullanabilir)*
- **Forge (12 sürüm):** `1.20.1`, `1.21.1`, `1.21.4`, `1.21.8`, `1.21.11`, `26.1`, `26.1.1`, `26.1.2`, `26.2`, `26.3`, `26.4`, `26.4.1`

Detaylı platform, mod ve test durumu için [docs/COMPATIBILITY.md](docs/COMPATIBILITY.md) dosyasına bakın.

## Kısayollar ve Erişim
- **`F8`** veya **Görüntü Ayarları → PixelScale** (veya Mod Menu / Mods → Config): Ayar ekranı
- **`F7`**: Anlık Aç / Kapat (ilk kurulumda saf `2x FG` açık gelir)
- **`F9`**: Canlı Bölünmüş Ekran Karşılaştırması

## Derleme ve Doğrulama (Build & CI)

Tüm 35 hedef `buildAll` ile derlenirken JUnit testleri (`PixelScaleTest` ve 10+ paket) ve otomatik Mixin bytecode denetimi (`PixelScaleMixinAuditTest`) çalıştırılır (`.github/workflows/build.yml`):

```powershell
# 1) Fabric (12 sürüm)
.\gradlew.bat buildAll --no-daemon

# 2) NeoForge (11 sürüm: 1.21.1–26.4.1) + Forge 1.20.1 SRG (LegacyForge ModDev)
.\gradlew.bat -p neoforge buildAll --no-daemon

# 3) Forge (11 sürüm: 1.21.1–26.4.1 via ForgeGradle 7)
.\gradlew.bat -p forge buildAll --no-daemon
```
