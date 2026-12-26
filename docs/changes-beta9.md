## Changes since 0.1.0-beta.8

### Lighting and reflections

- Added a third diffuse GI bounce for deeper indirect lighting in rooms. Choose **1, 2 or 3** in Video Settings. The default remains 2.
- Clarified the separate diffuse ray budget. Ray Reconstruction uses one new direction per GI sample.
- Nearby block light changes now update the local light grid sooner. Large edits still rebuild in the background.
- Added secondary reflections from glass and reduced flicker on distant foliage and sun shafts near tree canopies.

### Rendering and performance

- Added optional **2× frame generation** with NVIDIA Ray Reconstruction. F3 reports generated frames and the base render rate. Interpolation can introduce artifacts and latency, especially during fast turns. It is off by default.
- Parallelized shader compilation and Vulkan pipeline creation. Added progress feedback when applying shader pack changes.
- Added a streamed BC4 cloud atlas with 172 shapes and up to 64 resident slots. The cloud pass runs at 70% of the internal render width and height.
- Updated the mod icon.

### Installation

Use Minecraft Java 26.3, Java 25, Fabric API and an NVIDIA RTX GPU with Vulkan ray queries. Install the JAR in `mods/`. The optional [VOLT 0.3](https://github.com/andrey231/VOLT/releases/tag/v0.3) ZIP goes in `shaderpacks/`. The combined archive includes both files and installation instructions. Select the new pack in game after upgrading.
