# LuxelWave

Client-side mod for Minecraft Java Edition 26.4.1, available for Fabric and NeoForge. The renderer uses Vulkan ray queries for primary visibility, shadows, diffuse global illumination and reflections.

[LuxelWave releases](https://github.com/andrey231/PathTracer/releases) · [VOLT screenshots](https://github.com/andrey231/VOLT#screenshots)

## Requirements

| Component | Tested configuration |
| --- | --- |
| Platform | Windows x64 |
| Minecraft | Java Edition 26.4.1, Vulkan backend |
| Java | JDK 25 |
| Fabric | Loader 0.20.1, Fabric API 0.170.1+26.4.1 |
| NeoForge | 26.4.1.7-beta |
| Sodium (optional) | 0.9.4 for the same loader |
| Distant Horizons (optional) | 3.5.0 for the same loader |

The renderer requires an NVIDIA GPU with Vulkan acceleration structure and ray query support. Installing Iris disables tracing. HDR output requires an scRGB-capable display configuration.

## Installation

Each loader has its own JAR. Install only the one that matches your profile.

| Loader | Install first | LuxelWave JAR |
| --- | --- | --- |
| Fabric | Fabric Loader and Fabric API for Minecraft 26.4.1 | `LuxelWave-fabric-<version>.jar` |
| NeoForge | NeoForge 26.4.1.7-beta or later for Minecraft 26.4.1 | `LuxelWave-neoforge-<version>.jar` |

1. Install the loader from the table. For NeoForge, run the [NeoForge installer](https://neoforged.net/), choose **Install client** and select the new NeoForge profile in the launcher. Fabric API is not needed there.
2. Place the matching LuxelWave JAR in the client profile's `mods/` directory. When upgrading from Path Tracer or an older LuxelWave, remove the old JAR first. All versions use the mod ID `pathtracer` and share the same settings.
3. Select Vulkan as the graphics backend or pass `--graphicsBackend vulkan` as a game argument.
4. Start the client. Initial resource loading includes shader compilation and GPU resource allocation.

Sodium is optional on both loaders. With it installed, the LuxelWave options appear in Sodium's video settings.

Distant Horizons is also optional on both loaders and never bundled. LuxelWave needs version 3.5.0 or later for Minecraft 26.4.1. To path trace its distant terrain, turn on **Distant Horizons LODs** in Video Settings. The option is experimental and off by default. See the [release notes](docs/RELEASE.md) for what it covers and its known limitations.

The mod includes a default shader pack. To install [VOLT](https://github.com/andrey231/VOLT) or another Pack API v1 implementation, place its ZIP or directory in `shaderpacks/`. Select the pack under **Options → Shader Packs** and confirm with **Done**.

| Control | Function |
| --- | --- |
| F7 | Toggle tracing while retaining scene data |
| F8 | Reload the active shader pack |
| Video Settings | Configure HDR, NVIDIA Reflex, frame generation, denoising, reflections, diffuse ray count and bounce count |
| Shader Settings | Edit the active pack's material, lighting and output parameters |

Settings are stored in `config/pathtracer.json`. The `pack` field accepts `builtin` or a pack filename. The `shaderPackOptions` map stores overrides by pack ID.

## Build and verification

Run the following commands from the repository root with JDK 25. Minecraft supplies LWJGL 3.4.3, including Vulkan, VMA and shaderc.

```powershell
.\gradlew.bat build
.\gradlew.bat vkProbe
.\gradlew.bat packCheck
.\gradlew.bat :fabric:runClient
.\gradlew.bat :neoforge:runClient
```

Name the module when you start a client. Plain `runClient` starts both loaders at once. The Fabric client uses `run/` as its game directory and includes Sodium. The NeoForge client uses `neoforge/run/`. To test Sodium there, place its NeoForge JAR in `neoforge/run/mods/`.

`build` writes one client JAR per loader.

| Module | Contents | Output |
| --- | --- | --- |
| `common/` | Renderer, shaders, game integration, shared Mixins and optional Sodium support. Compiled against unmodified Minecraft, without loader APIs | None, compiled into both JARs |
| `fabric/` | Fabric entry point and metadata, `vkProbe` and `packCheck` | `fabric/build/libs/LuxelWave-fabric-<version>.jar` |
| `neoforge/` | NeoForge entry point, metadata and one NeoForge-only Mixin | `neoforge/build/libs/LuxelWave-neoforge-<version>.jar` |

Code in `common/` reaches the loader through the `dev.pathtracer.mc.Platform` interface, which each loader module implements.

The VOLT submodule is optional for a mod-only build. To build both JARs and VOLT, package a ZIP for each loader and generate SHA-256 checksums in `build/public/`, install Python 3.11 or later and run the following commands.

```powershell
git submodule update --init --recursive
python tools/release.py
```

## Renderer

- **Geometry.** Worker threads tessellate 16 × 16 × 16 block sections. Each section has a compacted bottom-level acceleration structure (BLAS). Dynamic geometry includes entities, block entities, items, text and particles. The renderer rebuilds the top-level acceleration structure each frame. Reflections include captured mobs and the local player model in first-person view. When reflections are enabled, nearby living entities within 32 blocks can appear even outside the camera frustum. More distant mobs still depend on normal visibility checks.
- **Water.** Nearby water shows the terrain below the surface. The transition to distant shading spans 36 to 96 blocks. Animated caustics modulate direct sunlight underwater.
- **Diffuse GI.** Choose one, two (default) or three bounces. The extra bounce carries light deeper into shaded interiors. The diffuse ray budget applies only without Ray Reconstruction.
- **Volumetric clouds.** VOLT 0.3.3 can switch between Minecraft clouds and a streamed library of 172 cloud shapes. Enable clouds in Video Settings first. The first cloud reflection on horizontal water uses half the internal width and height with temporal accumulation. The two history buffers use 28.1 MiB at 2560 × 1440 internal resolution.
- **Lighting.** A spatial grid indexes block emitters. The shader evaluates up to 64 candidates per pixel. Diffuse and specular paths use separate buffers. Water, glass and weather have dedicated shading paths.
- **ReSTIR DI.** With either denoiser and diffuse GI or reflections enabled, static primary hits in cells containing more than eight block lights use two reservoirs per pixel. Each reservoir draws eight stratified candidates and combines them with reprojected samples from the previous pixel and a nearby pixel. Reuse requires compatible depth, geometric normal and ordered light list. Visibility is traced again for the selected lights. The two history buffers require 32 bytes per screen pixel. With denoising off or both indirect passes disabled, primary hits use exhaustive direct lighting. Direct lighting at secondary hits uses weighted light sampling.
- **ReSTIR GI.** Enabled automatically with diffuse GI and either denoiser. The legacy restirGi configuration field is ignored. Both modes reconnect a neighboring path from the previous frame, correct its solid angle and test visibility. Sky paths retain their direction. The built-in denoiser also uses a reprojected temporal reservoir with a maximum path age of five frames and a stored sample count capped at two. Ray Reconstruction stores one fresh sample per diffuse sampling location. A visible neighbor contributes up to 25% of the indirect estimate. Its weight falls as the receiver displacement grows relative to the bounce distance or the solid-angle correction departs from unity. Dynamic receivers, glass crossings and glossy endpoints bypass history storage. This bounded approximation can introduce bias near occlusion boundaries and lag during lighting changes. Two 32-byte buffers per sampling location require 225 MiB at 2560 × 1440 with full-resolution Ray Reconstruction or 56.25 MiB with either half-resolution path.
- **Materials.** LabPBR 1.3 normal and specular maps use the `_n` and `_s` suffixes. Resource reloads rebuild the corresponding atlases. Missing maps use neutral defaults.
- **Reflections.** Smooth mirrors can reflect other mirrors, up to three specular bounces in total. Reflected surfaces sample lighting independently of the block GI cache. With diffuse GI and at least two bounces enabled, mirror reflections use paired directions to estimate indirect light. On smooth, highly reflective opaque surfaces, NVIDIA Ray Reconstruction uses depth and motion from the reflected scene.
- **World GI cache with native NVIDIA RR.** Each eligible diffuse pixel traces its own ray. Static rough surfaces share lighting across diffuse hits. The base key identifies a block, face normal and plane offset. Direct lighting variance and sample count select a 2x2, 4x4 or 8x8 subdivision when needed. On high-contrast faces, a hit reuses lighting only from a matching subdivision with at least 12 samples and low variance. Otherwise the renderer evaluates the hit directly. Each hit retains its material response. Two 8 MiB hash tables and a 2 MiB staging buffer support up to 32,768 training samples per frame. Small shadows may soften and lighting changes may take several frames to converge.

- **Half-res GI for NVIDIA RR.** This optional mode traces one diffuse path per 2×2 pixel group. The sampled pixel rotates each frame. Weighted secondary lighting examines up to eight candidates per hit. Depth and surface normals guide temporal accumulation and reconstruction at output resolution. Direct lighting and reflected geometry retain their full resolution. Thin edges can flicker or lose indirect light when surrounding samples belong to different surfaces.
- **Denoising.** Available modes are Off, Built-in and NVIDIA. On Windows x64, [Ray Reconstruction](tools/ngx/README.md) loads NGX components from the installed driver through the Java Foreign Function and Memory API. Initialization failure selects the built-in denoiser.
- **DLSS.** With NVIDIA denoising and either diffuse GI or reflections enabled, select DLAA (native), Quality, Balanced or Performance in Video Settings. Until you choose one, the renderer uses Quality at 3840 × 2160 and above and DLAA at lower resolutions. The installed driver handles both reconstruction and upscaling. No extra DLL or mod is needed.
- **LuxelWave Frame Generation ×2 (experimental).** With NVIDIA Ray Reconstruction active, turn on Frame Generation in Video Settings. LuxelWave uses its own Vulkan shader to interpolate an extra frame using motion vectors and depth. The HUD stays at the game update rate. Generation pauses when history resets or no extra swapchain image is available. F3 shows total FPS, the generated contribution and the original render rate whenever Vulkan accepts generated frames. Interpolation can add latency and cause artifacts around moving objects. The option defaults to off.
- **NVIDIA Reflex Low Latency.** In Video Settings, choose Off (default), On or On + Boost. Boost can increase GPU power consumption. Reflex uses the installed Vulkan driver without an extra DLL. The control is disabled when the driver lacks `VK_NV_low_latency2`. Frame Warp is not included.
- **Output.** The default pack uses ACES 2.0 transforms for SDR and HDR. [The LUT generator](tools/bake_aces_lut.py) uses OpenColorIO 2.5.1 and NumPy. HDR uses a 1,000-nit transform and scRGB presentation. The renderer falls back to SDR if scRGB is unavailable.

## Pack API v1

Compiled shaders are stored in `.cache/pathtracer/shaders` under the game directory. The renderer compiles 17 shader passes and then builds their Vulkan pipelines using up to eight workers per stage. The shader cache keeps up to 128 individual pass entries. Changes to included GLSL or effective shader options select a new entry. Unreadable or damaged entries are recompiled. You can remove this directory while the game is closed.

DLSS handles temporal reconstruction at the selected scale. The renderer evaluates unobstructed Overworld sky at output resolution.

The compiler resolves GLSL includes in Java and inserts five modules from `pack.json` into the compute shader. See the [default manifest](common/src/main/resources/assets/pathtracer/shaderpacks/default/pack.json), [frame and material types](common/src/main/resources/assets/pathtracer/shaders/pt/api.glsl) and [LabPBR decoder](common/src/main/resources/assets/pathtracer/shaders/pt/labpbr.glsl).

| Module | Functions |
| --- | --- |
| `material` | `PtSurface pt_material(PtMaterialInput m)` |
| `brdf` | `vec3 pt_brdf(PtSurface s, vec3 ng, vec3 wi, vec3 wo)` returns the BRDF multiplied by the incident cosine |
| `sky` | `vec3 pt_sky(vec3 dir)`, `vec3 pt_cloud(vec3 n, vec3 color)`, `vec3 pt_sun_irradiance()`, `vec3 pt_moon_irradiance()` |
| `lights` | `vec3 pt_block_light(vec3 color, float level, float dist)` |
| `tonemap` | `vec3 pt_tonemap(vec3 hdr)` |

Set `"options_file": "options.glsl"` in the manifest to expose [shader options](common/src/main/resources/assets/pathtracer/shaderpacks/default/options.glsl).

```glsl
// @group Image
#define PT_TONE_MAPPING true // [false true] Tone mapping | Uses the pack's tone mapping.
#define EXPOSURE 1.0 // [0.05..8.0] Exposure | Adjusts brightness before tone mapping.
#define QUALITY 2 // [1 2 4] Quality
```

Boolean pairs create toggles, numeric ranges create sliders and lists create cycling selectors. A vertical bar separates the label from the tooltip. The compiler injects selected values as global macros and converts booleans to 0 or 1. The legacy manifest field `options` is also supported.

- `PT_SKY_LIGHT_PERCENT` scales diffuse sky lighting. The default is 200.
- `pt_reflectedSky` is true while `pt_sky` is evaluated for a reflection. Direct light already adds a sun highlight, so a pack can dim a bright sun disc there. Check for `PT_REFLECTED_SKY` before using it.
- `PT_MOON_PHASE` is the moon phase as a float: 0 at full moon, 2 at the third quarter, 4 at new moon and 6 at the first quarter. Older versions of the mod do not define it.
- `PT_CLOUD_SHADOW_STRENGTH` sets how much sunlight and moonlight Minecraft clouds block, from 0 to 1. The default is 0.65. Packs with volumetric clouds implement `pt_cloud_shadow` instead. They can also define `PT_COARSE_CLOUD_SHADOW(pos, light)` as a cheaper version for light bounces and fog. `PT_TRACE_WATER_VOLUME(o, d, limit, first, color)` can replace `pt_trace_volume` for clouds reflected in water.
- `PT_TONE_MAPPING` enables the pack's output transform by default. The helper `pt_aces2_srgb` converts linear Rec.709 to encoded sRGB.
- `PT_LAVA_BOUNCE` scales the light that diffuse rays pick up from lava in the Overworld. The default is 6. With diffuse GI enabled, Overworld lava is not in the light grid. Large lava lakes overflowed the grid cells, which left visible brightness edges on cave walls.
- Define `PT_BLOCK_LIGHT_BOUNDED_RANGE` only if `pt_block_light` returns zero for distances greater than or equal to `level + 1`. This allows early distance culling.
- Define `PT_AMBIENT_LIGHT` and implement `vec3 pt_ambient_light()` to add uniform linear ambient light to every surface. `pt.ambientLight.rgb` holds the sRGB ambient color Minecraft defines for the current dimension. In the Nether, `pt.skyColor.rgb` holds the fog color.

### Optional atmospheric haze

Define `PT_ATMOSPHERIC_HAZE` and implement `vec4 pt_atmospheric_haze(vec3 dir, float distance, float skyAccess, float renderDistance)` in the sky module. The arguments are the normalized world-space view direction, ray length in blocks, normalized skylight at the hit and horizontal render distance in blocks. Return linear RGB and opacity. The renderer applies the result to primary geometry in the Overworld before particle and weather overlays. Underwater views use the water volume instead.

### Optional volumetric fog

Declare `PT_VOLUMETRIC_FOG` as a boolean pack option and implement `vec4 pt_fog_medium(float altitude, float distance, float cosine, vec3 incident, vec3 local)` in the sky module. The inputs are world height, distance in blocks, the view ray's dot product with the dominant celestial light direction, shadowed celestial irradiance and local lighting. Return a linear RGB scattering source function and extinction per block in alpha.

The renderer integrates 32 logarithmic slices over 127 blocks per 12 × 12 pixel tile and interpolates accumulated scattering and opacity at the first hit. The volume runs in Overworld air and composites in front of optional distant haze.

## Development

The development client reloads modified shaders automatically.

| Gradle argument for `:fabric:runClient` or `:neoforge:runClient` | Function |
| --- | --- |
| `"-Ppathtracer.world=New World"` | Open a local save |
| `-Ppathtracer.validation=true` | Enable Vulkan validation layers from the Vulkan SDK |
| `-Ppathtracer.noGrab=true` | Never grab the mouse, for automated tests. Disables mouse look |
| `-Ppathtracer.gpuav=true` | Enable GPU-assisted validation |
| `-Ppathtracer.profilePasses=true` | Enable per-pass GPU timing |
| `-Ppathtracer.debug=nocompact` | Disable BLAS compaction for memory comparisons |
| `-Ppathtracer.debug=checktlas` | Check TLAS consistency |
| `-Ppathtracer.zgc=true` | Use ZGC |

Use `gradlew.bat genSources` for IDE sources. To compare the in-game screenshot with the presented Windows client area, install Pillow 11.2.1 or later and windows-capture 2.0.1 or later for background Vulkan capture.

```powershell
python tools/capture_minecraft_window.py path/to/endpoint.json build/minecraft-window.png
```

## License

LuxelWave is licensed under the [Mozilla Public License 2.0](LICENSE) (MPL-2.0).
