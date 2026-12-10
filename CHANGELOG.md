# Changelog

All notable changes to PackMerger are documented here. The format is loosely
based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/) and the
project follows [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Changed
- Build and CI: the PCX test kit (the plugwright Gradle plugin, MockBukkit 26.3 and the e2e runner's npm tarball) comes from repo.pcx.sh/private with a read token (`PCX_REPO_TOKEN`, or `pcxPassword` in `~/.gradle/gradle.properties`), and every other dependency through repo.pcx.sh's caches of Maven Central and the Gradle Plugin Portal. CI no longer clones or builds the kit over SSH (the `PLUGWRIGHT_KIT_KEY` deploy key is unused). Without the token (forks, Dependabot) the build runs with `-Pe2eKit=false` from Maven Central as before; `-Pe2eKit=local` uses the live plugwright checkout.

## [1.4.0] - 2026-12-09

### Added
- **Paper 1.21.4 and newer.** The plugin is compiled against the Paper 1.21.4 API for Java 21 (`api-version: 1.21.4`), so one jar runs on Paper and Folia 1.21.4 through 26.3.
- **Spigot support.** A platform layer chosen at startup: on Paper and Folia nothing changes (native Adventure, Brigadier, region-aware schedulers); on Spigot the jar uses its bundled adventure-platform-bukkit and MiniMessage (loaded in PackMerger's isolated classloader, on Spigot only), Bukkit's resource-pack API (`addResourcePack`/`removeResourcePack` by pack id, so other plugins' packs stay applied), a Bukkit command with the same subcommands and tab completion (a sender without `packmerger.admin` gets the `no-permission` message of `messages_en.yml`), and the Bukkit scheduler. Smoke-tested on Spigot 1.21.4 (Java 21), 1.21.11, 26.1.2, 26.2 and 26.3.
- E2E: a smoke suite for Paper, Folia and Spigot (enable, first publish, the join-time offer and its status, `/pm status`, `/pm apply @a`, tab completion, a required pack's prompt and kick on decline, configuration-phase delivery or its notice naming the detected platform), run by `plugwrightTest`, `plugwrightTestFolia`, `plugwrightTestSpigot` and, on every supported server, `e2eMatrix`: for 1.4.0 Paper, Folia and Spigot 1.21.4, 1.21.11, 26.1.2, 26.2 and 26.3, 7 of 7 on each. The suites run on the PCX test kit (plugwright 3.2.0-pcx.1): an error naming PackMerger fails the test that was running. `e2eLoad` puts 25 bots taking the pack, while it is re-merged and re-sent, on Paper, Folia and Spigot 26.3; `e2eSoak` does it for 30 minutes and judges the heap trend; `plugwrightTestProxy` runs the proxy plugins in a real Velocity 4.3.1, Velocity 3.4.0 and BungeeCord (build 2111), two backends each, on 26.3 and on 1.21.4. The full suite runs on Folia and Spigot 26.3 as well as Paper.
- **Configuration-phase delivery** (`distribution.configuration-phase`, config-version 8, off by default): on Paper and Folia 1.21.7+ the pack is offered before the player joins and the connection waits for the answer (`timeout-seconds`, 60). Declining a required pack with `enforce-required` disconnects before the join; failures, time-outs and later sends fall back to the join-time send. Spigot and older Paper keep the join-time send and log a notice. `/pm status` has a `Delivery` line. Smoke-tested with a protocol-level client on Paper and Folia 1.21.11, 26.1.2, 26.2 and 26.3; not tried with a vanilla client.
- **Proxy handshake** (`distribution.proxy-handshake`, config-version 8, off by default): the Velocity and BungeeCord plugins tell the player's backend, signed with the shared secret, which pack they deliver; a backend with the handshake on skips its own send of the same pack and sends it as before when no acknowledgement arrives within `timeout-ticks` (60) or the proxy delivers another pack. Configuration-phase delivery is off while it is on. Run with protocol-level clients through a real Velocity 4.3.1 (Paper and Folia 26.3 backends) and BungeeCord build 2111 (Paper and Spigot 26.3): one offer per session, none after a server switch.
- **Proxy commands** `/pmproxy status` and `/pmproxy reload` on Velocity and BungeeCord (permission `packmerger.proxy.admin`): the mode, secret, offered pack and each backend's last pack; re-reading `config.properties` without a restart.
- **Per-client-version variants** (`distribution.variants`, config-version 8, off by default): bands of client protocol numbers with their pack format. Bands the merged pack's overlays cover are served by it; the others get a flattened zip of their own (matching overlays applied, `pack.mcmeta` declaring the band's format), uploaded next to the pack with its own SHA-1 and URL (self-host `?variant=<sha1>`, S3 content address or `<server>-merged-pack-<name>.zip`, Polymath id `<id>-<name>`). The backend picks the variant from ViaVersion (soft, reflective), the proxy plugins from the connection's protocol (relayed in the PUBLISH message). S3 retention, presigned-URL refresh, self-host snapshot pruning and the proxy relay handle every variant.
- **`/pm lint [page]`**: font codepoint collisions, file names the client ignores, missing models and textures (model parents and textures, blockstates, item definitions, bitmap fonts), missing sound files named in `sounds.json` events, model textures in no source of the block/item atlas, and textures over `validation.lint.max-texture-size` (1024 px; animated strips are checked by width). Paginated in chat; the full report is written to `output/lint-report.txt`.
- **Vanilla asset index** (`validation.vanilla-assets`, config-version 9, off by default): built from the running version's client jar (Mojang version manifest, SHA-1 checked, streamed without extracting) and the sound names of its asset index (sounds are not in the jar), cached per version in `cache/vanilla-assets/`, in the background. Validation and `/pm lint` then check `minecraft:` references and vanilla atlas sources against it; offline or while it is being built they fall back to assuming vanilla references exist.
- **`/pm preview <player>`, then `/pm preview confirm|cancel`**: a candidate pack merged from the current packs and config, validated, uploaded next to the published pack (as a variant upload, so it never replaces it) and sent to one player under PackMerger's pack id, so it replaces the pack on that client only; the published record, the output file and `/pm inspect` stay as they were. The player's status reports go to the admin instead of self-heal or kick enforcement. `confirm` publishes the candidate like a merge (refused if another pack was published meanwhile, or if it failed validation with `rollback-on-errors`); `cancel` sends the published pack back.
- **`/pm diff [page]`**: files added, removed and changed (by CRC-32 and size) and the zip and content size change between the merged pack and the previous published pack with other content. The file lists of the last 10 published packs are kept in `cache/published-manifests/` (read from the zip's directory, nothing is unpacked). Paginated in chat; the full report is written to `output/last-diff-report.txt`.
- **Output optimisation** (`merge.optimization.minify-json`, `prune-orphans`, `store-precompressed`, config-version 9, all off by default): minify strict JSON and `.mcmeta` files, remove unreferenced textures and sounds of non-`minecraft` namespaces (never overlay contents or path-addressed texture folders), store PNG and OGG entries uncompressed (in per-client-version variant zips too). The zip stays deterministic; each merge logs and reports the bytes saved.
- **Plugin-pack adapters for BetterModel, MythicCrucible and CraftEngine** (`bettermodel`, `mythiccrucible`, `craftengine`): their generated packs are staged and merged like the other built-ins. The paths follow each plugin's documented default output (BetterModel 1.x `BetterModel/build.zip` or the `build` folder, MythicCrucible 5.x under `MythicMobs/`, CraftEngine 0.0.x `CraftEngine/generated/resource_pack.zip`); they were not checked against a live install, and `plugin-packs.sources.<alias>.path` overrides them. CraftEngine sending its own pack (`resource-pack.delivery.send-on-join`, and up to 26.5 `auto-upload`/`resend-on-upload`) is reported like ItemsAdder, Oraxen and Nexo hosting, and `/pm fixup craftengine` turns it off; the `upload`/`send_pack` workflow steps of CraftEngine 26.9+ are not checked.
- **SHA-256 pin for remote packs** (`remote-packs.<alias>.sha256`, config-version 10): a download whose SHA-256 differs is discarded, a cached copy that does not match the pin is left out of the merge (set aside as `<alias>.zip.unpinned`, not deleted, until a download matches the pin; used again if the pin is changed to match it), and a cached copy that matches needs no download. An invalid pin skips the pack with a warning. `/pm fetch` and the console now show why a pack counted as cached (304, or the pin matched).
- **Scheduled remote refresh** (`remote-packs.<alias>.schedule`, config-version 10, off unless set): `every <n>m|h|d` or a five-field cron expression in the server's time zone. Due packs are fetched by a once-a-minute background check, and a merge is requested only when a pack's bytes changed: a 304, a matching pin or a 200 with identical bytes (compared by SHA-256, stored in the cache sidecar) is not a change. `/pm fetch` shows the next scheduled check; an invalid schedule is logged and the pack keeps its refresh policy.
- **Discord webhook notifications** (`notifications.discord`, config-version 10, off by default): rollback after failed validation, upload failure, hosting problems and their recovery (checked on each publish), and optionally every publish with new content. Posted in the background from editable templates, with mentions disabled, at most one message per event every `per-event-seconds` (300; the skipped count is added to the next one) and `max-per-minute` (10) overall; a Discord 429 pauses sending. `webhook-url` accepts `${ENV_VAR}` and its token is never logged.
- **Bedrock conversion v2** (`bedrock.*`, config-version 11). The whole item-definition tree is converted: `range_dispatch`, `select` and `condition` (on `custom_model_data` and the other properties Geyser's predicates cover) become Geyser predicates, `composite` uses its first part, anything else is listed with `bedrock.debug`. Legacy `custom_model_data` overrides in `models/item/<id>.json` are converted when the item has no item definition. Models are resolved through their parents (`#texture` variables, `item/handheld` shown as handheld). 3D models (`bedrock.convert-3d`, default on) become Bedrock geometry and an attachable when that keeps their look (one texture, no face UV rotation, single-axis element rotation, a static texture); Java display transforms are not converted, so in-hand placement follows Bedrock defaults. Item models outside the `minecraft` namespace are mapped under `bedrock.item-model-base-items` (default `minecraft:paper`), per model overridable with `bedrock.item-model-base-item-overrides`. Not checked against a live Geyser server or Bedrock client.
- **Bedrock players are detected through the Geyser API** as well as Floodgate, so Geyser without Floodgate no longer gets the Java pack sent to Bedrock players. `/pm status` names what detection uses.
- **Update notices from the PCX service** (`service`, config-version 12, on by default). At start-up and every six hours PackMerger asks `api.pcx.sh` in the background what is new: a newer release, the author's announcements (each shown once; critical ones on every start), and whether this Minecraft version needs a newer PackMerger or this version has a known problem. The console shows it, and players with the new `packmerger.service` permission (op, included in `packmerger.admin`) are told on join. Nothing about the server is sent, each part has its own switch (applied at once by `/pm reload`: a check switched on asks right away, and with all three off the six-hourly check stops), and an unreachable service changes nothing. `/pm status` shows whether it is on.
- **Last working configuration kept.** Every `config.yml` that loads (at start-up and on `/pm reload`) is saved as `config.last-good.yml`. When `config.yml` is not valid YAML at start-up, PackMerger runs with those settings instead of the defaults and the console names the file, the line and column of the problem and `/pm reload`; without a saved copy it runs on the defaults with no automatic merge, upload, file watching or PCX service request until the file is fixed. `/pm reload` of a broken file keeps the settings in use and tells the sender why, and `/pm verbose`, `/pm priority` and `/pm profile switch` refuse to save into it. A broken `config.yml` is never updated or overwritten.
- **`/pm changelog`**: the recent PackMerger releases.
- **`/pm language download <code>`** and the `language` setting: a published translation is saved as `messages_<code>.yml` after its SHA-256 is checked (an edited copy is kept as a backup); messages a translation lacks are shown in English.
- **`/pm report [notes]`**: the last error PackMerger logged, `config.yml` with passwords, keys, addresses and links stripped, and your notes, written to `report-preview.txt` and summarised in chat. Only `/pm report confirm` from the same admin within five minutes sends it, and the answer is a private link kept for 30 days.
- **Merge size caps** (`merge.limits`, config-version 7): `max-entry-size-mb` (128), `max-total-size-mb` (1024), `max-entries` (200000), `max-remote-download-mb` (512). A pack over a cap, or one that cannot be read, is left out whole instead of half-applied, and `/pm merge` names it.

### Changed
- The replies of `/pm fetch`, `/pm profile`, `/pm priority` and `/pm inspect export`, and the join alert about pack hosting, come from `messages_en.yml` now (new keys `fetch.*`, `profile.*`, `priority.*`, `inspect.*` and `status.hosting-alert`), so they can be changed and translated like the rest. The English texts are the same; names shown in them (packs, profiles, remote-pack aliases) are now shown as written instead of being read as MiniMessage tags.
- `packmerger.admin` includes `packmerger.notify`, as every permission the plugin checks is part of the admin node. Everyone has it by default, so nothing changes unless it was taken away from an admin group.
- **The update check moved to the PCX service.** PackMerger no longer reads `versions.json` from GitHub. On the first start a 1.3.x `config.yml` is updated in place, keeping every other line and comment: `update-check` becomes `service`, `update-check.enabled: false` becomes `service.enabled: false`, `update-check.url` is dropped, and the previous file is kept as `config.v<version>-backup.yml` (`config.v6-backup.yml` for 1.3.0). The join notice is sent to players with `packmerger.service`, which `packmerger.admin` includes, so an admin can opt out by negating it.
- **An older `config.yml` is brought to the current `config-version`** on start-up and on `/pm reload`, whatever its version: keys that moved are rewritten, `config-version` is set (added when the file has none), every other line and comment stays, and the previous file is kept as `config.v<version>-backup.yml`. Options the file does not list use their defaults, as the console says. A `config.yml` that is not valid YAML is left alone and the last working configuration is used (see above); the `reports version` notice then names `config.last-good.yml` when that copy is older. The bundled `config.yml` comments describe each option without its version history.
- **Geyser mappings format 2.** The Bedrock converter writes Geyser's custom-item mappings format version 2 (item-model definitions with predicates, identifiers `packmerger:<name>`), which needs a Geyser build with custom item API v2. Two fixes come with it: definitions outside the `minecraft` namespace (for example `assets/nexo/items/ruby.json`) were written under `nexo:ruby`, which is not a Java item, so Geyser could not map them; and two textures whose names sanitised to the same key (`a:b_c`, `a_b:c`) shared one, so the second texture was dropped.
- **Proxy message protocol 3.** Backends and proxy plugins of 1.4 speak protocol 3 (1.3 spoke 2) and reject messages of another version with a log line that names the side to update; update the proxy plugin and the backends together.
- Folia: the `notify` on-new-pack broadcast and the admin hosting alert check permissions and send messages on each player's own region instead of an upload thread.
- Bedrock conversion reads the merged pack's entries from the zip as it needs them (item definitions, their models and textures) instead of loading the whole pack into memory first.
- **Warnings and errors are warnings and errors in the server log.** They were written to the console as INFO lines with a coloured `[WARNING]` or `[ERROR]` tag, so log filters, monitoring and anything else reading the log by level never saw PackMerger report a problem. They are now `WARN` and `ERROR` lines (prefixed `[PackMerger]` by the server), with a stack trace in the same entry as its message; info and debug lines keep their coloured tags.
- Hot reload: running out of OS file-watch handles (Linux inotify limits) is logged as a warning that names the sysctl settings, not as an error with a stack trace.
- Dependency updates: the S3 provider downloads MinIO 9.0.4 and its current libraries (OkHttp 5.5.1, Jackson 2.21.8, Guava 33.7.2, Bouncy Castle 1.86 and others), each checked against its SHA-256 as before.

### Fixed
- BungeeCord: the proxy's request to the backend to send the network pack, and the handshake acknowledgement, could be lost for 1.20.2+ clients. The plugin sent them one second after BungeeCord's server switch, which for those clients happens before the backend's configuration phase; when configuration took longer, the messages reached the backend before the player was in play, and Paper does not pass them on then. The player got no pack from the proxy, or, with `distribution.proxy-handshake`, a second copy from the backend (5 of 20 runs of the BungeeCord proxy suite with Paper 26.3 backends). The plugin now waits until the backend has the player in play (BungeeCord's `ServerConnectedEvent`), and a pack update or `/pmproxy reload` reaches a player still configuring on a new backend once it has. Velocity was not affected: it already waits for the backend's join.
- The pack relay to the proxy (`distribution.proxy-notify`) could be lost: when the player carrying it left in the same moment, the proxy was closing that connection and dropped the message, while the backend counted it as delivered and never sent it again, so the proxy offered no network pack. Seen behind BungeeCord with 1.21.4 backends. A relay whose carrier leaves within five seconds is now sent again through another player (or the next one to join); the proxy takes the repeat as the same pack.
- `/pm apply @a` (and any selector matching several players) failed on Paper and Folia with "Only one player is allowed": the Brigadier argument accepted a single player. It now takes several, as Spigot already did; `/pm preview` still requires exactly one.
- Remote packs with `refresh: "on-reload"` were not fetched at startup, and `on-startup` packs were fetched again on every `/pm reload`. `on-reload` packs are now fetched on startup and on reload, `on-startup` packs on startup only, as documented.
- `/pm apply` sent nothing while `distribution.enabled` was false, yet replied that the pack was sent. It now sends the pack; `distribution.enabled: false` turns off only the automatic sends, as the config comment says.
- A `config.yml` value of the wrong kind (a word where a number or `true`/`false` belongs, one value where a list belongs, a value where a section belongs, or the other way round) was quietly replaced by the default. The console now names each such key and what it should be, at start-up and on `/pm reload`.
- The proxy plugins' `config.properties`: `required` and `resend-on-update` read anything but `true` as `false`. Another value is now reported and the default used (`resend-on-update` stays on). A `url` that is not an http(s) link and a `sha1` that is not 40 hexadecimal digits are reported too.
- `/pm verbose on|off`, `/pm priority up|down|top|bottom|set`, `/pm profile switch` and `/pm inspect export` read and wrote files on the server's main thread, which stalls the server while the disk is slow. They now do that in the background and reply when it is done. A change of `config.yml` asked for while `/pm reload` or another change runs is refused with a message (new keys `config-busy` and `config-change-failed`).
- Work that finished while PackMerger was being disabled (a merge, an upload, a remote fetch) could throw when it scheduled its follow-up task, since the server refuses tasks from a disabled plugin. The task is now dropped instead, on Paper, Folia and Spigot alike. On Paper and Folia a task for a player who has just left no longer runs for them, as on Spigot.
- **The plugin loads without Maven Central.** The S3 SDK (MinIO and its ~13 MB of dependencies) is no longer downloaded in `onLoad` on the main thread for every server. It is fetched only when `upload.provider` or `upload.fallback` uses S3, in the background, and a failed download now fails only S3 uploads (with the reason, retried on the next upload) instead of the whole plugin.
- **Presigned S3 URLs no longer expire.** With `acl: "private"` the published URL is re-signed once half of `presign-duration-hours` has passed, without uploading the pack again; joining players, self-heal resends and the proxy relay get the new URL. `presign-duration-hours` is capped at 168 (the S3 limit).
- **S3 retention no longer deletes other servers' packs.** It deleted every `.zip` under `path-prefix` beyond the newest `keep-latest`, so servers sharing a bucket (the default prefix is empty) deleted each other's live packs. It now deletes only objects this server uploaded (recorded in `cache/s3-uploads.json` and checked against the object's uploader metadata), never the object behind the pack currently offered. When another server already owns the same `<sha1>.zip`, this server uploads to `<sha1>-<instance>.zip` instead. Objects uploaded before 1.4.0 are not in the record and are left alone.
- **`/pm reload` no longer blocks the main thread.** Config reload, restarting the self-host server and re-fetching remote packs run on the async scheduler; a second reload while one runs is refused, the sender is told when the config is reloaded or why it failed, and the provider is not swapped under an upload in progress.
- Proxy (Velocity/BungeeCord): a new URL for the same pack (same SHA-1) is stored and used for new sessions, but online players are no longer offered the pack again.
- `sounds.json`: `"replace": true` in the higher-priority pack discards the lower pack's sounds; a malformed event no longer throws.
- `pack.mcmeta`: overlay entries that use one directory for different format ranges are all kept (one range written with different fields, such as `formats` plus `min_format`/`max_format` against `min_format`/`max_format` alone, is still one entry); a custom `packs/pack.mcmeta` keeps the merged `overlays` and `filter`; the generated default declares the running server's pack format instead of 46.
- Font glyphs defined by two packs are reported as a collision naming both.
- Zip entries with a `..` path segment are skipped.
- An unparsable higher-priority JSON file now wins as-is instead of being overwritten by the lower packs' merged JSON.
- **Remote packs stream to disk under `max-remote-download-mb`.** Downloads were read into memory with no size check; they are now written to a temporary file, refused when `Content-Length` is over the cap and aborted once the streamed size passes it, keeping the cached copy. A deleted cache file is downloaded again instead of a `304` being reported as success. Logs show the configured URL without credentials or query string, never the environment-substituted one.
- **A remote origin that stalls can no longer hang `/pm reload` or the scheduled refresh.** The request timeout only covered the wait for the response headers, so an origin that stopped mid-body kept the download (and the reload holding it) waiting forever. A download is now aborted after 60 s without data or 10 minutes overall, keeping the cached copy.
- **Polymath streams the pack** from disk instead of holding it in memory twice, and `upload.polymath.secret` resolves `${NAME}` environment variables like `distribution.proxy-secret`.
- **Self-host under load:** when `rate-limit` downloads are running, further downloads wait up to 30 s for a slot instead of getting `429` at once (and only then get `429` with `Retry-After`); a download whose client stops reading for 30 s is closed so it cannot hold a slot; the server pool has a thread per slot plus spares instead of `max(4, cores)`. A client that has started a request but not finished its request line and headers within 10 s is disconnected, so slow-header (slowloris) clients cannot hold pool threads; a connection that sends nothing holds no pool thread.
- **Proxy double offer:** with `distribution.proxy-notify` on, the backend sends its pack under the proxy's network pack id, so if both the backend and the proxy offer it the second offer replaces the first instead of stacking two copies. The message format is unchanged.
- Polymath and S3 uploads are tried up to three times (2 s, then 4 s apart) before the fallback provider is used.
- Validation: `pack-format-check: "warn"` is a warning whatever the drift (it raised an error for drift above 1, which with rollback discarded every merge after a server upgrade); a non-object `pack.mcmeta` is an error instead of an exception; missing-texture/model warnings skip `minecraft:` references the pack set does not ship, so `fail-on-warnings` is usable; an unknown newer server version is reported once.

### Removed
- The unused commons-compress dependency.

## [1.3.0] - 2026-10-13

Delivery reliability: every player gets the pack, every time, and the pack that is
advertised is always the pack that is served. Self-hosting works out of the box, and
tells you exactly what to fix when it can't.
Plugin packs are discovered from many more plugins and re-merged when a plugin
rebuilds its pack, and colliding item definitions, models and overlays are merged
the way the client actually reads them.

### Added
- **Self-heal resend**: `FAILED_DOWNLOAD` or `DISCARDED` triggers a resend after `distribution.retry.delay-ticks` (default 40), at most `distribution.retry.max-attempts` (default 3) times per session. `INVALID_URL` and `FAILED_RELOAD` are not retried; a specific diagnosis is logged instead.
- **`distribution.enforce-required`** (default off): with `required: true`, kick players who decline the pack, or whose download still fails after the retries, with a configurable MiniMessage `kick-message`.
- **`distribution.skip-bedrock-players`** (default `true`): Floodgate (Bedrock) players are not sent the Java pack. Detected through the Floodgate API when Floodgate is installed.
- **Reachability verification** (`upload.self-host.verify`, default `true`): after every upload the first KiB of the pack is fetched from `127.0.0.1:<port>` and from the advertised URL and compared byte for byte (the latter catches closed ports, missing NAT hairpinning and misrouted proxies). It runs off the main thread, and the new pack is only served at `/pack` once it is published (the check uses a one-off `?pm-verify=` token), so the advertised SHA-1 always matches what `/pack` serves. Failures are logged, sent to online admins and shown in `/pm status`.
- **`upload.fallback`** (default `[]`): providers to publish through, in order, when `upload.provider` fails to upload or (self-host) fails verification or has a non-routable auto host, e.g. `["s3"]`. If nothing better works, a self-host URL that failed its check is still used rather than sending no pack.
- **`upload.self-host.public-host`**: host name or IP for the auto-built URL.
- **`upload.self-host.detect-public-ip`** (default `false`) and `public-ip-services`: opt-in lookup of the server's public IP. This contacts a third party (by default Amazon checkip, then ipify), which learns the server's IP; it runs once per start/reload and only when `public-url` and `public-host` are empty.
- **`/pm status`** shows the hosting route (and why a fallback was used), the self-host port and whether it is listening, the resolved host and where it came from (with the exact setting to change when it is not routable), and the last verification result with its reason and time.
- Admins (`packmerger.admin`) get a notice a few seconds after joining when players probably can't download the pack.
- Self-host warns when its port is out of range, equals the Minecraft port, or collides with `rcon.port`/`query.port` (when enabled).
- `messages_en.yml` keys missing from an older copy on disk now fall back to the bundled text instead of showing the raw key.

- **13 more plugin-pack integrations**: Nova, BetterHUD, ValhallaMMO, vane-core,
  BackpackPlus, BetterStructures, CannonRTP, EternalTD, InfiniteVehicles,
  MegaBlockSurvivors and ResurrectionChest from disk, plus MMOInventory and
  RealisticSurvival, whose packs are downloaded from the author's published link
  only while the plugin is installed (opt out with
  `plugin-packs.sources.<alias>.enabled: false`).
- **Cluster sources**: a folder holding several packs is unioned into one staged
  pack (lang/atlas/sounds/model JSON merged, first pack wins other clashes).
  Folders of packs are detected automatically; `cluster: true` forces it.
- **Operator-defined adapters**: any alias under `plugin-packs.sources` that is not
  built in becomes an adapter (`plugin`, `path` (string or list), `cluster`,
  `enabled`), so new plugins need no release. Built-ins accept the same keys, and
  `url` for the two download-only plugins.
- **Plugin pack watcher** (`plugin-packs.watch.enabled`, `interval-seconds`,
  default on / 5 s): polls the resolved source paths and re-merges when a plugin
  rebuilds its pack, so `/oraxen reload`-style rebuilds no longer need a `/pm`
  command.
- **Stability check** (`plugin-packs.stability.polls` / `interval-millis`, default
  3 / 1000): a changed source is copied only once its size and mtime hold steady,
  so half-written zips are never staged; a still-changing source is retried.
- **`/pm merge`**: re-stages plugin packs, merges and uploads without reloading the
  config. It was documented before but did not exist.
- `/pm status` lists the plugin packs merged on the last pass.
- ItemsAdder zip protection and `compress-json-files` are detected and reported in
  the admin advisory.

- **`merge.model-policy`** (`whole-file` | `deep`) controls how colliding models
  and blockstates are combined. See "Changed" for the new default.
- **Merge notes in provenance**: every collision warning and automatic rewrite a
  merge strategy makes is stored with the file in the provenance sidecar and shown
  by `/pm inspect collisions` and `/pm inspect export`. The console prints one
  summary line per merge.
- **Overlay format repair**: when two packs' overlay lists are combined and any
  entry reaches format 64 or below, entries that only declare
  `min_format`/`max_format` gain the matching `formats` range, which 1.21.9+
  clients require for the list to load. The merged `pack.mcmeta` also declares the
  union of both packs' format ranges in a consistent shape (`min_format`/
  `max_format`, plus `supported_formats` and an in-range `pack_format` when the
  range reaches format 64 or below).

- **Pack registration API**: `PackMergerApi.registerPack(plugin, alias, Path|URI[, PackOptions])`,
  `unregisterPack(alias)` and `getRegisteredPacks()`. Registered packs are staged
  into `packs/.api-packs/<alias>.zip` with the same validation, cluster union and
  stability check as plugin packs, are placed in `priority:` by alias, and are
  dropped automatically when the owning plugin is disabled. Registering schedules a
  (coalesced) merge. `PackMergerApi.get()` returns the API (it is also registered
  with Bukkit's `ServicesManager`).
- **`PackMergerCollectPacksEvent`**: fired asynchronously at the start of every merge
  so plugins can contribute packs lazily; packs registered from it are part of that
  merge.
- **Other pack hosts**: PackMerger detects ItemsAdder (`resource-pack.hosting.*`),
  Oraxen (`Pack.upload.enabled`, `Pack.dispatch.send`) and Nexo (`Pack.server.type`)
  hosting or sending their own pack, plus ItemsAdder unzip protection and
  `compress-json-files`, and reports them on the console, in `/pm status` and to
  admins on join with the exact setting to change.
- **`/pm fixup <itemsadder|oraxen|nexo>`** backs up that plugin's config
  (`<file>.packmerger-backup-<date>`), writes the fix (keeping comments) and says
  which reload command to run; **`/pm fixup`** lists the findings and
  **`/pm fixup dismiss`** hides the current ones (persisted in
  `dismissed-warnings.yml`).
- **`/pm verbose [on|off]`** switches debug logging at runtime and saves it as
  `log-level` (`debug`/`info`).
- **`merge.output-copy-to`** (default `[]`): folders that get a copy of every
  merged zip (written via a temp file; folders inside `packs/` are refused).
- **`/pm status`** also shows the last upload result, each installed
  pack-generating plugin and its state, API-registered packs, other pack hosts,
  the Bedrock/Floodgate/Geyser state and the log level.
- **Bedrock**: Geyser's folder is detected (an installed `Geyser-*` plugin's data
  folder, then `plugins/Geyser-Spigot`, then `plugins/Geyser-Paper`) instead of
  assuming `Geyser-Spigot`.

- **BungeeCord proxy plugin** (`packmerger-bungee`, new jar in every release). Bungee
  has no resource-pack API, so it asks PackMerger on the player's backend to send the
  network pack with a signed request; needs `secret` on both sides and PackMerger on
  the backends. Same config and behaviour as the Velocity plugin otherwise.
- **Signed proxy messages**: `distribution.proxy-secret` (backend) and `secret`
  (proxy `config.properties`), `${ENV_VAR}` supported. Messages on `packmerger:pack`
  carry an HMAC-SHA256; with a secret set the proxy rejects unsigned, forged and
  replayed (older) updates. Without one it accepts any backend's update and warns.
- **Proxy modes**: `mode=network` (default; one pack, optionally limited to the
  backends in `accept-from=`) or `mode=per-server` (each backend's own pack, offered
  when a player connects to it). The proxy warns when two backends publish
  competing network packs.
- `/pm status` shows the proxy link: notify on/off, signed or not, last relay time
  and carrier, or "update pending until a player joins".

### Fixed
- Hosting route wording distinguishes a failed reachability check from a non-routable auto host; the file watcher warns when it cannot watch every folder (inotify limit); the `/pm reload` republish works on a stable copy of the output zip.
- **Returning players got no pack.** The persistent player cache skipped the send on rejoin when the hash matched, but the client drops server packs on disconnect, so those players played without the pack (and `required` was never applied to them). The pack is now sent on every join; the client's own SHA-1 cache still avoids re-downloading an unchanged pack.
- **Every merge was a "new pack".** Zip entries carried the current time, so identical content produced a different SHA-1 each merge (notify/resend spam, client re-downloads, S3 object churn). Merged and staged plugin zips are now deterministic (sorted entries, fixed timestamps).
- **Hash/URL mismatch window.** The new SHA-1 was advertised before the upload finished, and a failed upload left the new hash paired with the old URL. The `(URL, SHA-1, pack UUID)` record is now published as one unit only after the upload succeeds; a failed upload keeps the previous pack live (and fires `PackUploadFailedEvent`). Self-host serves a snapshot (`output/.self-host/<sha1>.zip`), so a running merge never changes the bytes behind an advertised hash, and `upload()` fails instead of advertising a URL when the HTTP server could not bind.
- **No pack after a restart or `/pm reload` until a merge succeeded.** The existing merged pack is now re-published immediately on startup and after `/pm reload`, so validation rollback really keeps the previous pack live, and self-host no longer answers 503 after a reload. The self-host HTTP server keeps running through `/pm reload` when its port is unchanged.
- **Players who joined before the first merge never got the pack** (with the default `on-new-pack: notify`). They are now sent it as soon as the first pack is published.
- **Pack stacking and stripping other packs.** The pack UUID was derived from the hash, so add-mode stacked a new copy next to the stale one, and replace mode called `clearResourcePacks()`, removing packs sent by the proxy or other plugins. PackMerger now uses one stable UUID per server (`nameUUIDFromBytes("packmerger:" + server-name)`) and only ever removes its own pack.
- **Status handling ignored the pack id.** A status report for another plugin's pack was treated as PackMerger's. Reports are now filtered by PackMerger's pack UUID.
- **Self-host advertised `http://localhost:<port>/pack` on most servers**, silently. The URL host is now resolved from `public-url`, then the new `public-host`, then an opt-in public IP lookup, then `server-ip`, then the bind address, preferring the first publicly routable one. A loopback/private/link-local/CGNAT/`0.0.0.0`/ULA result is still used (LAN players can download) but logged as a warning on every merge, shown to admins on join and explained in `/pm status`.
- **`public-url` could not point at an arbitrary path**: `/pack` was appended unless the URL already ended in `/pack`, so `https://cdn.example.com/rp.zip` became `.../rp.zip/pack`. `public-url` is now a complete URL; `/pack` is only appended when the URL has no path at all (`http://host:port` or `http://host:port/`). URLs ending in `/pack` behave as before.
- **No check that the pack could actually be downloaded.** See "Reachability verification" below.
- **Self-host HTTP handler**: `/pack` was a prefix match (`/packfoo` served the pack), `HEAD` returned 405, and there was no `ETag`, `If-None-Match` or `Range` support. Now: exact path matching, `GET`/`HEAD`, strong SHA-1 `ETag` with `304`, single-range `206`/`416`, `Cache-Control: no-cache`; the rate limiter is unchanged (HEAD and 304 don't take a download slot). A download streams from the file it opened, so publishing a new pack mid-download can't break it, and old snapshots that are still open (Windows) no longer make the upload fail.
- The self-host request threads are shut down with the HTTP server (they leaked on every provider switch).
- Config/README drift: `debug: false` (the key is `log-level`), the provider list now includes `s3`, and the rollback comment no longer says "once enabled in 1.1.0". (`/pm merge`, which the docs already mentioned, now exists; see Added.)

- **1.21.4+ item definitions are merged correctly.** Two packs defining the same
  `items/*.json` as `range_dispatch` on the same property now keep both packs'
  `entries` (unioned by threshold, sorted, higher priority wins a shared threshold
  with a warning naming both packs); `select` nodes on the same property have
  their `cases` unioned by `when`; matching `fallback` nodes are merged too.
  Before, the lower-priority pack's entries were silently dropped, and mismatched
  node types produced an invalid hybrid with both `cases` and `entries`.
  Non-combinable files now go to the higher-priority pack whole, with a warning.
- **Overlay directories are merged format-aware.** `<overlay>/assets/...` files used
  to bypass every merge strategy (plain overwrite); they now get the same lang,
  model, item-definition, atlas, font, sounds and blockstate handling as `assets/`.
- **Legacy `overrides` are sorted by `custom_model_data`** after merging (entries
  without one first), so CMD thresholds from different packs resolve correctly.
- **Hot reload sees nested edits.** The `packs/` watcher now watches every folder
  inside it (dot-folders excluded), so editing a file inside an unzipped pack
  folder triggers a merge.
- **EliteMobs and FreeMinecraftModels** are read from their current locations:
  `EliteMobs/resource_pack` (a folder of packs) and
  `FreeMinecraftModels/output/FreeMinecraftModels.zip` plus the
  `FreeMinecraftModels/resource_pack` folder of packs. The old paths stay as
  fallbacks.
- **Broken fallbacks removed**: `Nexo/pack/assets`, `ItemsAdder/contents` and
  `Oraxen/pack` produced packs with nothing usable at the root. Every staged
  source is now validated (`pack.mcmeta` or `assets/` at the root; a zip wrapped in
  one folder is unwrapped); a source that fails is skipped, logged, and listed in
  the admin advisory.
- **Stale staged packs no longer merge**: disabling an adapter, removing the
  plugin, or deleting its output now deletes `packs/.plugin-packs/<alias>.zip`;
  turning `plugin-packs.enabled` off clears the folder. Cached downloads in
  `packs/.remote-cache/` whose alias was removed from `remote-packs` are deleted
  too.

- **The plugin API and events did not work from other plugins.** PackMerger runs its
  code in an isolated classloader, so other plugins saw different `PackMergerApi`
  and event classes: the documented `((PackMerger) plugin).getApi()` did not even
  compile (there is no `PackMerger` class), and listeners for `PackMergedEvent`,
  `PackUploadedEvent` etc. never fired. The `sh.pcx.packmerger.api` package (and
  `MergeProvenance`, `PackValidator.ValidationResult` used in its signatures) is now
  loaded once and shared, and an end-to-end test drives the API from a separate
  plugin.
- **Bedrock clients kept stale packs**: the `.mcpack` manifest version was always
  `1.0.0` with fixed UUIDs, so clients that had it cached did not download updated
  icons. The version is now derived from the converted content.
- The default `update-check.url` (used when the key is missing) pointed at a `main`
  branch that does not exist; it now matches the `master` URL in config.yml.
- Docs drift: README's logging section described a `debug` key; the documented
  `PackMerger` class / `getApi()` example is replaced by `PackMergerApi.get()`.

- **Proxy: a pack published with nobody online never reached the proxy.** The push
  needs a connected player; it now waits and goes out through the next player who
  joins (as soon as their connection listens on the channel). A warning names the
  likely cause when no connection listens (proxy plugin not installed).
- **Proxy: a proxy restart fell back to the stale `url` in config.properties.** The
  last pack each backend pushed is kept in `state.properties`; editing `url=` still
  takes over on the next start.
- **Proxy: players already online kept the old pack after an update.** The proxy now
  offers the updated pack in place (`resend-on-update`, default `true`), under one
  stable pack id, and offers a given pack once per session instead of on every
  server switch.
- **Proxy: backend and proxy both sending the pack went unnoticed.** The backend
  warns on startup and reload when `proxy-notify` is on while `distribution.enabled`
  is true, and when proxy messages are unsigned.
- **The Velocity plugin reported a hard-coded version (`1.2.0`).** The version now
  comes from the build. It is also compiled for Java 21 (Velocity's minimum) instead
  of Java 25; the Bungee jar and the shared code target Java 17.
- `config.yml` mentioned a Bungee proxy that did not exist; it does now.

### Changed
- **Paper 26.3 support.** The pack-format registry maps 26.3 to format 97 (26.2 → 88 verified against the server jar). The jar stays compiled against `paper-api 26.1.2` on purpose: Paper 26.3 ships Adventure 5, and a jar compiled against it binds Adventure-5-only descriptors that throw `NoSuchMethodError` on 26.1/26.2, while Adventure 5 keeps the Adventure-4 descriptors as bridges. `api-version` stays `26.1`.
- **End-to-end suite runs on Paper 26.3** (was 26.1.2) through the pcxgg fork of plugwright (`3.1.0-pcx.1`), whose bots use the pcxgg mineflayer / minecraft-protocol / minecraft-data forks with 26.3 support. The Gradle plugin resolves from `mavenLocal()` and the runner is linked from a sibling `../plugwright` checkout (see README, End-to-end tests). The fixture packs declare `min_format` 84 / `max_format` 97, so the same 61 tests also pass on 26.1.2.
- **GitHub org renamed to `pcxgg`.** The update check reads `versions.json` from `github.com/pcxgg/PackMerger`, and the generated proxy config and docs link there too. The old `PCX-Network` URLs redirect.
- **`upload.self-host.port` defaults to `-1` (Minecraft port + 1)** instead of `8080`. Configs that set a port explicitly (the generated config.yml always did, with `8080`) keep that port; only a config without the key moves to Minecraft port + 1. On hosting panels, allocate that port (or set an allocated one).
- **`public-url` is used as a complete URL** (see Fixed). If you relied on `/pack` being appended to a URL with another path (e.g. `https://example.com/mc` meaning `https://example.com/mc/pack`), write the full URL.
- **`distribution.cache` was removed.** Existing configs keep working; the section is ignored and a one-line notice suggests deleting it. `plugins/PackMerger/cache/player-cache.json` is no longer read or written and can be deleted.
- **`use-add-resource-pack: false` no longer clears every server pack.** It removes PackMerger's own previous pack and sends the new one; packs from a proxy or other plugins stay applied. `true` sends without the explicit removal (the stable UUID makes the client replace PackMerger's pack in place).
- **`distribution.required` only sets the client flag**, as before, but the config no longer claims that players are kicked; enable `enforce-required` for that.
- **Bedrock players no longer receive the Java pack** by default (`skip-bedrock-players: true`).
- `PackSentToPlayerEvent` is fired on the player's region thread; `bypassedCache()` now means "forced send" (`/pm apply`, `on-new-pack: resend`, self-heal resend, or the first publish reaching an early joiner).
- `getCurrentPackUrl()` / `getCurrentPackSha1Hex()` describe the published pack and always change together.
- A re-merge with identical content logs `Merged pack SHA1: <sha1> (unchanged)` and does not trigger `on-new-pack`.

- **Default model/blockstate merge is now whole-file** (`merge.model-policy:
  whole-file`). When two packs ship the same model or blockstate, the
  higher-priority file wins whole; only model `overrides` and blockstate
  `multipart` (when both files use it) are still combined. The old key-by-key deep
  merge could build broken hybrids (an `item/generated` model inheriting another
  pack's `elements`, a blockstate with both `variants` and `multipart`). Configs
  without the key get the new default; add `merge.model-policy: deep` to keep the
  previous output.
- `config-version` is now 6 (was 2). New keys: `distribution.enforce-required`,
  `distribution.retry`, `distribution.skip-bedrock-players`,
  `distribution.proxy-secret`, `upload.self-host.public-host`, `detect-public-ip`,
  `public-ip-services`, `verify`, `upload.fallback`, `plugin-packs.watch`,
  `plugin-packs.stability`, the extra `plugin-packs.sources` keys,
  `merge.model-policy` and `merge.output-copy-to`. All default safely when
  missing; `distribution.cache` was removed.
- The plugin-pack watcher is **on by default**. It only reads file sizes and
  timestamps; set `plugin-packs.watch.enabled: false` to get the old behaviour
  (re-stage only on merge).

- ItemsAdder zip protection / `compress-json-files` moved from the plugin-pack
  advisory to the new other-pack-host report (console, `/pm status`, admin join
  notice, `/pm fixup itemsadder`). The older `protect-file-from-unzip.enabled` /
  `.extreme` keys are detected too.
- **Proxy message format v2.** Update the proxy plugin together with the backends:
  the 1.2 proxy plugin ignores messages from newer backends (logged as malformed);
  newer proxies still accept the 1.2 format, but only when no secret is set. The
  Velocity `config.properties` gains `secret`, `mode`, `accept-from` and
  `resend-on-update` (appended with comments to an existing file).


## [1.2.0] — 2026-06-18

Brings PackMerger onto the 2026 Minecraft/Paper line, adds automatic discovery of
packs generated by other plugins, and closes the biggest tooling gaps.

### Changed

- **Built against Paper 26.1.2 (Minecraft's new year-based versioning) on Java 25.**
  Mojang switched from the `1.21.x` scheme to `<year>.<drop>.<patch>` after 1.21.11;
  the build now targets `io.papermc.paper:paper-api:26.1.2.build.+`, the Gradle
  toolchain is Java 25, and `plugin.yml` `api-version` is `26.1`.
- **Pack-format registry brought current.** Added the late 1.21 line (1.21.7–1.21.8
  → 64, 1.21.9–1.21.10 → 69, 1.21.11 → 75) and the new 26.x scheme (26.1–26.1.2 →
  84, 26.2 → 88). The registry had stopped at 1.21.6, so the `pack_format` drift
  check was silently returning `UNKNOWN` (a no-op) on every server newer than that.
  Startup now logs the registry coverage vs. the running server version at debug.
- **Pack-format guardrail understands 26.1's `min_format`/`max_format`.** Since
  1.21.9 the `pack.mcmeta` format moved from `pack_format` / `supported_formats` to
  `min_format` / `max_format` (plain ints, or `[major, minor]`). The validator now
  reads both schemas, so the drift check actually runs on 26.1 packs — previously it
  saw no `pack_format` and silently skipped. A merged pack still declaring a stale
  format for an older version is now surfaced instead of shipping silently.

### Added

- **Automatic plugin-pack discovery.** PackMerger now detects installed
  pack-generating plugins — Oraxen, Nexo, ItemsAdder, ModelEngine, EliteMobs,
  FreeMinecraftModels — stages each one's current generated pack into
  `packs/.plugin-packs/<alias>.zip` before every merge, and **deep-merges** them
  through the format-aware strategies (not just whole-file overwrite). Reference an
  alias in `priority:` to control precedence; override a plugin's source path or
  disable it under `plugin-packs.sources.<alias>`. Re-staged on every merge, so
  `<plugin> reload` + `/pm merge` always picks up fresh output. Config:
  `plugin-packs` (`enabled`, `merge-delay-seconds`, `sources`).
- **Missing-integration advisory.** When a pack-generating plugin is installed but
  not being merged (disabled, or no generated pack found), admins are warned on the
  console at startup and on join.
- **Auto self-host port.** `upload.self-host.port: -1` derives the HTTP port from the
  Minecraft server port + 1, so operators don't have to pick a free port manually.
- **Bedrock / Geyser conversion (opt-in, experimental).** New `:packmerger-bedrock` module
  converts the merged Java pack's custom items into a Bedrock pack + Geyser
  custom-item mappings so Bedrock/Floodgate players see the same custom items.
  Targets the 1.21.4+ item-definition subset (`custom_model_data` → model → `layer0`
  texture, i.e. 2D item icons; 3D geometry is not yet converted). Writes a `.mcpack`
  + `<name>.geyser.json` to `output/bedrock/` and can auto-deploy them into Geyser's
  `packs/` and `custom_mappings/` folders. Config: `bedrock` (`enabled` — **off by
  default**, `auto-deploy-to-geyser`, `geyser-folder`, `debug`); new
  `PackBedrockConvertedEvent`. Verify against a live Geyser/Bedrock client before use.
- **Velocity proxy module (network-wide distribution).** New `packmerger-velocity`
  plugin offers the merged pack to every player from the proxy, so distribution is
  network-wide instead of per-backend. The proxy reuses the backend's existing
  hosting — give it the pack URL in its `config.properties`, and (optionally) set
  `distribution.proxy-notify: true` on backends to push live URL/hash updates over
  the `packmerger:pack` plugin channel. Shares a new `:packmerger-common` module (the
  `PackInfo` + message codec) with the backend.
- **CI workflow** (`.github/workflows/ci.yml`) running `./gradlew build` (full test
  suite + shaded jar) on every push and PR. Until now nothing ran the tests in CI.
- **Dependabot** (`.github/dependabot.yml`) for the Gradle and GitHub-Actions
  ecosystems, keeping dependencies and Action pins current via CI-gated PRs.
- **Gradle version catalog** (`gradle/libs.versions.toml`) as the single source of
  dependency versions; de-duplicates the MinIO coordinate that was declared twice.
- **`docs/TESTING.md`** documenting the per-release Paper + Folia smoke test and the
  integration-test roadmap for the (currently Bukkit-coupled) I/O layer.
- **`config-version` field** in `config.yml`. PackMerger logs a one-line notice when
  a config predates the current schema, so silently-defaulted new keys are visible.
- **bStats metrics** (plugin id `32086`), shaded + relocated. Anonymous usage stats
  only; opt out globally in `plugins/bStats/config.yml`. Init is guarded so a
  scheduler incompatibility never blocks enable.

### Build / dependencies

- **Monorepo.** Restructured into a Gradle multi-module build under a uniform
  `packmerger-*` naming scheme: `:packmerger-plugin` (the backend jar,
  `packmerger-plugin-<version>.jar`), `:packmerger-velocity` (the proxy jar,
  `packmerger-velocity-<version>.jar`), and the shaded-in libraries
  `:packmerger-bedrock` and `:packmerger-common`. Dependency versions live in the
  shared root `gradle/libs.versions.toml`.
- Gradle wrapper `8.12` → `9.6.0` (required for Java 25); pinned with a checksum.
- Shadow plugin `8.3.6` → `9.4.2` (required for Gradle 9).
- gson `2.11.0` → `2.14.0`, commons-compress `1.27.1` → `1.28.0`,
  minio `8.5.10` → `9.0.3`, JUnit `5.11.3` → `6.1.0`. MinIO 9.x is a major API
  rewrite — `S3UploadProvider` was migrated (`io.minio.http.Method` →
  `io.minio.Http.Method`); the runtime S3 upload path isn't CI-verified.
- GitHub Actions bumped: `checkout` v4 → v7, `setup-java` v4 → v5,
  `gradle/actions` v4 → v6, `action-gh-release` v2 → v3.
- The release workflow now runs `./gradlew build` (tests gate the release) on Java 25
  and publishes both jars.

### Fixed

- `PolymathUploadProvider` no longer echoes an unbounded upstream response body into
  the console on a failed upload; error messages are collapsed to a single,
  length-capped snippet.
- Update-check manifest URL pointed at the non-existent `/main/` branch (default is
  `master`), so the check silently 404'd; both the config default and
  `UpdateChecker.DEFAULT_URL` now use `/master/`. The admin-facing "update available"
  link points to the SpigotMC page.

## [1.1.0] — 2026-04-16

Operator-experience release. Correctness of the merge engine is settled from
1.0.x; this one focuses on observability, validation, admin workflow, and
external integrations.

### Added

- **Per-file merge provenance log.** Every output path now records which pack
  wrote it, every contributor (in merge order), the merge strategy used, and
  whether it was a true merge vs single-contributor pass-through. Persisted
  to `output/<merged-pack>.zip.provenance.json` so restarts don't blank the
  state. Exposed via `PackMerger.getLastMergeProvenance()`.
- **`/pm inspect` command family.**
  - `/pm inspect` — top-line summary of the last merge
  - `/pm inspect <pack>` — per-pack detail (files won + files overridden)
  - `/pm inspect collisions` — list of every path touched by 2+ packs
  - `/pm inspect export` — writes the full plain-text report to
    `output/last-merge-report.txt`
- **Plugin API + Bukkit events.** New `sh.pcx.packmerger.api.PackMergerApi`
  interface accessible via `plugin.getApi()` with accessors for the current
  pack URL, SHA-1, last merge time, and provenance, plus `triggerMerge()`.
  Six new Bukkit events fire at their natural call sites:
  `PackMergeStartedEvent`, `PackMergedEvent`, `PackUploadedEvent`,
  `PackUploadFailedEvent`, `PackValidationFailedEvent`,
  `PackSentToPlayerEvent`. See `docs/api-example.java` for a sample listener.
  Tagged `@Experimental` until 1.2 to allow iteration in 1.1.x.
- **`pack_format` vs server-version guardrail.** PackValidator now warns
  when the merged pack's `pack_format` doesn't match the running Minecraft
  version. Honors `supported_formats` ranges (int, array, and
  `{min_inclusive, max_inclusive}` object shapes). Config key:
  `validation.pack-format-check` (`warn` | `error` | `off`).
- **Rollback on validation failure.** Merges now write to
  `<output>.new.zip` first; validation runs against the temp, and the
  previous output is kept live if validation errors trip. Fires
  `PackValidationFailedEvent` with `rolledBack=true` so listeners can
  page someone. Config: `validation.rollback-on-errors` (default `true`)
  and `validation.fail-on-warnings` (default `false`).
- **Orphan asset detection.** New `OrphanDetector` scans the merged output
  for unreferenced `.png` and `.ogg` files and reports them as warnings.
  Reference discovery covers models, item definitions, blockstates, atlases
  (with directory glob expansion), font providers, and `sounds.json`. Config:
  `validation.detect-orphans` (default `true`) and
  `validation.orphan-report-limit` (default `20`).
- **`/pm priority` in-game reordering.** No more YAML edit + reload:
  `/pm priority list|up|down|top|bottom|set <pack> <n>`. Persists via
  `plugin.saveConfig()` and triggers an immediate re-merge. Note: Bukkit's
  config writer doesn't preserve comments on save — documented tradeoff.
- **Profiles / presets.** New `profiles:` + `active-profile:` config keys
  let operators flip between whole pack compositions atomically via
  `/pm profile switch <name>`. When profiles aren't in use (or the section
  is absent), PackMerger falls back to root-level keys — fully backwards-
  compatible with 1.0.x configs.
- **Remote pack sources (HTTP).** New `remote-packs:` config section lets
  admins declare pack aliases whose contents come from an HTTP(S) URL.
  Packs are downloaded into `packs/.remote-cache/<alias>.zip` and
  recognized in the merge pipeline by their alias. ETag / Last-Modified
  caching, env-var substitution for secrets, bearer + basic auth, HTTPS-
  required-by-default. New `/pm fetch [alias]` command. Zero new runtime
  deps — uses the JDK's `HttpClient`.
- **S3-compatible upload provider.** New `provider: "s3"` setting with
  support for AWS S3, Cloudflare R2, and Backblaze B2 (all via the S3
  API). Bundled MinIO SDK, fully shaded + relocated. Supports
  content-addressed or stable key strategies, public-read or presigned
  (private) ACLs, and a retention policy for content-addressed buckets.
  Jar grows from ~270 KB to ~13 MB as a result; document in release notes.
- **Two new `PluginLogger` categories:** `validation()` (light purple) and
  `remote()` (blue).
- **Runtime dependency loader.** New `PackMergerLoader` downloads MinIO and
  its transitive closure from Maven Central on first enable, verifies each
  artifact against a build-time SHA-256, and loads them through an isolated
  classloader. Cached in `plugins/PackMerger/libraries/` for subsequent
  starts. Drops the shipped jar from ~13 MB to ~360 KB.
- **Update check.** On enable, the plugin polls `versions.json` in the repo
  to see if a newer release is available and surfaces it in the console +
  as a chat notice to admins on join. Advisory only — no auto-download.
  Config: `update-check.enabled` / `update-check.url`.
- **Actual Folia support.** Swapped every `BukkitScheduler` call to the
  right Folia scheduler (AsyncScheduler for periodic async work,
  GlobalRegionScheduler / entity scheduler where a specific thread matters).
  `PackDistributor.sendPack` now self-schedules on the player's region so
  callers don't have to know about threading. `plugin.yml` declares
  `folia-supported: true`. Paper behavior is unchanged — the scheduler
  APIs we use exist on both.

### Changed

- `PackMergeEngine.merge()` now accepts an optional target-file override
  (`merge(File)`), used by `PackMerger` for the write-to-temp-then-validate
  flow. Backwards-compatible: `merge()` keeps writing to
  `plugin.getOutputFile()`.
- Merge provenance moved from a single fixed-name file
  (`output/.merge-provenance.json`) to a sidecar keyed by output name
  (`output/<merged-pack>.zip.provenance.json`). Lets rollback rename the
  zip and sidecar together.
- `FileWatcher` now explicitly ignores dot-prefixed entries so the
  `.remote-cache/` subdirectory can't trigger cascading merges.

### Dependencies

- MinIO Java SDK 8.5.10 + its transitive closure (OkHttp, Okio, Kotlin
  stdlib, Jackson, BouncyCastle, Guava, Xerial Snappy) is now downloaded
  at runtime by the loader rather than shaded into the plugin jar.
  Manifest and SHA-256 digests live in `RuntimeDependencies.java`
  (auto-generated at build time from the `runtimeDownload` Gradle
  configuration).

## [1.0.5] — 2026-04-16

### Fixed

- **Language file merging.** `assets/<ns>/lang/*.json` translations now
  key-union across packs instead of last-write-wins, so stacking multiple
  plugins that localize messages into `en_us.json` no longer silently drops
  one side's strings.
- **`pack.mcmeta` `filter.block[]` preservation.** Filter entries (used
  to hide specific vanilla assets) are now concat-deduped by
  `namespace|path` across packs, mirroring the 1.0.4 `overlays.entries`
  fix.
- **CustomModelData collision warnings.** When two packs claim the same
  `custom_model_data` predicate on an item model, a warning is now logged
  at merge time with the file path and predicate — no more silent
  "my knife turned into a pistol" bug reports.

## [1.0.4] — 2026-04-16

### Fixed

- **`pack.mcmeta` overlays preservation.** `overlays.entries[]` declarations
  (used by QualityArmory and other packs for version-specific asset
  directories) are now concat-deduped by `directory` instead of being
  dropped when a higher-priority pack's `pack.mcmeta` wins.

## [1.0.3] — 2026-04-16

### Added

- **Path-specific merge strategies.** The JSON merger is split into
  dedicated strategies per Minecraft format: models, blockstates, atlases,
  item definitions, equipment, sounds, font, pack.mcmeta.
- **QualityArmory compatibility.** Item-model `overrides` arrays from
  multiple packs now concat-dedup by predicate instead of being replaced,
  so CustomModelData entries survive.
- **1.21.4 item definitions.** `assets/<ns>/items/*.json` files are now
  recognised and deep-merged.
- **1.21.2+ equipment models.** `assets/<ns>/equipment/*.json` deep-merged
  per slot.
- **1.19.3+ texture atlases.** `sources` arrays concatenated with
  structural dedup instead of replaced.
- **Font providers.** `assets/<ns>/font/*.json` `providers` arrays now
  concat so custom chat-icon packs compose cleanly.
- Comprehensive strategy-level test suite.

## [1.0.2] — earlier

- Fix `saveResource` warning when `messages_en.yml` already exists.

## [1.0.1] — earlier

- Externalize player-facing messages into configurable `messages_en.yml`.
- Add `PluginLogger` with colored categories and configurable log levels.
