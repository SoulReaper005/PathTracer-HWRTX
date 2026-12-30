# Project: PathTracer-HWRTX (Hardware Ray Tracing for Minecraft 26.4.1)

## Environment & Baseline
- **Repo Path:** `C:\PathTracer-HWRTX-DEV\PathTracer-HWRTX`
- **OS / Shell:** Windows, PowerShell
- **Toolchain:** JDK 25, Gradle Wrapper (`.\gradlew.bat`), LunarG Vulkan SDK
- **Target:** Minecraft Java `26.4.1`, on Fabric (Fabric Loader, Fabric API) and NeoForge `26.4.1.7-beta`
- **GPU Target:** NVIDIA GeForce RTX 5090 (hardware `VK_KHR_ray_query` + `VK_KHR_acceleration_structure`)
- **Graphics Backend:** `fabric/build.gradle` and `neoforge/build.gradle` already pass `--graphicsBackend vulkan` to the dev clients.
- **Validation Note:** `VK_KHR_dynamic_rendering` is required alongside `VK_KHR_maintenance5` for Vulkan validation on MC's Vulkan 1.2 device.
- **External VUIDs:** with Distant Horizons 3.5.0 installed, `VUID-VkBufferCopy-size-01988` and `VUID-vkDestroyDevice-device-05137` come from that mod itself, also with our LOD setting off. Do not chase them. Any other VUID still counts as ours.
- **Baseline Status:** Builds cleanly with zero `VUID-` validation errors on Fabric and NeoForge, each with and without Sodium, including HDR (scRGB), Reflex (`On + Boost`), 2× frame gen, DLSS/DLAA, native Sodium UI, skipped duplicate meshing, and Nether ambient/shadow-lift lighting.

## Module Layout
| Module | Contents | Jar |
| --- | --- | --- |
| `common/` | `dev.pathtracer.core`, `dev.pathtracer.mc` (with `mixin` and the Sodium-only `compat`), `dev.pathtracer.tools`, shaders and other assets, `pathtracer.mixins.json`, `pathtracer.sodium.mixins.json` | none, never shipped alone |
| `fabric/` | `dev.pathtracer.fabric`, `fabric.mod.json`, `vkProbe`, `packCheck` | `fabric/build/libs/LuxelWave-fabric-<version>.jar` |
| `neoforge/` | `dev.pathtracer.neoforge`, `META-INF/neoforge.mods.toml`, `pathtracer.neoforge.mixins.json` | `neoforge/build/libs/LuxelWave-neoforge-<version>.jar` |

- `common` compiles against unmodified Minecraft (NeoForm). Each loader module then compiles common's sources into its own jar through `gradle/loader.gradle`.
- `common` must not reference Fabric or NeoForge classes. It reaches the loader through `dev.pathtracer.mc.Platform`, which `FabricPlatform` and `NeoForgePlatform` implement as a `ServiceLoader` service.
- `ClientChunkCacheMixin` in `neoforge/` reports chunk unloads that NeoForge has no event for. Without it, sections of replaced chunks are never freed.
- Dependency versions are in `gradle.properties`.
- `python tools/release.py` builds both jars and VOLT, checks them, and writes a ZIP per loader and checksums to `build/public/`. File names in `docs/RELEASE.md` must match the version.

## Core Architecture Rules
1. **Extend, don't rewrite:** Do NOT rebuild the core BLAS/TLAS acceleration structure pipeline or chunk meshing engine from scratch unless explicitly asked. Build on top of the existing Vulkan ray-query renderer and Pack API.
2. **Sodium is optional:** Do not recreate Sodium's rendering optimizations. Integrate with Sodium as an `implementation` dependency in `fabric/` (this Loom plugin has no `modImplementation`) and `compileOnly` in `common/` and `neoforge/`. Never bundle it (`include` or `jarJar`). List it under `suggests` in `fabric.mod.json` and as `optional` in `neoforge.mods.toml`. The mod must launch and work without Sodium, so keep every reference to Sodium classes inside `dev.pathtracer.mc.compat`. Hook into/extend its video settings menus when it is present.
3. **Ray Queries First:** Prefer inline ray tracing (`VK_KHR_ray_query`) over full `VK_KHR_ray_tracing_pipeline` / SBT unless specifically instructed.
4. **Multi-loader:** Keep pure rendering, Vulkan, shader, and config logic decoupled from Fabric-specific APIs in the shared `common` module so both Fabric and NeoForge share the same core code.
5. **No speculative refactors:** Make minimal, targeted changes. Never delete working shaders or Mixins without explaining why first.

## Build & Verification Loop
- After code changes, run:
  `.\gradlew.bat build`
  This builds both jars. Use `:fabric:build` or `:neoforge:build` for one.
