# LuxelWave · 0.1.0-beta.13 | VOLT · 0.3.3

## Что нового в 0.1.0-beta.13

- **Distant Horizons.** Мод трассирует дальний ландшафт (LOD) Distant Horizons 3.5.0 с тенями, отражениями и GI. Поддерживаются непрозрачный ландшафт и вода в Верхнем мире, а также Нижний мир и Край, где туман продолжается за дальность прорисовки и плавно скрывает LOD. Светятся лава и полные блоки с уровнем света от 12: светокамень, грибосвет, морские фонари, включённые лампы из красного камня.
- **Край загруженных чанков.** Вода и лава на границе загруженной области больше не наклоняются вниз, а вода, трава и листва не принимают там оттенок равнин. Исправление действует и без Distant Horizons.
- **Небо Края.** Во встроенном шейдере его яркость больше не зависит от времени суток, в которое игрок покинул Верхний мир.
- **Свет от предметов.** Факелы, фонари и другие светящиеся предметы освещают всё вокруг в руках игроков и мобов и когда лежат на земле.
- **Цвет источников.** Лампы из красного камня, медные лампы, лягушачий свет, печи, хранилища и другие блоки светят собственным цветом.
- **Тени облаков.** Облака закрывают солнце и луну, в том числе в тумане. Сила теней настраивается в обоих шейдерах.
- **Пещеры и стекло.** Тёмные места в пещерах больше не проваливаются в чёрный, а ночи стали светлее (параметр Shadow lift). Тень от цветного стекла получила более чистый цвет.
- **Производительность.** Быстрее считаются объёмные облака и их отражения в воде, GI рядом с факелами, дальний ландшафт и сцены с множеством светящихся предметов.
- **VOLT 0.3.3.** Новые параметры, по умолчанию выключенные: реалистичное небо (Realistic sky) с круглым солнцем и луной с настоящими фазами, звёзды и Млечный Путь (Realistic stars).

После смены параметра шейдера компиляция может занять до минуты.

Известные ограничения Distant Horizons:

- При стандартном вертикальном качестве Distant Horizons (Medium) лампы, встроенные вровень со стеной, могут исчезать на расстоянии. Чтобы они оставались видны, выберите в настройках Distant Horizons вертикальное качество Very High.
- Дальнее цветное стекло выглядит непрозрачным и не отбрасывает тень.
- Фонари, стержни Края и магма в LOD пока не светятся.

## Установка

Клиентский мод для Minecraft Java Edition 26.4.1. Для Fabric и NeoForge выпускаются отдельные JAR-файлы. Проверенная конфигурация — Windows x64, Java 25, NVIDIA GeForce RTX 5090, Fabric Loader 0.20.1 с Fabric API 0.170.1+26.4.1 или NeoForge 26.4.1.7-beta. Sodium 0.9.4 и Distant Horizons 3.5.0 необязательны. Требуется NVIDIA RTX с поддержкой Vulkan Ray Query. При установленном Iris трассировка отключается. Совместимость с остальными модами рендеринга не проверена.

1. Создайте профиль для 26.4.1. Для Fabric установите Fabric Loader и Fabric API. Для NeoForge запустите установщик NeoForge 26.4.1.7-beta или новее и выберите Install client. Fabric API для NeoForge не нужен. Закройте игру. Удалите из папки mods предыдущую версию LuxelWave или Path Tracer, если она есть.
2. Скопируйте в mods игрового профиля один файл: LuxelWave-fabric-0.1.0-beta.13.jar для Fabric или LuxelWave-neoforge-0.1.0-beta.13.jar для NeoForge. На сервер мод устанавливать не нужно.
3. По желанию положите VOLT-0.3.3.zip в shaderpacks/ того же профиля. При обновлении перенесите ZIP из старой подпапки pathtracer в shaderpacks/. Удалите старые ZIP-файлы VOLT: версия 0.3.1 неправильно рисует дальние облака. Оставьте ZIP упакованным. Папка resourcepacks предназначена для обычных текстур, включая LabPBR.
4. Запустите игру с графическим бэкендом Vulkan. При необходимости добавьте --graphicsBackend vulkan в аргументы игры. Дождитесь компиляции шейдеров на экране загрузки.
5. По умолчанию используется встроенный шейдер. Для VOLT откройте «Настройки → Шейдерпаки», выберите VOLT и нажмите «Готово».

Выберите от одного до трёх отскоков GI в настройках графики. Для объёмных облаков включите облака в игре и параметр Volumetric clouds в настройках VOLT 0.3.3.

Distant Horizons необязателен и не входит в JAR. Нужна версия 3.5.0 или новее для Minecraft 26.4.1 и вашего загрузчика. Положите её JAR в mods, затем включите «LOD из Distant Horizons» в настройках графики. По умолчанию параметр выключен. Он экспериментальный и требует больше видеопамяти.

F7 переключает трассировку, F8 перезагружает шейдер. Если частота кадров низкая, уменьшите дальность прорисовки и число отскоков GI. При проблемах с NVIDIA Ray Reconstruction выберите встроенный денойзер. HDR требует совместимого дисплея и включённого HDR в Windows. Для сброса настроек закройте игру и переименуйте config/pathtracer.json. К отчёту об ошибке приложите модель GPU, версию драйвера, список модов и относящиеся к сбою строки logs/latest.log без личных данных.

