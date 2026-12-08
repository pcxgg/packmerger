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
- **End to end**: the plugwright suites (`src/test/e2e`, a real Paper/Folia/Spigot server
  driven by protocol-level bots, see the README) cover merging, self-host serving,
  distribution, reloads and the command surface.

Still without a unit test of their own, because these classes take a `PackMergerBootstrap` (the
plugin contract runs them only as far as its flows reach):
`PackMergeEngine` (including `mergeCandidate` for `/pm preview`), `PackDistributor`, the
publish path in `PackMergerBootstrap` (`publish`, `publishVariants`, the presigned-URL
refresh), and the `SelfHostProvider` and `PolymathUploadProvider` classes themselves.
A validation error followed by a rollback is not covered by either suite (the e2e suite
covers only `pack-format-check: "warn"` shipping the pack).

Not exercised anywhere in this repository: a real S3 bucket, a Polymath instance, a real
Velocity or BungeeCord proxy, Geyser or a Bedrock client, a Discord webhook, and a vanilla
Minecraft client.

## Manual smoke test (per release)

Run against a real server before tagging a release. One jar targets Paper, Folia and
Spigot 1.21.4 through 26.3, so smoke-test on **Paper, Folia and Spigot**. The automated
smoke environments (`plugwrightTestPaper1214`, `plugwrightTestFolia`, `plugwrightTestSpigot`,
see the README) cover enable, first publish, a joining player's pack and its status, `/pm status`,
`/pm apply @a`, tab completion, a required pack's prompt and the enforce-required kick, and
configuration-phase delivery (or its fallback); the steps below cover the rest, and a vanilla client.

Last smoke run (1.4.0, all 7 smoke tests passed on each):

| Platform | Build |
|---|---|
| Paper 1.21.4 | 1.21.4-232 |
| Paper 1.21.11 | 1.21.11-132 (`-Pe2ePaperVersion=1.21.11`) |
| Folia 1.21.4 | 1.21.4-6 (`-Pe2eFoliaVersion=1.21.4`) |
| Folia 1.21.11 | 1.21.11-14 (`-Pe2eFoliaVersion=1.21.11`) |
| Folia 26.3 | 26.3-30 |
| Spigot 1.21.4 | 4458-Spigot-73860e0-fb3f2b6, on Java 21 (see the README for running it) |
| Spigot 1.21.11 | 4598-Spigot-56165ca-d74c5d8 (`-Pe2eSpigotVersion=1.21.11`) |
| Spigot 26.3 | 4665-Spigot-bed90fc-227878d |

Configuration-phase delivery offered the pack before join on Paper 1.21.11, Folia 1.21.11 and
Folia 26.3; on the 1.21.4 servers and Spigot it logged the notice and `/pm status` reported the
join-time path. Paper 26.3 runs the full suite (`plugwrightTest`), not the smoke file.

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

### Velocity proxy (network-wide distribution)

The `:packmerger-common` codec is unit-tested (`PackMessagingTest`); the end-to-end
relay needs a real proxy + backend:

1. Build both jars (`./gradlew build`): `packmerger-plugin/build/libs/packmerger-plugin-<v>.jar`
   for each backend, `packmerger-velocity/build/libs/packmerger-velocity-<v>.jar` for the proxy.
2. Set `url=` in the proxy's `plugins/packmerger/config.properties`; join via the proxy
   and confirm the pack is offered.
3. Set `distribution.proxy-notify: true` on a backend, trigger a merge with a player
   online, and confirm the proxy logs "pack updated from backend" and offers the new
   URL to the next join.
