import { expect, test } from '@plugwright/runner';
import { createHash } from 'node:crypto';
import { existsSync, readFileSync, readdirSync } from 'node:fs';
import { fileURLToPath } from 'node:url';

// Smoke tests for the platforms outside the main 26.3 suite, each run on its own:
//   ./gradlew :packmerger-plugin:plugwrightTestPaper1214   (Paper 1.21.4, oldest supported line)
//   ./gradlew :packmerger-plugin:plugwrightTestFolia       (Folia 26.3)
//   ./gradlew :packmerger-plugin:plugwrightTestSpigot      (Spigot 26.3)
// See packmerger-plugin/build.gradle. In the 'local' environment these tests are skipped.
// This file must not import support/pack.ts: that reads the 'local' run directory.

const only = { environments: ['paper1214', 'folia', 'spigot'] };

/**
 * Self-host URL of the environment this run is against. The runner does not tell a spec
 * its environment's name, so find the run directory whose staged e2e-ports.json has the
 * server port the bots connect to.
 */
function packUrl(server: any): string {
  const serverPort: number = server.session.env.connection().port;
  const generated = fileURLToPath(new URL('../../generated/', import.meta.url));
  for (const env of readdirSync(generated)) {
    const file = `${generated}${env}/run/plugins/PackMerger/e2e-ports.json`;
    if (!existsSync(file)) continue;
    const ports: { httpPort: number; serverPort: number } = JSON.parse(readFileSync(file, 'utf8'));
    if (ports.serverPort === serverPort) return `http://localhost:${ports.httpPort}/pack`;
  }
  throw new Error(`no staged e2e-ports.json for server port ${serverPort}`);
}

function nextOffer(bot: any, timeoutMs = 15_000): Promise<{ uuid: string; url: string; hash: string }> {
  return new Promise((resolve, reject) => {
    const onPack = (data: any) => {
      clearTimeout(timer);
      resolve({ uuid: data.uuid, url: data.url, hash: data.hash });
    };
    const timer = setTimeout(() => {
      bot._client.removeListener('add_resource_pack', onPack);
      reject(new Error(`no resource pack offer within ${timeoutMs} ms`));
    }, timeoutMs);
    bot._client.once('add_resource_pack', onPack);
  });
}

test('smoke: plugin enables and publishes the first merge without errors', only, async ({ server }) => {
  const all = { since: 0, timeout: 60_000 };
  await expect(server).toHaveReceivedMessage('PackMerger enabled!', all);
  await expect(server).toHaveReceivedMessage(`Pack uploaded successfully: ${packUrl(server)}`, all);
  const log: string[] = server.session.consoleLog.slice(0);
  const firstUpload = log.findIndex((line) => line.includes('Pack uploaded successfully'));
  const startup = log.slice(0, firstUpload + 1);
  expect(startup.filter((line) => /Exception|NoSuchMethodError|NoClassDefFoundError/.test(line))).toEqual([]);
  expect(startup.filter((line) => /\[PackMerger\].*\[ERROR\]/.test(line))).toEqual([]);
});

test('smoke: a joining player is offered the served pack and its status is tracked', only, async ({ player, server }) => {
  const offer = await nextOffer(player.bot);
  expect(offer.url).toBe(packUrl(server));
  const res = await fetch(packUrl(server));
  const bytes = Buffer.from(await res.arrayBuffer());
  expect(offer.hash).toBe(createHash('sha1').update(bytes).digest('hex'));
  // accepted (3), then loaded (0), as a vanilla client answers.
  player.bot._client.write('resource_pack_receive', { uuid: offer.uuid, result: 3 });
  player.bot._client.write('resource_pack_receive', { uuid: offer.uuid, result: 0 });
  await expect(server).toHaveReceivedMessage(`${player.username} successfully loaded the resource pack`);
});

test('smoke: /pm status answers on the console', only, async ({ server }) => {
  const reply = (await server.execute('pm status')).replace(/§[0-9a-fk-orx]/gi, '');
  expect(reply).toContain('PackMerger Status');
  expect(reply).toContain(`Pack URL: ${packUrl(server)}`);
});