## What's new in 0.1.0-beta.13

- **Distant Horizons.** The distant terrain (LODs) of Distant Horizons 3.5.0 is now path traced, with shadows, reflections and GI. This covers opaque terrain and water in the Overworld, plus the Nether and the End, where fog continues past the render distance and fades the LODs out. Lava glows, and so do full blocks with a light level of 12 or more: glowstone, shroomlight, sea lanterns and lit redstone lamps.
- **Edge of loaded chunks.** Water and lava no longer slope down at the edge of the loaded area, and water, grass and leaves no longer pick up the plains tint there. This also applies without Distant Horizons.
- **End sky.** In the built-in pack, its brightness no longer depends on the time of day when you left the Overworld.
- **Light from items.** Torches, lanterns and other glowing items light their surroundings when a player or mob holds them and when they lie on the ground.
- **Light colors.** Redstone lamps, copper bulbs, froglights, furnaces, vaults and other blocks now glow in their own color.
- **Cloud shadows.** Clouds block sunlight and moonlight, also in fog. Both packs have a slider for the strength.
- **Caves and glass.** Dark spots in caves no longer turn pure black, and nights are brighter (Shadow lift setting). Stained glass casts a purer color.
- **Performance.** Volumetric clouds and their reflections in water, GI near torches, distant terrain and scenes with many glowing items take less GPU time.
- **VOLT 0.3.3.** Two new settings, both off by default: Realistic sky, with a round sun and a moon with real phases, and Realistic stars, with a faint Milky Way.

After you change a shader setting, compiling can take up to about a minute.

Known limitations with Distant Horizons:

- At Distant Horizons' default vertical quality (Medium), lamps set flush into a wall can disappear at a distance. Set its vertical quality to Very High to keep them visible.
- Distant stained glass looks opaque and casts no shadow.
- Lanterns, end rods and magma do not glow in LODs yet.

## Installation

Client only. Use Minecraft Java Edition 26.4.1 with Java 25. Fabric and NeoForge have separate JARs. Fabric needs Fabric Loader 0.20.1 and Fabric API 0.170.1+26.4.1. NeoForge needs version 26.4.1.7-beta or later and no Fabric API. Sodium 0.9.4 and Distant Horizons 3.5.0 are optional. Tested on Windows x64 and a GeForce RTX 5090. Requires an NVIDIA RTX GPU with Vulkan ray queries. Iris disables tracing. Other rendering mods are untested.

1. Create a 26.4.1 profile. For Fabric, install Fabric Loader and Fabric API. For NeoForge, run the NeoForge installer and choose Install client.
2. Close the game. Remove any older Path Tracer or LuxelWave JAR. Copy one file into the profile's mods folder: LuxelWave-fabric-0.1.0-beta.13.jar for Fabric or LuxelWave-neoforge-0.1.0-beta.13.jar for NeoForge.
3. Optionally copy VOLT-0.3.3.zip into shaderpacks/ without extracting it. When upgrading, move the ZIP from the old pathtracer subfolder into shaderpacks/. Remove older VOLT ZIPs. Version 0.3.1 draws distant clouds incorrectly. LabPBR textures go in resourcepacks separately.
4. Use Vulkan. If necessary add --graphicsBackend vulkan to the game arguments. Allow shader compilation to finish at startup.
5. The built-in pack is selected initially. Choose Options → Shader Packs → VOLT → Done to switch.

Choose one to three GI bounces in Video Settings. To use volumetric clouds, enable clouds in the game and turn on Volumetric clouds in VOLT 0.3.3.

Distant Horizons is optional and not included in the JAR. It must be version 3.5.0 or later for Minecraft 26.4.1 and your loader. Put its JAR in mods, then turn on Distant Horizons LODs in Video Settings. The option is off by default. It is experimental and uses more video memory.

F7 toggles tracing. F8 reloads the pack. Reduce render distance and GI bounces to improve performance. Switch to the built-in denoiser if NVIDIA Ray Reconstruction fails. HDR requires a compatible display and Windows HDR. To reset settings, close the game and rename config/pathtracer.json.

## Credits and distribution

The source code of this version of [LuxelWave](https://github.com/SoulReaper005/PathTracer-HWRTX) and [VOLT](https://github.com/SoulReaper005/VOLT) is available under the [Mozilla Public License 2.0](https://www.mozilla.org/MPL/2.0/). Both are modified versions of the original [LuxelWave](https://github.com/andrey231/PathTracer) and [VOLT](https://github.com/andrey231/VOLT) by andrey231. The license is included in the mod JAR at `META-INF/LICENSE` and in the shader pack ZIP at `LICENSE`.

ACES 2.0 output LUTs baked using OpenColorIO 2.5.1 and the CG configuration v4.0.0. NVIDIA NGX components are loaded from the installed driver where available. No game files, reference footage, NVIDIA binaries, Fabric dependencies or NeoForge files are included.

Unofficial Minecraft mod. Not approved by or associated with Mojang or Microsoft.
