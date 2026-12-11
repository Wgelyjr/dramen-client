# Port manifest

One-direction rule (plan §7.5): bug fixes land in the TS reference client
first, then here, with an entry in `docs/android-parity.md`. This file tracks
module-by-module port state. Reference sources: `webclient289/` (mobile QoL
lineage), `webclient500/` (newest rewrite-port), `javaclient377/` (377
behavior tie-breaker).

## Shell (Android-only, not ported)

| Component | State |
|---|---|
| MainActivity + Compose shell screens (server entry, home, settings) | v0.1.0 |
| Retained `GameEngine` (ViewModel; fold/rotate session survival) | v0.1.0 |
| SurfaceView host + 765×503 letterboxed software-frame blit | v0.1.0 (placeholder frame) |
| Touch→game input adapter (tap / long-press / two-finger / drag / pinch) | v0.1.0 (counters today, mouse-state in phase 5) |
| Fold posture → size class → layout profile (`androidx.window`) | v0.1.0 (profiles classify; interface re-layout lands phase 5). v0.21.0 hinge-aware viewport placement `fold/LayoutMath.kt` (JVM-tested; consumed by `GameEngine.fit`) |
| World probe (HTTP `/rs2.cgi` + WS `/` on origin, port 8888 default) | v0.1.0 |
| Settings store (`mobile.*`-style keys, long-press right-click default) | v0.1.0 |
| "World cache" card: phase-1 boot pipeline run + progress/summary UI | v0.2.0 |
| "Title renderer" card: depacks cached `title` master jag through the ported `Pix2D` pipeline, shows composed 765×503 frame | v0.3.0 |

## Format notes (verified against live `engine-377`, 2026-12-08)

- 377 cache = **Jag32 masters + on-demand WS** (webclient289 stack), *not*
  JS5 (webclient500 stack). Masters: `GET /crc` (10×BE-int), then  `GET /{name}{crc}` for title/config/interface/media/versionlist/textures/
  wordenc/sounds; whole-archive blob = `[unpacked:3][packed:3]` + bzip2  (sizes differ) or raw payload (sizes equal); `BZh9` stream header stripped
  by the packer — re-prepend before standard bzip2 decode. *Compressed*
  jags' payload starts at `[fileCount:2]` (no inner 6-byte header); raw
  jags keep it. Dir entry = `[hash:4][unpacked:3][packed:3]`,
  `genHash = (hash*61 + upper(c) - 32)` truncated to Int.
- On-demand: same WS `/` route (`binary` subprotocol), `[15]` → 8-byte
  greeting; request `[archive, file>>8, file, prio]`; responses
  `[archive][file:2][size:2][part]` + ≤500-byte part payloads; complete
  blob carries `[crc:4][version:2-BE]` trailer validated against the
  versionlist tables (archives: 0 model, 1 anim, 2 midi, 3 map).
- Kotlin gotchas hit during port (keep in mind): `Byte` has **no** mixed
  bitwise ops (`b.toInt() and 0xff`), `0xEDB88320` is a Long literal,
  commons-compress package is `compress.compressors.bzip2`.
- Reference wire quirks pinned by vectors (v0.5.0): TS `Packet.gjstr` is
  **LF(10)-terminated** (a byte at EOF without terminator is consumed and
  dropped), `g2()`/`g1()` unsigned vs `g2b()`/`g1b()` signed (Kotlin `g2b`
  needs `toShort().toInt()`), `Packet.getcrc == java.util.zip.CRC32`.
- TS `for (i = 0; ...; i += step)` where the body mutates `step` or uses `i`
  after a match: `continue` still runs the update and end-of-body `step = 1`
  changes the *next* increment. Port with explicit `+= step` before every
  `continue` **and** at the loop end (v0.6.0 WordFilter hang).
- Graphics port (v0.3.0): TS `Pix2D` is class-static state — mirrored as a
  Kotlin `object` (single global target, call-sites stay 1:1). `0xff00ff00`
  constants need `.toInt()` (Long default). The 4-at-a-time blit loops
  re-init their row counters per row in TS (`x = qw`); Kotlin `while` loops
  must copy the counter, not mutate the outer value. `PixFont` tag skip is
  `i += 4` **plus** the loop's `i++` (5 total).
