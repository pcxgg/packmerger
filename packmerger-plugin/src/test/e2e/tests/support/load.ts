import { attach, expect, sleep, step } from '@plugwright/runner';
import type { TestContext } from '@plugwright/runner';

// Shared by the load and soak runs (tests/on-demand): what PackMerger's players do is join and
// take the resource pack, so every bot answers each pack offer as a vanilla client does
// (accepted, then loaded), while the console re-merges the packs and sends the result to every
// online player again, as an admin does after changing a pack. The bots' own loop is the kit's
// default one (walking, looking, slots); PackMerger has no player commands, only /pm for admins.

/** Re-merge every so often during a run, then send the merged pack to everyone online. */
const REMERGE_EVERY_MS = 20_000;

export interface PackTally {
  /** Pack offers each bot received, by bot name. */
  offers: Map<string, number>;
  /** Console re-merges (`pm merge` + `pm apply @a`) during the run. */
  remerges: number;
  /** The `successfully loaded the resource pack` lines in the server log during the run. */
  loaded: () => number;
}

/**
 * A context whose extra bots (the load run's) answer every resource pack offer, counted in the
 * returned tally, plus a console loop that re-merges and re-sends until `stop()`.
 */
export function packLoad(ctx: TestContext): { ctx: TestContext; tally: PackTally; start: () => void; stop: () => Promise<void> } {
  const offers = new Map<string, number>();
  const logStart = ctx.server.session.consoleLog.length;
  const tally: PackTally = {
    offers,
    remerges: 0,
    loaded: () => ctx.server.session.consoleLog.slice(logStart)
      .filter((line: string) => line.includes('successfully loaded the resource pack')).length,
  };
  const wrapped: TestContext = {
    ...ctx,
    createPlayer: async (options) => {
      const player = await ctx.createPlayer(options);
      offers.set(player.username, 0);
      player.bot._client.on('add_resource_pack', (data: any) => {
        offers.set(player.username, (offers.get(player.username) ?? 0) + 1);
        player.bot._client.write('resource_pack_receive', { uuid: data.uuid, result: 3 });
        player.bot._client.write('resource_pack_receive', { uuid: data.uuid, result: 0 });
      });
      return player;
    },
  };
  let running = false;
  let loop: Promise<void> = Promise.resolve();
  return {
    ctx: wrapped,
    tally,
    start: () => {
      running = true;
      loop = (async () => {
        while (running) {
          await sleep(REMERGE_EVERY_MS);
          if (!running) break;
          await step('re-merge and send the pack to everyone', async () => {
            const mark = ctx.server.session.consoleLog.length;
            await ctx.server.execute('pm merge');
            await expect(ctx.server).toHaveReceivedMessage('Pack uploaded successfully', { since: mark, timeout: 60_000 });
            await ctx.server.execute('pm apply @a');
            tally.remerges++;
          });
        }
      })();
    },
    stop: async () => {
      running = false;
      await loop;
    },
  };
}

/**
 * After the run: every bot was offered the pack, and the server saw the bots load it. The counts
 * go into the run's report.
 */
export function expectEveryBotGotThePack(tally: PackTally): void {
  const counts = [...tally.offers.values()];
  const summary = `${tally.offers.size} bots, ${tally.remerges} console re-merges and re-sends; offers per bot `
    + `${Math.min(...counts)} to ${Math.max(...counts)}; the server logged ${tally.loaded()} loaded packs.`;
  console.log(`[pack delivery] ${summary}`);
  attach('Pack delivery', summary);
  const never = [...tally.offers].filter(([, count]) => count === 0).map(([name]) => name);
  if (never.length > 0) {
    throw new Error(`${never.length} of ${tally.offers.size} bots were never offered the pack: ${never.join(', ')}`);
  }
  if (tally.remerges === 0) throw new Error('the run ended before the console re-merged once');
  // Each bot loads the pack it got at join and the one each re-send gave it; the last re-send
  // may still be in flight when the run ends, so it is not counted.
  const minimum = tally.offers.size * tally.remerges;
  if (tally.loaded() < minimum) {
    throw new Error(`the server logged ${tally.loaded()} loaded packs, expected at least ${minimum} `
      + `(${tally.offers.size} bots, ${tally.remerges} re-sends)`);
  }
}
