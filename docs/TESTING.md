# Testing PackMerger

## Automated tests

Unit tests live under each module's `src/test/java` (e.g. `packmerger-plugin/`,
`packmerger-bedrock/`, `packmerger-common/`) and run with `./gradlew test` (also run
by `./gradlew build` and by CI on every push/PR — see `.github/workflows/ci.yml`).

The PCX unit-test kit (`src/testFixtures` in `packmerger-common` and `packmerger-plugin`) holds
the contracts every PCX plugin runs, each extended by one test here: `ConfigContractTest`
(config.yml: every key read, every key read is in the file, a wrong value at any key reported)
and `ProxyConfigContractTest` (the proxies' config.properties), `PluginYmlTest` (plugin.yml and
the permissions the code checks), `MessagesContractTest` (messages_en.yml and the keys the code
sends; no player text written into commands and listeners), `PaperSchedulerContractTest` and
`SpigotSchedulerContractTest`, and `PluginContractTest`: the whole plugin on MockBukkit 26.3
(`PluginTestSupport`, through the stand-in `KitPlugin`), where the standard flows and a list of
commands must make no blocking call on the server thread, and a config.yml that does not parse
must leave the plugin enabled. `verifyShadedJar` (part of `check`) reads the shipped jars class by
class.

Current coverage is strong for the **pure-logic layer**: every merge strategy,
the JSON merger, orphan detection, the pack-format registry, profile/S3 config
records, priority mutation, inspect rendering, the PCX service client (against a
local HTTP server: every answer shape and failure), the config migration, and the
remote-pack static helpers.

### Known gap — the orchestration layer

Much of the I/O layer now has tests of its own, without a Bukkit server:

- **Remote packs**: `RemotePackManager` takes its own `HttpClient`, cache folder and time
  limits in a package-private constructor; `RemotePackFetchTest` drives it against a local
  `HttpServer` (200, 304 with the cached copy and with it deleted, size caps, SHA-256 pins,
  a body that stalls, a download past its deadline).
- **Validation**: `PackValidator` has a constructor that takes its settings and a log
  (`PackValidatorTest`, `PackValidatorFormatTest`).
- **Uploads**: the self-host HTTP handler and its header time limit run against a real JDK
  `HttpServer` (`PackHttpHandlerTest`, `HeaderTimeoutExecutorTest`, `SelfHostVariantsTest`);
  the Polymath request body (`PolymathMultipartTest`); the S3 provider against an in-memory
  backend, including retention during a publish with variants (`S3UploadProviderTest`; no
  MinIO SDK, no real bucket); the provider chain and its retry (`UploadChainTest`).
- **End to end**: the plugwright suites (`src/test/e2e`, real Paper, Folia, Spigot, Velocity
  and BungeeCord servers driven by protocol-level bots; see "End-to-end suites" below) cover
  merging, self-host serving, distribution, reloads, the command surface, the supported server
  versions, load, and the proxy plugins.

Still without a unit test of their own, because these classes take a `PackMergerBootstrap` (the
plugin contract runs them only as far as its flows reach):
`PackMergeEngine` (including `mergeCandidate` for `/pm preview`), `PackDistributor`, the
publish path in `PackMergerBootstrap` (`publish`, `publishVariants`, the presigned-URL
refresh), and the `SelfHostProvider` and `PolymathUploadProvider` classes themselves.
A validation error followed by a rollback is not covered by either suite (the e2e suite
covers only `pack-format-check: "warn"` shipping the pack).

Not exercised anywhere in this repository: a real S3 bucket, a Polymath instance, Geyser or a
Bedrock client, a Discord webhook, and a vanilla Minecraft client (the bots speak the protocol;
they do not apply a pack). Velocity and BungeeCord builds other than the pinned ones (Velocity 4.3.1
build 45 and 3.4.0 build 566, BungeeCord build 2111) are not run either.

## End-to-end suites

How to run them is in the README ("End-to-end tests"); what to run before a release is in
[RELEASE-CHECKLIST.md](RELEASE-CHECKLIST.md). Every suite runs the plugwright test kit's error
watcher: an ERROR line or a stack trace that names PackMerger fails the test that was running.
One test makes PackMerger log an error on purpose (a remote origin that answers 503 with nothing
cached, in `reliability.spec.ts`) and allows exactly that line.

