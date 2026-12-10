# Release checklist

What to check before tagging a release of PackMerger. The unit tests and the end-to-end suites
cover a lot, but some things only a person with the real setup can check. Tick it off for every
release, and note anything you skipped in the release notes. How to run each suite, and what it
covers, is in [TESTING.md](TESTING.md) and the README's "End-to-end tests".

## Automated

- [ ] `./gradlew cleanTest build` passes: every module's unit tests (MockBukkit 26.3, the unit-test
      kit's contracts) and `verifyShadedJar` for the plugin, Velocity and BungeeCord jars.
- [ ] The end-to-end suites pass with the error watcher on (no `-Pplugwright.errorWatcher=false`):
      `./gradlew :packmerger-plugin:plugwrightTest` (Paper 26.3, the full suite),
      `plugwrightTestFolia` and `plugwrightTestSpigot` (Folia and Spigot 26.3, the full suite as well).
- [ ] `./gradlew :packmerger-plugin:e2eMatrix -Pe2eJava21Home=<JDK 21>` with the Spigot jars
      (`-Pspigot1214Jar`, `-Pspigot12111Jar`, `-Pspigot2612Jar`, `-Pspigot262Jar`, `-PspigotJar`):
      every row of `build/reports/plugwright/matrix-versions.md` passed, Paper, Folia and Spigot
      from 1.21.4 to 26.3. A version the README claims and the matrix did not run is not tested.
- [ ] `./gradlew :packmerger-plugin:e2eLoad` (with `-PspigotJar`): 25 bots take the pack on Paper,
      Folia and Spigot 26.3 while it is re-merged, within the thresholds.
- [ ] `./gradlew :packmerger-plugin:plugwrightTestProxy -Pe2eJava21Home=<JDK 21>` (with `-PspigotJar`
      and `-Pspigot1214Jar`): a real Velocity 4.3.1, Velocity 3.4.0 and BungeeCord, each in front of
      two backends, on 26.3 and on 1.21.4 (Velocity 3.4.0 on 1.21.4 only), pass `proxies.spec.ts`;
      `build/reports/plugwright/matrix-proxy.md` lists all five environments.
- [ ] For a release that changes merging, uploading or distribution: `./gradlew
      :packmerger-plugin:e2eSoak -Pplugwright.env=local` (30 minutes on Paper) reports the heap
      trend flat, not growing. A shorter run says INCONCLUSIVE, which is not a pass.

## By hand

- [ ] **A vanilla client.** The bots speak the protocol but are not the game: join a Paper 26.3
      and a Paper 1.21.4 server with a vanilla client, accept the pack, and see it applied; with
      `distribution.configuration-phase.enabled: true` on Paper 1.21.7 or newer the prompt appears
      while connecting and not again after the join.
- [ ] **A vanilla client through a proxy.** Through Velocity and through BungeeCord the pack is
      offered once, and a server switch does not offer it again.
- [ ] **Bedrock / Geyser**, when the release touches the converter: the steps in TESTING.md.
- [ ] **S3, Polymath and the Discord webhook**, when the release touches them: a real bucket, a
      Polymath instance and a test channel (the suites use stand-ins or none).
- [ ] **The PCX service.** On a test server with internet access: the start-up check is silent
      when there is nothing to say, `/pm changelog` lists the releases on api.pcx.sh, and with
      `service.enabled: false` nothing reaches the service.
- [ ] **GitHub.** The CI workflow is green on the release commit, with the read token and with `without-test-kit`.

## Publishing

- [ ] The version in `build.gradle` and the `CHANGELOG.md` section agree, and the changelog says
      only what the runs above showed.
- [ ] README and the SpigotMC page (`spigot-resource.bbcode`) describe what this release does.
- [ ] Then the steps under "Releasing" in the README: tag, SpigotMC upload, and last, once the
      download exists, the announcement on api.pcx.sh.
