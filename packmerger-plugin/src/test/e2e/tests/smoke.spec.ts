import { expect, test } from '@plugwright/runner';
import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';

// Smoke test for the oldest supported server line (Paper 1.21.4), run on its own with
// ./gradlew :packmerger-plugin:plugwrightTestPaper1214 (see packmerger-plugin/build.gradle).
// The full suite runs on 26.3 in the 'local' environment, where these tests are skipped.
// This file must not import support/pack.ts: that reads the 'local' run directory.

const ENV = 'paper1214';
const only = { environments: [ENV] };

function ports(): { httpPort: number; serverPort: number } {
  const file = fileURLToPath(new URL(`../../generated/${ENV}/run/plugins/PackMerger/e2e-ports.json`, import.meta.url));
  return JSON.parse(readFileSync(file, 'utf8'));
}

function packUrl(): string {
  return `http://localhost:${ports().httpPort}/pack`;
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

test('1.21.4: plugin enables and publishes the first merge without errors', only, async ({ server }) => {
  const all = { since: 0, timeout: 60_000 };
  await expect(server).toHaveReceivedMessage('PackMerger enabled!', all);
  await expect(server).toHaveReceivedMessage(`Pack uploaded successfully: ${packUrl()}`, all);
  const log: string[] = server.session.consoleLog.slice(0);
  const firstUpload = log.findIndex((line) => line.includes('Pack uploaded successfully'));
  const startup = log.slice(0, firstUpload + 1);
  expect(startup.filter((line) => /Exception|NoSuchMethodError|NoClassDefFoundError/.test(line))).toEqual([]);
  expect(startup.filter((line) => /\[PackMerger\].*\[ERROR\]/.test(line))).toEqual([]);
});

test('1.21.4: a joining player is offered the served pack and its status is tracked', only, async ({ player, server }) => {
  const offer = await nextOffer(player.bot);
  expect(offer.url).toBe(packUrl());
  const res = await fetch(packUrl());
  const bytes = Buffer.from(await res.arrayBuffer());
  expect(offer.hash).toBe(createHash('sha1').update(bytes).digest('hex'));
  // accepted (3), then loaded (0), as a vanilla client answers.
  player.bot._client.write('resource_pack_receive', { uuid: offer.uuid, result: 3 });
  player.bot._client.write('resource_pack_receive', { uuid: offer.uuid, result: 0 });
  await expect(server).toHaveReceivedMessage(`${player.username} successfully loaded the resource pack`);
});

test('1.21.4: /pm status answers on the console', only, async ({ server }) => {
  const reply = (await server.execute('pm status')).replace(/§[0-9a-fk-orx]/gi, '');
  expect(reply).toContain('PackMerger Status');
  expect(reply).toContain(`Pack URL: ${packUrl()}`);
});