- For validated runtime tests, run the client of one loader:
  `.\gradlew.bat :fabric:runClient "-Ppathtracer.validation=true" "-Ppathtracer.noGrab=true"`
  `.\gradlew.bat :neoforge:runClient "-Ppathtracer.validation=true" "-Ppathtracer.noGrab=true"`
  **Always pass `-Ppathtracer.noGrab=true` in automated launches.** The user works on this PC, and without it the game takes the cursor and their mouse turns the camera. Leave it out only for manual play, since it disables mouse look.
  Always name the module, because plain `runClient` starts both clients.
  **Do NOT pass `--args`**, because it overrides other launch arguments including `--gameDir`.
  Add `"-Ppathtracer.world=<save folder>"` to load straight into a world.
- Test changes to `common` on both loaders.
- **Game directories:** `:fabric:runClient` uses the root `run\` folder and `:neoforge:runClient` uses `neoforge\run\`. Automated Fabric tests must use an isolated temporary folder, so that `run\saves\New World` and `run\options.txt` are never overwritten. Save this as `isolated.gradle` outside the repo:
  ```groovy
  gradle.projectsEvaluated { g ->
    g.rootProject.project(':fabric').tasks.named('runClient') { t ->
      def dir = new File(System.getenv('ISO_PROFILE'))
      t.internalRunDir.set(dir)
      t.args '--gameDir', dir.absolutePath
      t.jvmArgs '-Dpathtracer.noGrab=true'
      if (System.getenv('ISO_NOSODIUM')) t.jvmArgs '-Dfabric.debug.disableModIds=sodium'
    }
  }
  ```
  Then create the folder, set `$env:ISO_PROFILE` to its full path and add `-I <path>\isolated.gradle` to the Fabric command.
- **Sodium:** the Fabric client includes it. To run it without Sodium, also set `$env:ISO_NOSODIUM = '1'` with the init script above. Passing `-Dfabric.debug.disableModIds=sodium` to Gradle has no effect, because it does not reach the game's JVM. The NeoForge client runs without it. To test with it, put Sodium's NeoForge jar in `neoforge\run\mods\`.
- When checking runtime behavior or crashes, inspect `logs\latest.log` in the game directory that was used for `VUID-` Vulkan validation layer errors, `VK_ERROR_DEVICE_LOST`, and Mixin apply failures.
- Commit to Git after every verified working milestone before starting the next feature.

## Visual Verification
- After launching the dev client for any visual, UI, shader, or RT change, capture the `Minecraft` window with PowerShell and inspect the rendered frame for missing textures, black screens, broken shadows, or UI overlaps before committing. Save this as a `.ps1` file outside the repo and run it with `powershell -ExecutionPolicy Bypass -File <script> -Out <file.png>`:
  ```powershell
  param([Parameter(Mandatory)][string]$Out)
  Add-Type -AssemblyName System.Drawing
  Add-Type @"
  using System; using System.Runtime.InteropServices;
  public class Win {
    public struct Rect { public int L, T, R, B; }
    public struct Pt { public int X, Y; }
    [DllImport("user32.dll")] public static extern bool SetProcessDPIAware();
    [DllImport("user32.dll")] public static extern bool GetClientRect(IntPtr h, out Rect r);
    [DllImport("user32.dll")] public static extern bool ClientToScreen(IntPtr h, ref Pt p);
    [DllImport("user32.dll")] public static extern bool SetWindowPos(IntPtr h, IntPtr after, int x, int y, int w, int t, uint f);
  }
  "@
  $game = @(Get-Process java, javaw -ErrorAction SilentlyContinue | Where-Object MainWindowTitle -like 'Minecraft*')
  if ($game.Count -ne 1) { throw "Expected one Minecraft window, found $($game.Count)" }
  $h = $game[0].MainWindowHandle
  [void][Win]::SetProcessDPIAware()
  [void][Win]::SetWindowPos($h, [IntPtr](-1), 0, 0, 0, 0, 0x13)  # topmost, without moving or focusing it
  Start-Sleep -Milliseconds 400
  $r = New-Object Win+Rect; $p = New-Object Win+Pt
  [void][Win]::GetClientRect($h, [ref]$r); [void][Win]::ClientToScreen($h, [ref]$p)
  $bmp = New-Object System.Drawing.Bitmap $r.R, $r.B
  [System.Drawing.Graphics]::FromImage($bmp).CopyFromScreen($p.X, $p.Y, 0, 0, $bmp.Size)
  $bmp.Save($Out, [System.Drawing.Imaging.ImageFormat]::Png)
  [void][Win]::SetWindowPos($h, [IntPtr](-2), 0, 0, 0, 0, 0x13)
  ```
  Remove the two-space indent when saving, since `"@` must start its line. The window must not be minimized.