| Suite | Task | Servers | What it covers |
|---|---|---|---|
| Full suite | `plugwrightTest`, `plugwrightTestFolia`, `plugwrightTestSpigot` | Paper, Folia and Spigot 26.3 | Every spec in `tests/` (merging, priority, hot reload, plugin packs, remote packs, self-host serving, distribution and its retries, the public API, the PCX service against a stand-in, `/pm` commands and permissions, the proxy channel against a stand-in) and the smoke suite |
| Smoke | `e2eMatrix` (and part of the full suite) | Paper, Folia and Spigot 1.21.4, 1.21.11, 26.1.2, 26.2, 26.3 | Enable and the first publish with no error, a joining player's offer and its status, `/pm status`, `/pm apply @a`, tab completion, a required pack's prompt and the enforce-required kick, and configuration-phase delivery where the server has it (Paper and Folia 1.21.7 on) or the notice naming the platform PackMerger detected, which must be the one the server runs |
| Load | `e2eLoad` | Paper, Folia, Spigot 26.3 | 25 bots join, are offered the pack and accept and load it, while the console re-merges and re-sends it to everyone every 20 s, for 2 minutes; the kit's thresholds (TPS 18, tick times, no disconnect, no bot death), every bot offered the pack, and at least one loaded pack per bot per re-send |
| Soak | `e2eSoak` | Paper, Folia, Spigot 26.3 (`-Pplugwright.env=local`: Paper) | The load run for 30 minutes, judging the heap trend after GC |
| Proxies | `plugwrightTestProxy` | Velocity 4.3.1 build 45 (Paper and Folia, 26.3 and 1.21.4 behind it), Velocity 3.4.0 build 566 (Paper and Folia 1.21.4; it does not speak 26.x), BungeeCord build 2111 (Paper and Spigot, 26.3 and 1.21.4) | The proxy jar loads, `/pmproxy status` and `/pmproxy reload`, the lobby relays its pack to the proxy, a player joining through the proxy is offered it once (by the proxy on Velocity, by the lobby on the proxy's signed request on BungeeCord), and neither the lobby nor the other backend sends a copy of its own, also after a server switch (proxy handshake) |

`tests/proxy.spec.ts` stays in the full suite for what a real proxy cannot be made to do on
demand: forged, unsigned and misdirected messages, a relay with nobody online, a missing
acknowledgement. There the bot's own connection stands in for the proxy.

Last runs (1.4.0, plugwright 3.2.0-pcx.1; 2026-12-09 for the full suites, the matrix and the proxies, in PackMerger's port block 25570-25589 with the self-host HTTP ports then at 28570-28589 (now 25520-25539); 2026-12-08 for load and soak):

| Suite | Result |
|---|---|
| `plugwrightTest` (Paper 26.3) | 79 passed (72 and the 7 smoke tests) |
| `plugwrightTestFolia`, `plugwrightTestSpigot` (26.3) | the full suite, 79 passed each (Folia build latest; Spigot 4665, SHA-256 f3ed3791…) |
| `e2eMatrix` | 7 of 7 on each of 15 servers: Paper 1.21.4 (build 232), 1.21.11 (132), 26.1.2 (74), 26.2 (135), 26.3 (273); Folia 1.21.4 (6), 1.21.11 (14), 26.1.2 (8), 26.2 (7), 26.3 (30); Spigot 1.21.4, 1.21.11, 26.1.2, 26.2 (BuildTools build 201) and 26.3 (4665), the 1.21.x servers on Java 21.0.11 and the 26.x servers on Java 25.0.5 |
| `e2eLoad` | passed on each: TPS 20 throughout; Paper MSPT 6.48 ms average, 15.41 ms p95; tick gap p95 50.31 ms (Paper), 51.28 ms (Folia), 53.4 ms (Spigot); 0 failed bot actions of about 3500, no disconnect, no death; 25 bots offered and loading the pack at join and after each of the six re-sends |
| `e2eSoak` (Paper 26.3 only, 30 minutes) | passed, heap trend flat: 26.07 MB/hour after GC (R² 0.88; 59 samples over 29 minutes, levelling off at about 437 MB in the second quarter hour), below the 100 MB/hour limit; TPS 20, MSPT 6.2 ms average, 17.72 ms p95, 0 of 52189 bot actions failed; 25 bots offered and loading the pack 88 times each (87 re-merges and re-sends) |
| `plugwrightTestProxy` | 3 of 3 on each of five, three runs in a row on 2026-12-09 with the HTTP ports in 25520-25539 (and three before the move): Velocity 4.3.1 with 26.3 and with 1.21.4 backends, Velocity 3.4.0 (on Java 21) with 1.21.4 backends, BungeeCord 2111 with 26.3 and with 1.21.4 backends (Spigot as survival). The first BungeeCord 1.21.4 run found the relay to the proxy lost when its carrier left at once (fixed, see the changelog). BungeeCord with 26.3 backends (Paper as survival), looped: 15 of 20 runs passed before the fix for the proxy's messages lost during the backend's configuration phase (each failure a second pack from survival after a lost acknowledgement; see the changelog), 20 of 20 after it, then 3 of 3 on Velocity 4.3.1 and BungeeCord with 26.3 backends |

## Manual smoke test (per release)

Run against a real server before tagging a release. One jar targets Paper, Folia and
Spigot 1.21.4 through 26.3. The smoke suite on every one of those versions (`e2eMatrix`, above)
covers enable, first publish, a joining player's pack and its status, `/pm status`, `/pm apply @a`,
tab completion, a required pack's prompt and the enforce-required kick, and configuration-phase
delivery (or its fallback); the steps below cover the rest, and a vanilla client.

In the last matrix configuration-phase delivery offered the pack before join on Paper and Folia
1.21.11 and 26.x; on the 1.21.4 servers and Spigot `/pm status` reported the join-time path and
named the platform and version.

### Paper

1. Drop the shaded jar in `plugins/`, start a Paper **26.3** server (Java 25), and again a Paper **1.21.4** server (Java 21; the jar is compiled against the 1.21.4 API).
   With `distribution.configuration-phase.enabled: true` on Paper 1.21.7+, join with a vanilla
   client and confirm the pack prompt appears while connecting and is not shown again after join
   (the smoke test checks this with a protocol-level bot only).
2. Confirm enable: console shows `PackMerger enabled!` and (at `log-level: debug`)
   the pack-format registry line reporting the server's Minecraft version.
3. `/pm status` — reports the current merged pack + URL.
4. `/pm validate` — the pack-format drift check is **active** (not `UNKNOWN`); on a
   26.1.2 server a current pack reports a match, confirming the registry covers
   the running version.
5. Drop a pack into `packs/`, wait for hot-reload (debounce), confirm a re-merge.
6. Join with a client — the resource pack is sent and applies.

### Folia

Repeat the above on a Folia build of the same version. Pay attention to:

- **Join → pack send**: handled on the player's entity scheduler
  (`PlayerJoinListener`), so it must work without main-thread scheduling errors.
- **Quit mid-send**: disconnect right after joining; the pending send task must be
  cancelled cleanly (no console error).
- **`/pm` commands and the 5-minute cache save**: run on the async scheduler;
  confirm no `BukkitScheduler`-on-Folia exceptions appear.
- **`on-new-pack.action: notify`** and the admin hosting alert: sent from an upload
  thread, each player is checked and messaged on its own region.

Folia audit (1.4.0): every scheduler call goes through `platform.Scheduler`, which on
Paper/Folia uses only the async, global-region and entity schedulers; every Bukkit call
on a player runs on `runForPlayer`/`runForPlayerLater` (the player's region); events are
handled on the thread that fires them; PackMerger's own API events are async except
`PackSentToPlayerEvent`, fired on the player's region. The proxy relay reads a player's
registered channels from the global region before hopping to that player's region to send,
a read-only race that is harmless.

### Spigot

Repeat the Paper steps on a Spigot server (build it with BuildTools). Also check:

- The console shows `Spigot detected: using PackMerger's bundled Adventure (18 jars)` on load,
  and coloured `[PackMerger]` log lines.
- `/pm` and `/packmerger` tab-complete subcommands and online player names; `/pm apply @a` works.
- `distribution.prompt-message` shows on the client's pack prompt (sent as legacy text on Spigot).
- `distribution.required` + `enforce-required` kicks a decliner with the configured message.

### Bedrock / Geyser (when `bedrock.enabled: true`)

The converter's deterministic parts are unit-tested (`BedrockConverterTest`,
`GeyserMappingsV2Test`, `GeometryConversionTest`), but the end-to-end result can only
be confirmed against a live Geyser server (one with custom item API v2) — do this
before relying on it:

1. Install Geyser (with and without Floodgate) and merge a pack containing
   CMD-based items, `select`/`condition` item definitions, an item model in its own
   namespace (with its base item in `bedrock.item-model-base-items`), a legacy
   `overrides` model and a single-texture 3D model.
2. Confirm `output/bedrock/packmerger-<server>.mcpack` and `…geyser.json` are written,
   and (with auto-deploy) copied into Geyser's `packs/` and `custom_mappings/`.
   Geyser's log must not report mapping errors.
3. Reload/restart Geyser, join with a **Bedrock** client, and verify the custom item
   icons render, the 3D model renders in hand (placement follows Bedrock defaults),
   and `/pm status` names the detection source. Enable `bedrock.debug` to see which
   items/models were skipped and why.

### Velocity and BungeeCord (network-wide distribution)

The `:packmerger-common` codec is unit-tested (`PackMessagingTest`), and `plugwrightTestProxy`
runs the relay, the offer and the handshake through a real Velocity and a real BungeeCord with
protocol-level bots. What is left for a person:

1. Build the jars (`./gradlew build`): `packmerger-plugin/build/libs/packmerger-plugin-<v>.jar`
   for each backend, `packmerger-velocity/build/libs/packmerger-velocity-<v>.jar` or
   `packmerger-bungee/build/libs/packmerger-bungee-<v>.jar` for the proxy.
2. Join through the proxy with a **vanilla client**: the pack prompt appears once, the pack
   applies, and switching servers shows no second prompt.
3. Set `url=` in the proxy's `config.properties` with no backend publishing (not covered by the
   suite) and confirm a joining player is offered that pack.
