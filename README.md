# kotlinclient377 — play a Lost City 377 server on a phone

A native Kotlin Android client for the Lost City 377 server. The app
implements the 2003 protocol in Kotlin: login, cache download, map build,
3D world render, entities, interfaces, dialogue, and input. The reference
implementation is the TypeScript web client; the render and decode layers
are golden-tested against it pixel-for-pixel.

**Current version: v0.32.8.**

| Landscape | Portrait |
|---|---|
| ![Landscape game view](docs/screenshots/landscape.png) | ![Portrait game view](docs/screenshots/portrait.png) |

## Start here

You need JDK 17 and the Android SDK (platform 35).

1. Export the toolchain paths.

   ```sh
   export JAVA_HOME=/path/to/jdk-17
   export ANDROID_HOME=/path/to/Android/Sdk
   echo "sdk.dir=$ANDROID_HOME" > local.properties
   ```

2. Build the debug APK and run the unit tests.

   ```sh
   ./gradlew assembleDebug testDebugUnitTest
   ```

3. Install the APK on a device or emulator.

   ```sh
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```

4. Open **Lost City 377**, set the server address, and press **Play**.
   A LAN host uses port **8888** (the engine `WEB_PORT`). A blank user
   name and password use the server development account.

## What you get

| Area | State |
|---|---|
| Login | login92 handshake, ISAAC framing, account creation on the fly |
| Cache | crc + Jag32 masters + versionlist + on-demand js5 through the world socket |
| World | 377 zone streaming, terrain + loc build, live loc/ground-item updates |
| Entities | NPCs and players with appearance, walk/turn/animation ticks |
| Interfaces | full side panel, chat console, menus, NPC dialogue with choices |
| Input | tap-to-walk, camera orbit, long-press right-click, pinch zoom |
| Layout | phone and fold postures; landscape and portrait verified |
| Audio | none (no MIDI/sound port yet) |

## Build

```sh
./gradlew assembleDebug            # APK: app/build/outputs/apk/debug/app-debug.apk
```

The development machine uses `JAVA_HOME=$HOME/toolchain/jdk-17` and
`ANDROID_HOME=$HOME/Android/Sdk`. Gradle 8.11.1 comes from the wrapper.

## Test

```sh
./gradlew testDebugUnitTest        # offline suite: no network, no device
```

The offline suite (156 tests) checks the protocol decoders, the
rasterizer, the fonts, the model pipeline, the map build, and the
interface engine against golden fixtures in `testdata/`. The fixtures
capture the TypeScript reference output.

Two groups of tests need a running server. They skip when the
environment variable is absent.

```sh
LC377_LIVE=10.0.0.5:8889 ./gradlew testDebugUnitTest   # live-protocol tests
LC377_FETCH=10.0.0.5:8889 ./gradlew testDebugUnitTest  # re-fetch map fixtures
```

## Deploy

The build is debug-signed. Enable "install unknown apps" on the phone.

```sh
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Release files for testers live in the workspace `apk/` folder as
`lostcity377-shell-v<version>-debug.apk` plus a `.sha256` sidecar. Each
ship raises `versionCode` and `versionName` in `app/build.gradle.kts`.

## Debug tools

The client UI shows no engineering overlays by default. The hidden
"debug tools" setting re-enables the zone readout, the layout profile,
and the input counters. The **Show fps** and **Hide roofs** switches in
Settings work without it. Developer breadcrumbs remain in logcat under
the tags `LC377`, `LC377DBG`, and `LC377WIRE`.

## Layout

| Path | Contents |
|---|---|
| `app/src/main/kotlin/rs/lostcity/client377/shell/` | Shell only: UI, input, fold profiles (no game logic) |
| `app/.../game/io/` | `Packet` (BE codec + `getcrc`), `Decompress`, `JagFile` |
| `app/.../game/net/` | Login handshake, cache bootstrap, on-demand framing |
| `app/.../game/graphics/` | `Pix2D` rasterizer, sprite + font ports, golden parity |
| `app/.../game/dash3d/` | Model decode + `Pix3D` rasterizer |
| `app/.../game/config/` | The nine cache config decoders, golden parity |
| `app/.../game/client/` | World loop: zones, scene, entities, interface engine |
| `testdata/` | Golden fixtures from the TypeScript reference (parity + offline tests) |
| `docs/screenshots/` | Device images for this README |

## Known scope gaps

No audio. No quests content beyond the interface engine. Spell and
minigame flows are incomplete. The full plan and the bug burn-down list
live in the workspace `docs/` folder.