- Golden fixtures: `testdata/graphics/{golden.json,title.jag}` — ops
  `rects`, `trans`, `sprites`, `font`, `q8` captured from the reference TS
  classes; replayed by `GraphicsParityTest`, asserting byte-for-byte pixel
  equality. Recapture (needs a running engine):
  `cd webclient289 && bun scripts/capture-graphics.ts`.
- Pix3D port (v0.11.0) JS-semantics traps (each pinned in `Pix3DParityTest`):
  (1) `brightness + Math.random()*0.03 - 0.015` with `random()→0.5` evaluates
  to `brightness − 1ulp`, **not** `brightness` — Kotlin must reproduce the
  expression, not simplify it (pow()+truncation flips at integer boundaries).
  (2) `dst[off++] = colour + f(dst[off])`: JS evaluates the assignment target
  reference (with `off++`) before the RHS, so `f` reads the NEXT pixel —
  Kotlin port rewrites the RHS read to `dst[off + 1]` (converter
  `scripts/convert-pix3d.py` handles this). (3) FNV golden hashing is over
  unsigned bytes — Kotlin `xor b.toInt()` sign-extends; use `and 0xff`.
  `pix64/pix128` capture palettes must stay in 24-bit range (gammaCorrect's
  unmasked `(rgb>>16)` gives pow bases > 1 above 0xFFFFFF, where libm
  implementations diverge).

## Game modules (port order = plan §4)

