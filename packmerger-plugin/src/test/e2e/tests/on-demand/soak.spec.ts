import { loadTimeoutMs, runSoak, test } from '@plugwright/runner';
import { expectEveryBotGotThePack, packLoad } from '../support/load.js';

// Soak run (plugwright test kit), run by ./gradlew :packmerger-plugin:e2eSoak: the load run's bots
// and re-merges (support/load.ts) for 30 minutes (-Pplugwright.soakDuration=<seconds>), sampled
// every 30 s after a full GC, ignoring the first minute. A run of 30 minutes or more with 20
// samples judges the heap trend after GC: a steady climb (above 100 MB/hour, R² 0.5 or more,
// above zero with 95% confidence) fails it as a likely leak, anything else is flat. A shorter run
// checks the thresholds (TPS, tick times, disconnects, bot deaths) and reports the trend as
// INCONCLUSIVE. Every 20 s PackMerger re-merges and re-sends the pack, so a leak per merge, per
// upload or per offer shows as growth.

test('the heap does not keep growing while bots take re-merged packs',
  { environments: ['local', 'folia', 'spigot'], timeoutMs: loadTimeoutMs('soak') + 60_000 },
  async (ctx) => {
    const run = packLoad(ctx);
    run.start();
    try {
      await runSoak(run.ctx, {});
    } finally {
      await run.stop();
    }
    expectEveryBotGotThePack(run.tally);
  });
