# Project: PathTracer-HWRTX (Hardware Ray Tracing for Minecraft 26.4.1)

## Environment & Baseline
- **Repo Path:** `C:\PathTracer-HWRTX-DEV\PathTracer-HWRTX`
- **OS / Shell:** Windows, PowerShell
- **Toolchain:** JDK 25, Gradle Wrapper (`.\gradlew.bat`), LunarG Vulkan SDK
- **Target:** Minecraft Java `26.4.1`, Fabric Loader, Fabric API (multi-loader NeoForge support planned later)
- **GPU Target:** NVIDIA GeForce RTX 5090 (hardware `VK_KHR_ray_query` + `VK_KHR_acceleration_structure`)
- **Graphics Backend:** ALWAYS launch/test with `--graphicsBackend vulkan`
- **Baseline Status:** Unmodified repo builds and loads into a world cleanly on Minecraft `26.4.1`.

## Core Architecture Rules
1. **Extend, don't rewrite:** Do NOT rebuild the core BLAS/TLAS acceleration structure pipeline or chunk meshing engine from scratch unless explicitly asked. Build on top of the existing Vulkan ray-query renderer and Pack API.
2. **Sodium is optional:** Do not recreate Sodium's rendering optimizations. Integrate with Sodium as an `implementation` dependency (this Loom plugin has no `modImplementation`), never bundle it with `include`, and list it under `suggests` in `fabric.mod.json`. The mod must launch and work without Sodium, so keep every reference to Sodium classes inside `dev.pathtracer.mc.compat`. Hook into/extend its video settings menus when it is present.
3. **Ray Queries First:** Prefer inline ray tracing (`VK_KHR_ray_query`) over full `VK_KHR_ray_tracing_pipeline` / SBT unless specifically instructed.
4. **Multi-loader Readiness:** Keep pure rendering, Vulkan, shader, and config logic decoupled from Fabric-specific APIs where practical so porting to NeoForge later is clean.
5. **No speculative refactors:** Make minimal, targeted changes. Never delete working shaders or Mixins without explaining why first.

## Build & Verification Loop
- After code changes, run:
  `.\gradlew.bat build`
- When checking runtime behavior or crashes, inspect:
  `run\logs\latest.log`
  Look specifically for `VUID-` Vulkan validation layer errors, `VK_ERROR_DEVICE_LOST`, and Mixin apply failures.
- Commit to Git after every verified working milestone before starting the next feature.