| Order | TS source | Kotlin target | State |
|---|---|---|---|
| 1 | `io/` (Packet, BufferFile, WS framing) | `client.io` (`:core`) | partial (v0.2.0): `game/io/Packet.kt` (BE codec + `getcrc`), `game/io/Decompress.kt` (bzip2/gzip), `game/io/JagFile.kt` (Jag32 container); `game/net/OnDemandFraming.kt` + `OnDemandClient.kt` (world-WS on-demand); `BufferFile`/`ClientStream` ported into these |
| 2 | `js5/` + CRC routes | `client.js5` | partial (v0.2.0): `game/net/CacheBootstrap.kt` (`/crc` + masters + versionlist tables), `game/cache/CachePipeline.kt` (boot orchestration + disk cache). JS5 *containers* (500-era) not needed for 377 — Jag32 + on-demand is the 377 stack; `Js5Compression` (in `game/io/Decompress.kt`) kept for the `[flag][rawLen]` framing reused inside jags |
| 3 | `util/`, `datastruct/`, `jstring/`, `constants/` | `client.*` | partial (v0.4.0): `game/datastruct/` — `Linkable`/`Linkable2`/`LinkList`/`LinkList2`/`HashTable`/`LruCache` (TS `bigint` keys → 56-bit-positive `Long`), `JString` (userhash/raw-username/sentence-case/56-bit hashCode); `game/util/` — `JavaRandom` (java.util.Random LCG, vectors pinned), `JsUtil` (`BigInteger` for bigint, `mulShift16`, arraycopy), `Arrays` factories. `WebDns` dropped (browser-only; Android resolves natively). `constants/` → codegen v0.7.0: `game/constants/GameProtocols.kt` generated from the engine by `webclient289/scripts/gen-constants.ts` (drift-checked, golden-replayed) |
| 4 | `config/` (IfType/ObjType/… decoders) | `client.config` | done (v0.7.0): `game/config/` — `VarBitType`, `VarpType`, `FloType`, `SeqType`, `SpotType`, `IdkType`, `NpcType`, `LocType`, `ObjType`, `IfType` (sparse `list`, 138 `UNDEF` slots of 18 938 pinned; `interface` jag) (+ `dash3d/LocShape` `LocAngle`). Full-set FNV parity vs the TS reference (`ConfigParityTest` + `testdata/config/golden.txt`, captured by `webclient289/scripts/capture-config.ts`). `Pix32` extends `Linkable2` (TS via `Pix2D`). dash3d model helpers deferred. Kotlin uses camelCase (`recolS`, `preanimMove`) where TS uses snake_case. v0.14.0: `LocType.getModel/buildModel` model-absent paths (`Model.load → null`, loaded-model chain lands v0.15); `FloType` hsl jitter pinned (see Deviations) |
| 5 | `wordfilter2/` | `client.wordfilter` | done (v0.6.0): `game/wordfilter/` — `WordPack`, `WordFilter`. Golden parity on `filter`/`pack`/`sanitize` (`WordFilterParityTest` + `testdata/wordfilter/golden.txt`, captured by `webclient289/scripts/capture-wordfilter.ts`). Deviation: UTF-16 code units vs TS code points (non-BMP collapses identically via `format`) |
| 6 | `graphics/`, `dash3d/` | `client.graphics`, `client.dash3d` | done for models (v0.12.0): `game/graphics/` — `Colour.kt`, `Pix2D.kt` (static-target rasterizer, object), `Pix8.kt`, `Pix32.kt`, `PixFont.kt`, `JavaRandom.kt`, `TitlePreview.kt` (bring-up demo). Golden pixel parity vs the TS reference enforced by `GraphicsParityTest` + `testdata/graphics/golden.json` (captured by `webclient289/scripts/capture-graphics.ts`). `Jpeg`/`Canvas` replaced by `BitmapFactory` (platform). dash3d: `Model.kt` decode (v0.10.0, 76-model golden geometry parity) + full render half (v0.12.0: calculateNormals/light/bounding/objRender/worldRender/depth bucketing/z-clip + JS ToInt32 division semantics; `WorldRenderParityTest` + `testdata/pix3d/worldrender.txt`, 152 checksums from real models); `Pix3D.kt` rasterizer (v0.11.0, transpiled via `scripts/convert-pix3d.py` + hand-repair; `Pix3DParityTest` + `testdata/pix3d/golden.txt`). v0.14.0 map-data half: `Enums.kt` (LocLayer/MapFlag/TerrainOverlayShape/CollisionFlag/DirectionFlag), `Ground.kt`, `WorldEntities.kt` (Square/Wall/Decor/GroundDecor/GroundObject/Sprite/QuickGround/Occlude), `ModelSource.kt`, `ClientLocAnim.kt`, `CollisionMap.kt`, `World.kt` (data setters, pushDown/linking, shareLight incl. face-merge, static occluders). v0.16.0 model half: `Model` helper set (`copyForAnim`/`hillSkewCopy`/`combineForAnim`/`addPoint`/`mirror`/`rotate90`/`rotateXAxis`/`translate`/`recolour`/`recalcBoundingCylinder`) + `OnDemandProvider`/`Model.init` + meta-miss `loadModel`; `LocType` mc1/mc2 LRU caches + full non-animated `buildModel` chain (mirror-flip, multiloc combine, rotate/recolour/resize/translate → `calculateNormals`, objRaise) + hillskew ground-conform in `getModel`. v0.18.0 `World.renderAll` scene renderer: `resetVisCalc`/`testPoint` (qol flat ±50 vis table), `renderAll` tile-cull + `fill` flood + `renderGround`/`renderQuickGround` + `calcOcclude`/`occluded`/`wall`/`sprite` occlusion, pixel-exact vs the TS reference on a fixed 512x334 frame (`SceneParityTest` + `testdata/mapfiles/scene-golden.txt`, from `capture-scene.ts`); `ScenePreview.kt` renders the live model-present build on-device. v0.23.0 entity half: `ClientEntity/ClientNpc/ClientPlayer` (appearance decode — the engine sends the APPEAR block byte-reversed (`pdata_alt1`), so the port reverse-copies via `Packet.gdata_alt1` — body composition via `IdkType`/`ObjType` wear models + recolour, LRU caches) + `AnimBase/AnimFrame` (bone stack; `Model.prepareAnim/animate/maskAnimate/animate2`, shared `tempModel`) + `EntityUpdates.kt` (`NPC_INFO`/`PLAYER_INFO` bit-streams, per-cycle move/turn/anim tick, `addNpcs`/`addPlayers` scene injection, `getAvH`) + `World.removeSprites`. Open: `Model.combine` |
| 7 | `sound/`, `midi2/` | `client.sound` | not started (MIDI decision open) |
| 8 | `client/` state machine, `var/` | `client.game` | partial (v0.14.0): login half (v0.9.0) + game-stream slice `game/net/GameSession.kt` (v0.13.0) — REBUILD_NORMAL position, 21× UPDATE_STAT (377 xp table), run energy/weight, reboot timer, game/private messages, opcode histogram (live-verified `LiveGameSessionTest`: 334-message login burst from the engine). `game/io/Isaac.kt`, `Packet.rsaenc/pjstr` + `gsmart`/`g*_alt*` accessors, `game/net/ClientStream.kt`, `LoginSession.kt` (login92 + ISAAC framing; `LiveLoginTest`), Compose session card in `shell/ui/AppRoot.kt`. v0.14.0 map-build core `game/client/ClientBuild.kt` — loadGround/loadLocations/addLoc/finishBuild at golden parity (`ClientBuildParityTest` + `testdata/mapfiles/golden.txt`, 23 checksums incl. the CBM model-request set, from `capture-clientbuild.ts` on the Lumbridge 3×3 squares). v0.15.0: `game/client/LiveMapBuild.kt` — map_index parse, on-demand land/loc fetch (trailer strip + gunzip via gzip ISIZE), TS `Client.mapBuild` order, live-verified by `MapBuildLiveTest` (blob byte-equal to fixtures; counters match the TS reference). v0.16.0: model reveal loop in `LiveMapBuild` (model-less pass → fetch requested archive-0 models → rebuild until settled; live-verified: converged build, 1509 sprites with loc models, tiles/collision unchanged). v0.18.0 `World.renderAll` + `ScenePreview.kt` on-device 3D preview (see row 6). v0.19.0 `ModelArchiveCapture` (fetch-gated model dump) + offline model-present scene parity. v0.20.0 client world-loop spine `game/client/GameLoop.kt` (login→`REBUILD_NORMAL` zone→build→camera frames→zone-change reload) + `game/client/WorldRenderer.kt` (one-time vis table, per-frame `renderAll`); `GameEngine.startWorld` drives it into the `SurfaceView`, live-verified by `LiveWorldLoopTest` (rotating camera changes the frame). (live-verified `LiveWorldLoopTest`: rotating camera changes the frame; v0.22.0 drag-orbit `game/client/CameraState.kt` wired from `InputAdapter.onDrag`, live-tested). v0.21.0 hinge-aware viewport placement `shell/fold/LayoutMath.kt`. v0.23.0 entity updates live: `GameSession` routes `NPC_INFO`/`PLAYER_INFO` into `EntityUpdates` (under monitor with the draw path), `GameLoop.cycleAndRender` ticks entities + injects them per frame, `ModelFetcher` serves model misses on a daemon js5 thread (`LiveEntityTest` live-verified). v0.24.0 walking: `game/client/PlayerWalker.kt` (`Client.tryMove` BFS, 4000-slot queue) + `GameLoop.walkTo`/`tryMoveClick` (`MOVE_GAMECLICK` — server-authoritative movement) + `followStep` (TS `followCamera` orbit) + `tapToWalk` ground picking via the render pass's own hooks (`LiveWalkTest`, `LivePickTest`). v0.25.0 chat: `GameLoop.say` (`sanitize`→`WordFilter`→`MESSAGE_PUBLIC` + `WordPack.pack`, local echo) + TS 100-slot chat queue in `EntityUpdates` + console overlay in `GameEngine` (`LiveChatEchoTest` two-session round-trip). v0.26.0 world menu: `GameLoop.menuAt` (TS `addWorldOptions` subset: WALK + NPC/player options, `SET_PLAYER_OP` config + combat colour codes via `GameSession` opcode 157) + `runMenuItem` (op-click route + `OPNPCn`/`OPPLAYERn` p2_alt1/alt2/alt3; examine → console) + `GameEngine` long-press menu overlay + `GameLoop.screenPoint` camera projection; fixes: `LOCAL_PLAYER_INDEX` = 2047 (was 32768 — overflowed the typecode field) and all four TS injection passes (`addPlayers(self)`/`addNpcs(aot)` first — the local player never rendered before) (`LiveMenuTest`). v0.27.0 ground objects: `groundObj` tile stacks + `zoneUpdateX/Z` + `zonePacket` (`OBJ_ADD`/`OBJ_DEL`/`OBJ_COUNT`/`OBJ_REVEAL`, engine field order) + `showObject` → `World.setObj` in `EntityUpdates`; `GameSession` handles `UPDATE_ZONE_PARTIAL_FOLLOWS`/`FULL_FOLLOWS` (zone wipe)/`PARTIAL_ENCLOSED` + bare `OBJ_*`; codegen extended to `ServerGameZoneProt` → `ServerZoneProt` (+ golden rows, `ConstantsParityTest`); `ClientObj`/`ObjType.getModelLit` (model LRU 50, count variance); `menuAt` obj branch + `runMenuItem` `OPOBJ1-5` (adjacency route, per-op p2 writer variants) (`LiveGroundObjTest`). v0.28.0 loc changes + loc options: `locChanges` queue (`locChangeCreate`/`SetOld`/`DoQueue` in `EntityUpdates.cycle`, `Unchecked` old-loc restore + collision) + `ClientBuild.changeLocAvailable`/`changeLocUnchecked` (runtime placement switch, hillskew, wall-decor offsets) + `LocType.checkModel`/`Model.requestDownload` + `World.sceneType`; `zonePacket` decodes `LOC_ADD_CHANGE`/`LOC_DEL`/`LOC_ANIM` (`ClientLocAnim` per layer); `menuAt` loc branch (`LocType.op` rows + Examine; multiloc deferred with the var store) + `runMenuItem` `interactWithLoc` (size/`forceapproach` route, `OPLOC1-5` per-op writers, client-side examine) (`LiveLocTest`). Interfaces (phase 5) not started |

