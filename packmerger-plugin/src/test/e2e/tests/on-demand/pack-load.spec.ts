import { loadTimeoutMs, runLoad, test } from '@plugwright/runner';
import { expectEveryBotGotThePack, packLoad } from '../support/load.js';

// Load run (plugwright test kit), run by ./gradlew :packmerger-plugin:e2eLoad on Paper, Folia and
// Spigot 26.3: 25 bots (-Pplugwright.loadBots) join one after another, each parked on a walled
// platform above the spawn and made invulnerable, and take the resource pack PackMerger offers
// them (accepted, then loaded) while they walk, look around and switch slots for 2 minutes
// (-Pplugwright.loadDuration=<seconds>). Every 20 s the console re-merges the packs (`pm merge`)
// and sends the result to everyone online (`pm apply @a`). The PlugwrightKit helper samples tick
// rate, tick times, heap and threads; the run fails on the kit's thresholds (at least 18 TPS,
// average tick under 50 ms, p95 under 100 ms, no disconnect, no bot death), on any server error
// naming PackMerger, and when a bot was never offered the pack or the server did not see the
// bots load it. Report: build/reports/plugwright/kit/<environment>/load.md.
// (The file is not called load.spec.ts: -PtestFiles matches by substring, and "load" would also
// pick hot-reload and reload-broken-config.)

test('25 bots join and take the pack while the packs are re-merged',
  { environments: ['local', 'folia', 'spigot'], timeoutMs: loadTimeoutMs('load') + 60_000 },
  async (ctx) => {
    const run = packLoad(ctx);
    run.start();
    try {
      await runLoad(run.ctx, {});
    } finally {
      await run.stop();
    }
    expectEveryBotGotThePack(run.tally);
  });
