# kotlinclient377

Native Kotlin Android client for Lost City 377.
Full plan and rationale: [`docs/android-client-plan.md`](../docs/android-client-plan.md).

**Current state: v0.28.0 — the world is interactive: locs change live (`LOC_ADD_CHANGE`/`LOC_DEL`/`LOC_ANIM` through the TS loc-change queue with the model-availability gate) and answer clicks — op rows + Examine from the pick menu, `interactWithLoc` routing (centrepiece sizes, `forceapproach`) and `OPLOC1-5` sends (`LiveLocTest`). v0.27.0 — ground items live: `UPDATE_ZONE_*` + `OBJ_ADD`/`OBJ_DEL`/`OBJ_COUNT`/`OBJ_REVEAL` decode into tile stacks (codegen now covers the engine's `ServerGameZoneProt`), items render as models stream in, and the click-menu picks them (Take/Examine rows, `OPOBJ1-5` sends with the TS adjacency route) — verified end to end against the live engine (`LiveGroundObjTest`). v0.26.0 — the world click-menu works on the live scene: long-press opens the TS minimenu subset (WALK + NPC/player options from `SET_PLAYER_OP` + `NpcType` tooltips), ops send the op-click route + `OPNPCn`/`OPPLAYERn`, examine echoes to the console; fixed the TS `LOCAL_PLAYER_INDEX` (2047) and the four-pass entity injection so always-on-top NPCs *and the local player* render (live-tested, `LiveMenuTest`). v0.25.0 — public chat round-trips between live sessions (`GameLoop.say` send path + `PlayerUpdate.CHAT` receive, newest-first 100-slot console queue drawn over the world frame). v0.24.0 — tap-to-walk works end to end on the live world: taps pick the ground tile through the render pass (TS `insideTriangle` hooks), route via the ported `tryMove` BFS and send `MOVE_GAMECLICK`; the server paths the player and the camera follows (TS `followCamera` orbit). v0.23.0 — the live world now has entities: NPCs and the local player decode from `NPC_INFO`/`PLAYER_INFO` (appearance, walk/turn/animation tick) and render into the scene frames (live-tested; the engine sends appearance blocks byte-reversed — handled). v0.22.0 — drag on the live world now orbits the camera (yaw wraps, pitch clamps; unit + live-tested). v0.21.0 — the game viewport now avoids the fold crease (`LayoutMath.fitAvoidingHinge`, unit-pinned for book + tabletop postures). v0.20.0 — the live world loads into the game surface: `GameLoop` logs in, builds the spawn zone and renders camera-controlled perspective frames on-device (dev auto-account Play button). v0.19.0: `World.renderAll` is now pinned pixel-exact with **real loc models** too (`SceneModelsParityTest`, offline from `testdata/models-live/`); v0.18.0: the world renders in *3D* on device: `World.renderAll` is ported and pinned pixel-exact against the TS reference (`SceneParityTest`, 512×334 frame), and the map build card now shows a real shaded perspective preview (with loc models from the live build). v0.17.0: the built world is *visible* on device: the map build card renders a top-down raster of the golden buffers (floors/overlay/shadow/indoors) under its counters. v0.16.0: loc models load and build for real: the map pipeline fetches the models the Lumbridge build needs (provider seam + reveal loop), runs the full `LocType.buildModel` chain (mirrors, recolors, scaling, hillskew, normals) on device, and the world converges identically tile-for-tile. Under it: the live map-build card (golden-parity core, 23 pinned checksums incl. the model-request set), the v0.13 live in-world session and the golden-parity model/renderer stack.** First-run server entry,
world probe (HTTP + game-WebSocket handshake), fold-aware layout profiles
(Pixel 10 / Pixel 10 Fold), gesture adapter with input counters, retained
`GameEngine` (sessions survive fold/rotate), settings, software-frame
placeholder renderer (765×503 letterbox), a "world cache" card that runs the
377 boot pipeline against the engine (`/crc` → eight Jag32 masters →
versionlists → on-demand model over the world WebSocket), and a "title
renderer" card that depacks the cached `title` jag (titlebox, logo, b12/q8
fonts, `title.dat` JPEG) through the ported `Pix2D` pipeline — the rasterizer
and font engine are golden-tested against the TS reference pixel-for-pixel.
The game port proceeds phase by phase per the plan; see
[`PORTING.md`](PORTING.md).

## Layout