## Deviations so far

- `:core` Gradle module is deferred to phase 1; shell code currently lives in
  `:app` under `…shell.*` (unit-testable pure logic already separated:
  `fold/Profiles.kt`, `net/WorldProbe.kt` tests run on JVM).
- Hinge handling uses `systemGestureExclusionRects` (API 29+); the plan's
  generic "exclusion rect" wording applied to the right API.
- `Pix2D extends Linkable2` (linked-list mixin) is not ported: it is only
  model-cache plumbing and will be carried with the dash3d port at the use
  site. `JavaRandom` (`util/`) was pulled forward into `game/graphics/`
  because `PixFont`'s antiprotec is its only phase-2 consumer.
- `title.dat` (`Pix32.fromJpeg` → `Jpeg.ts` canvas decode) is replaced by
  platform `BitmapFactory`; the web client scales the 500-px JPEG into the
  frame, the v0.3.0 preview center-crops it (scaler arrives with the
  interface engine).
- v0.14.0 JS-semantics notes (map build): the TS buffers (`mapl`, `floort1/2`,
  `floors`, `floorr`, `shadow`) are `Uint8Array` — Kotlin ports them as
  `ByteArray` and every read that TS performs unsigned goes through
  `.toInt().and(0xff)` (the `(v << 24) >> 24` sign-tricks at store time match
  Kotlin `Byte` stores bit-for-bit). All `Math.random()`-seeded statics on
  this path — `ClientBuild.hueOff`/`ligOff`, `ClientLocAnim` random start
  frames, `FloType.getHsl` overlay-hsl jitter — use the capture-pinned
  `0.5` value (net zero jitter, identical on both reference sides);
  `ClientBuild` takes it as `randomValue`, `resetJitter()` re-applies it.
  `LocType.buildModel` returns null exactly when TS's `Model.load` finds no
  meta; the loaded-model chain (mc1/mc2 caches, copy/animate/recolour,
  `Model.hillSkewCopy`) `TODO()`s until v0.15 model loading.
