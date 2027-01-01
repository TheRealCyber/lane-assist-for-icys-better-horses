# Compatibility

## Minecraft versions

| Minecraft | Jar | Status |
|---|---|---|
| **26.3** | `lane-assist-icys-better-horses-1.1.0.jar` (main) | Primary target; compiled and tested against 26.3 |
| **26.4 / 26.4.1** | `lane-assist-icys-better-horses-1.1.0-mc26.4.jar` | Separate build; `fabric.mod.json` ranges are tightened per jar (`>=26.3 <26.4` / `>=26.4 <26.5`) so the wrong jar fails loudly instead of mysteriously |

Jar *filenames* omit "for" (`archives_base_name`); the mod id and everything inside keep the full name.

## Icy's Better Horses versions

| Better Horses | Status |
|---|---|
| **2.5.1** | Compile/test target for 1.0.0 (Modrinth ids `BfOHGMmM` for 26.3, `Ap2oTFim` for 26.4) |
| **2.1.8** | Supported: `fabric.mod.json` declares `>=2.1.8`, and the APIs this add-on uses (`BhGears`, `IHorseData.bh_getGaitGear/bh_isFreeLook`, `BhHorseKind.managed`, `HorseGearController.shift`, `BhHorseSteering.riddenRotation`, `BhEquineGait.advanceFor`) are unchanged between 2.1.8 and 2.5.1 (verified by bytecode diff) |

Mixin surfaces used: `BhHorseSteering.riddenRotation` (Better Horses, steering), `AbstractHorse.getRiddenRotation`
(vanilla, vanilla-server/unmanaged steering fallback), `AbstractHorse.getRiddenSpeed`
(vanilla, manual speed cap), `BhEquineGait.advanceFor` (Better Horses, gait animation),
`HorseGearController.tick` (Better Horses, auto-walk suppression & freecam camera guard),
`KeyboardInput.tick` (vanilla, freecam camera isolation), `LocalPlayer.aiStep` (vanilla, freecam
& vanilla-server drive) and `ClientInput` (vanilla, synthetic forward drive fields). All injected mixins use `require = 0`, so a future
rename degrades one feature instead of crashing.

## Building the 26.4 variant

The committed sources target 26.3. MC 26.4 changed `Screen.extractRenderState` to the 1-argument form
(mouse position via `GuiGraphicsExtractor.mouseX()/mouseY()`) - `Mth.clamp` was replaced by `Math.clamp` and
the HUD registration is dual-version safe in the committed sources, but the three screens
(`LaneAssistForIcysConfigScreen`, `JunctionListScreen`, `BlockSelectorScreen`) still declare the 26.3
4-argument override. To build the 26.4 jar:

1. In `gradle.properties` set `minecraft_version=26.4`, `loader_version=0.20.1`, `loom_version=1.20.2`,
   `fabric_api_version=0.169.5+26.4.1`, `better_horses_version=Ap2oTFim`, `modmenu_version=22.0.0-rc.3`.
2. In the three screens, change `extractRenderState(GuiGraphicsExtractor, int, int, float)` to
   `extractRenderState(GuiGraphicsExtractor)` (super call likewise), seeding `int mouseX = extractor.mouseX()`
   / `int mouseY = extractor.mouseY()` where the body uses them.
3. In `fabric.mod.json` set minecraft to `>=26.4 <26.5`, then `./gradlew clean test build` and rename the
   jar with the `-mc26.4` suffix. Revert steps 1-3 afterwards.

## Dependencies

| Mod | Required | Version |
|---|---|---|
| Fabric API | yes | matching your Minecraft version |
| Icy's Better Horses | yes | 2.1.8+ (2.5.1 tested) |
| Icy's Lib | yes (through Better Horses) | matching your Better Horses build |
| Mod Menu | no | optional settings screen |
| Freecam (`freecam`) | no | optional soft compatibility: lane assist keeps driving while the camera is detached. Tested with Freecam 1.6.1 for 26.3; any freecam that detaches `Minecraft.getCameraEntity()` is handled generically, and Freecam's "Control Player" mode is detected by reflection |

## Loader support

Fabric only. The add-on is client-side (`"environment": "client"`), which means it works in singleplayer and
on multiplayer servers - the server does not need it installed. The HUD badge, settings screen, junction memory
and manual speed cap are all client-side as well.
