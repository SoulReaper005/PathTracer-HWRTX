# LuxelWave · 0.1.0-beta.11 | VOLT · 0.3.2

## Установка

Клиентский мод для Minecraft Java Edition 26.4.1. Для Fabric и NeoForge выпускаются отдельные JAR-файлы. Проверенная конфигурация — Windows x64, Java 25, NVIDIA GeForce RTX 5090, Fabric Loader 0.20.1 с Fabric API 0.170.1+26.4.1 или NeoForge 26.4.1.7-beta. Sodium 0.9.4 необязателен. Требуется NVIDIA RTX с поддержкой Vulkan Ray Query. При установленном Iris трассировка отключается. Совместимость с другими модами рендеринга не проверена.

1. Создайте профиль для 26.4.1. Для Fabric установите Fabric Loader и Fabric API. Для NeoForge запустите установщик NeoForge 26.4.1.7-beta или новее и выберите Install client. Fabric API для NeoForge не нужен. Закройте игру. Удалите из папки mods предыдущую версию LuxelWave или Path Tracer, если она есть.
2. Скопируйте в mods игрового профиля один файл: LuxelWave-fabric-0.1.0-beta.11.jar для Fabric или LuxelWave-neoforge-0.1.0-beta.11.jar для NeoForge. На сервер мод устанавливать не нужно.
3. По желанию положите VOLT-0.3.2.zip в shaderpacks/ того же профиля. При обновлении перенесите ZIP из старой подпапки pathtracer в shaderpacks/. Удалите VOLT 0.3.1: в этой версии мода он неправильно рисует дальние облака. Оставьте ZIP упакованным. Папка resourcepacks предназначена для обычных текстур, включая LabPBR.
4. Запустите игру с графическим бэкендом Vulkan. При необходимости добавьте --graphicsBackend vulkan в аргументы игры. Дождитесь компиляции шейдеров на экране загрузки.
5. По умолчанию используется встроенный шейдер. Для VOLT откройте «Настройки → Шейдерпаки», выберите VOLT и нажмите «Готово».

Выберите от одного до трёх отскоков GI в настройках графики. Для объёмных облаков включите облака в игре и параметр Volumetric clouds в настройках VOLT 0.3.2.

F7 переключает трассировку, F8 перезагружает шейдер. Если частота кадров низкая, уменьшите дальность прорисовки и число отскоков GI. При проблемах с NVIDIA Ray Reconstruction выберите встроенный денойзер. HDR требует совместимого дисплея и включённого HDR в Windows. Для сброса настроек закройте игру и переименуйте config/pathtracer.json. К отчёту об ошибке приложите модель GPU, версию драйвера, список модов и относящиеся к сбою строки logs/latest.log без личных данных.

## Installation

Client only. Use Minecraft Java Edition 26.4.1 with Java 25. Fabric and NeoForge have separate JARs. Fabric needs Fabric Loader 0.20.1 and Fabric API 0.170.1+26.4.1. NeoForge needs version 26.4.1.7-beta or later and no Fabric API. Sodium 0.9.4 is optional. Tested on Windows x64 and a GeForce RTX 5090. Requires an NVIDIA RTX GPU with Vulkan ray queries. Iris disables tracing. Other rendering mods are untested.

1. Create a 26.4.1 profile. For Fabric, install Fabric Loader and Fabric API. For NeoForge, run the NeoForge installer and choose Install client.
2. Close the game. Remove any older Path Tracer or LuxelWave JAR. Copy one file into the profile's mods folder: LuxelWave-fabric-0.1.0-beta.11.jar for Fabric or LuxelWave-neoforge-0.1.0-beta.11.jar for NeoForge.
3. Optionally copy VOLT-0.3.2.zip into shaderpacks/ without extracting it. When upgrading, move the ZIP from the old pathtracer subfolder into shaderpacks/. Remove VOLT 0.3.1, which draws distant clouds incorrectly with this version of the mod. LabPBR textures go in resourcepacks separately.
4. Use Vulkan. If necessary add --graphicsBackend vulkan to the game arguments. Allow shader compilation to finish at startup.
5. The built-in pack is selected initially. Choose Options → Shader Packs → VOLT → Done to switch.

Choose one to three GI bounces in Video Settings. To use volumetric clouds, enable clouds in the game and turn on Volumetric clouds in VOLT 0.3.2.

F7 toggles tracing. F8 reloads the pack. Reduce render distance and GI bounces to improve performance. Switch to the built-in denoiser if NVIDIA Ray Reconstruction fails. HDR requires a compatible display and Windows HDR. To reset settings, close the game and rename config/pathtracer.json.

## Credits and distribution

The source code of this version of [LuxelWave](https://github.com/SoulReaper005/PathTracer-HWRTX) and [VOLT](https://github.com/SoulReaper005/VOLT) is available under the [Mozilla Public License 2.0](https://www.mozilla.org/MPL/2.0/). Both are modified versions of the original [LuxelWave](https://github.com/andrey231/PathTracer) and [VOLT](https://github.com/andrey231/VOLT) by andrey231. The license is included in the mod JAR at `META-INF/LICENSE` and in the shader pack ZIP at `LICENSE`.

ACES 2.0 output LUTs baked using OpenColorIO 2.5.1 and the CG configuration v4.0.0. NVIDIA NGX components are loaded from the installed driver where available. No game files, reference footage, NVIDIA binaries, Fabric dependencies or NeoForge files are included.

Unofficial Minecraft mod. Not approved by or associated with Mojang or Microsoft.