| Path | Contents |
|---|---|
| `app/src/main/kotlin/rs/lostcity/client377/shell/` | Shell only (plan §6 rule: no game logic here) |
| `app/.../shell/fold/Profiles.kt` | Size-class → layout-profile logic (framework-free, unit-tested) |
| `app/.../shell/net/WorldProbe.kt` | World reachability against the engine's web/WS origin (port 8888 default) |
| `app/.../shell/game/` | Retained engine: render thread, world WebSocket, touch→game input adapter |
| `app/.../game/io/` | `Packet` (BE codec + `getcrc`), `Decompress` (bzip2/gzip), `JagFile` (Jag32 container) |
| `app/.../game/net/` | `CacheBootstrap` (crc + masters + versionlist), `OnDemandClient`/`OnDemandFraming` (world-WS cache service) |
| `app/.../game/cache/CachePipeline.kt` | Boot orchestration + master disk cache, feeds the home-screen cache card |
| `app/.../game/graphics/` | Ported `graphics` layer: `Pix2D` rasterizer, `Pix8`/`Pix32` sprites, `PixFont` bitmap fonts, `Colour`, `TitlePreview` demo |
| `app/.../game/dash3d/` | model decode (trailer metadata, delta vertices, strip faces) + `Pix3D` rasterizer (gouraud/flat/texture, lowDetail/hclip/trans) — golden geometry + pixel parity |
| `app/.../game/net/LoginSession.kt` | login92 handshake + ISAAC message framing — live-tested against a running engine |
| `app/.../game/constants/` | Engine-generated protocol constants (`gen-constants.ts`; drift-checked + golden-replayed) |
| `app/.../game/wordfilter/` | Chat word packer + filter (bad words/TLDs/domains/IPs) — golden parity vs the TS reference |
| `app/.../game/config/` | Decoders for the nine cache config types (npc/obj/loc/seq/flo/…) — full-set FNV parity vs the TS reference |
| `app/.../game/datastruct/` | `Linkable`/`LinkList`/`HashTable`/`LruCache`, `JString` (userhash + 56-bit hashes) |
| `app/.../game/util/` | `JavaRandom` (java.util.Random LCG), `JsUtil` (bigint helpers, `mulShift16`), `Arrays` factories |
| `testdata/models/` (workspace root) | Model-decode golden: raw .bin + FNV-1a geometry checksums (`capture-models.ts`) |
| `testdata/pix3d/` (workspace root) | Pix3D + worldRender golden: table/texture/pixel-buffer checksums (`capture-pix3d.ts`) + 152 model-render checksums (`capture-worldrender.ts`) |
| `testdata/net/` (workspace root) | Login-stack golden: ISAAC vectors + rsaenc/pjstr (`capture-net.ts`) |
| `testdata/constants/` (workspace root) | Protocol constants golden (engine → `gen-constants.ts`) |
| `testdata/wordfilter/` (workspace root) | Word-filter golden: 57 samples × filter/pack/sanitize (`webclient289/scripts/capture-wordfilter.ts`) + `wordenc.jag` |
| `testdata/config/` (workspace root) | Config golden: full-set checksums + samples (`webclient289/scripts/capture-config.ts`) + `config.jag` |
| `testdata/graphics/` (workspace root) | Golden pixel fixtures + `title.jag` captured from the TS reference (`webclient289/scripts/capture-graphics.ts`) |
| `apk/lostcity377-shell-v0.23.0-debug.apk` (workspace root) | Built artifact + sha256 |

## Build

Prerequisites: JDK 17, Android SDK (platform 35, build-tools 35.0.0).

```sh
export JAVA_HOME=/path/to/jdk-17
export ANDROID_HOME=/path/to/Android/Sdk
echo "sdk.dir=$ANDROID_HOME" > local.properties
./gradlew assembleDebug testDebugUnitTest
# APK: app/build/outputs/apk/debug/app-debug.apk
```

This machine (wgelyjr@lostcity377 dev box) uses
`JAVA_HOME=$HOME/toolchain/jdk-17`, `ANDROID_HOME=$HOME/Android/Sdk`,
Gradle 8.11.1 via the wrapper.

## Install (test targets: Pixel 10, Pixel 10 Fold)

```sh
~/Android/Sdk/platform-tools/adb install -r apk/lostcity377-shell-v0.23.0-debug.apk
```

Debug-signed (Android debug key). Enable "install unknown apps" for adb/a
file manager on the phones.

## Using the shell

1. Launch **LC 377**, enter the world address (e.g. `192.168.1.20`, default
   port **8888** — the engine's `WEB_PORT` on Linux).
2. **Probe world** checks the HTTP route and the game WebSocket handshake.
3. **Connect & Play** opens the world socket and shows the canvas frame with
   live gesture counters (tap / long-press / drag / pinch). Long-press is
   the default right-click gesture; two-finger tap is the alternative in
   settings.
4. **World cache → check** runs the phase-1 pipeline (masters download +
   CRC verify + versionlist parse + one on-demand model over the world
   WebSocket); progress and a summary render in the card. Run against the
   engine on the same LAN (or an emulator-visible host).
5. **Title renderer → render** (after a cache check) draws the ported
   pipeline's composition of real cache art — titlebox, logo, b12/q8 text —
   inline in the app.
6. On a Pixel 10 Fold the layout profile and posture readout switch live as
   you fold/unfold/half-fold; the world connection must survive it.

## Known scope gaps (tracked in the plan, not bugs)

No gameplay yet (interface engine + world state are phases 3–5), no
MIDI/audio, codegen + fixture harness (phase 0 remainder) not started.
