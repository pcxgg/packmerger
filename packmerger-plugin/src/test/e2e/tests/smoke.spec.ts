import { expect, test } from '@plugwright/runner';
import { createHash } from 'node:crypto';
import { existsSync, readFileSync, writeFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { fileURLToPath } from 'node:url';

// Smoke tests, run on every server PackMerger supports:
//   ./gradlew :packmerger-plugin:plugwrightTest          (Paper 26.3, with the full suite)
//   ./gradlew :packmerger-plugin:plugwrightTestFolia     (Folia 26.3)
//   ./gradlew :packmerger-plugin:plugwrightTestSpigot    (Spigot 26.3)
//   ./gradlew :packmerger-plugin:e2eMatrix               (Paper, Folia and Spigot 1.21.4 to 26.3)
// See packmerger-plugin/build.gradle. Whatever depends on the server reads server.platform and
// server.minecraftVersion (from the environment's config), never the environment's name.
// This file must not import support/pack.ts: that reads the 'local' run directory.

/** What PackMerger calls each platform (Platform.name()). */
const PLATFORMS: Record<string, string> = { paper: 'Paper', folia: 'Folia', spigot: 'Spigot' };

/** PackMerger's data folder and self-host port, from the environment's own run directory. */
function staged(server: any): { pluginDir: string; httpPort: number } {
  const env: string | undefined = server.session.info?.name;
  if (!env) throw new Error('the runner did not say which environment this is');
  const pluginDir = fileURLToPath(new URL(`../../generated/${env}/run/plugins/PackMerger/`, import.meta.url));
  const file = `${pluginDir}e2e-ports.json`;
  if (!existsSync(file)) throw new Error(`no staged ${file}`);
  const ports: { httpPort: number } = JSON.parse(readFileSync(file, 'utf8'));
  return { pluginDir, httpPort: ports.httpPort };
}

/** Whether the server has Paper's configuration-phase API (Paper and Folia 1.21.7 and newer). */
function hasConfigurationPhase(platform: string, version: string): boolean {
  if (platform === 'spigot') return false;
  const [major, minor, patch] = version.split('.').map((part) => Number(part));
  if (major !== 1) return true;
  return minor > 21 || (minor === 21 && (patch ?? 0) >= 7);
}

function packUrl(server: any): string {
  return `http://localhost:${staged(server).httpPort}/pack`;
}

/** minecraft-protocol from the runner's own dependencies (this package does not depend on it). */
function minecraftProtocol(): any {
  const runner = createRequire(import.meta.url).resolve('@plugwright/runner');
  return createRequire(runner)('minecraft-protocol');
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

test('smoke: plugin enables and publishes the first merge without errors', async ({ server }) => {
  const all = { since: 0, timeout: 60_000 };
  await expect(server).toHaveReceivedMessage('PackMerger enabled!', all);
  await expect(server).toHaveReceivedMessage(`Pack uploaded successfully: ${packUrl(server)}`, all);
  const log: string[] = server.session.consoleLog.slice(0);
  const firstUpload = log.findIndex((line) => line.includes('Pack uploaded successfully'));
  const startup = log.slice(0, firstUpload + 1);
  expect(startup.filter((line) => /Exception|NoSuchMethodError|NoClassDefFoundError/.test(line))).toEqual([]);
  expect(startup.filter((line) => /\[PackMerger\]/.test(line) && /\b(ERROR|SEVERE)\b/.test(line))).toEqual([]);
});

test('smoke: a joining player is offered the served pack and its status is tracked', async ({ player, server }) => {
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

test('smoke: /pm status answers on the console', async ({ server }) => {
  const reply = (await server.execute('pm status')).replace(/§[0-9a-fk-orx]/gi, '');
  expect(reply).toContain('PackMerger Status');
  expect(reply).toContain(`Pack URL: ${packUrl(server)}`);
});

/** Rewrites config.yml, reloads, and restores (and reloads) it when the test ends. */
async function withConfig(server: any, cleanup: (fn: () => Promise<void>) => void,
  edit: (original: string) => string): Promise<void> {
  const config = `${staged(server).pluginDir}config.yml`;
  const original = readFileSync(config, 'utf8');
  const reload = async () => {
    const mark = server.session.consoleLog.length;
    await server.execute('pm reload');
    await expect(server).toHaveReceivedMessage(`Pack uploaded successfully: ${packUrl(server)}`,
      { since: mark, timeout: 30_000 });
  };
  cleanup(async () => {
    writeFileSync(config, original);
    await reload();
  });
  const edited = edit(original);
  expect(edited).not.toBe(original);
  writeFileSync(config, edited);
  await reload();
}

test('smoke: configuration-phase delivery offers the pack before join where the server has the API',
  async ({ player, server, cleanup }) => {
    await withConfig(server, cleanup, (original) => original.replace(/^distribution:\n  enabled: true\n/m,
      'distribution:\n  enabled: true\n  configuration-phase:\n    enabled: true\n    timeout-seconds: 10\n'));

    const status = (await server.execute('pm status')).replace(/§[0-9a-fk-orx]/gi, '');
    const platform = server.platform;
    const version = server.minecraftVersion;
    if (!platform || !(platform in PLATFORMS) || !version) {
      throw new Error(`no platform or version known for this environment: ${platform} ${version}`);
    }
    if (!hasConfigurationPhase(platform, version)) {
      // Spigot, and Paper/Folia before 1.21.7: the join-time send stays in charge, and the notice
      // names the platform PackMerger detected, which must be the one the server runs.
      expect(status).toContain(`Delivery: at join (configuration phase unavailable on ${PLATFORMS[platform]} ${version})`);
      return;
    }
    expect(status).toContain('Delivery: configuration phase, join-time fallback');

    // A raw protocol client, so the offer can be answered while still configuring.
    const mc = minecraftProtocol();
    const { host, port } = server.session.env.connection();
    const client = mc.createClient({ host, port, username: 'CfgPhaseBot', auth: 'offline', version: player.bot.version });
    cleanup(async () => client.end());
    const offers: { state: string; url: string; hash: string }[] = [];
    client.on('add_resource_pack', (data: any) => {
      offers.push({ state: client.state, url: data.url, hash: data.hash });
      if (client.state === 'configuration') {
        client.write('resource_pack_receive', { uuid: data.uuid, result: 3 });
        client.write('resource_pack_receive', { uuid: data.uuid, result: 0 });
      }
    });
    await new Promise<void>((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error('CfgPhaseBot did not reach the play state')), 30_000);
      client.once('login', () => { clearTimeout(timer); resolve(); });
      client.once('error', (e: Error) => { clearTimeout(timer); reject(e); });
      client.once('end', (reason: string) => { clearTimeout(timer); reject(new Error(`disconnected: ${reason}`)); });
    });
    expect(offers.length).toBe(1);
    expect(offers[0].state).toBe('configuration');
    expect(offers[0].url).toBe(packUrl(server));
    const bytes = Buffer.from(await (await fetch(packUrl(server))).arrayBuffer());
    expect(offers[0].hash).toBe(createHash('sha1').update(bytes).digest('hex'));
    // The fixture's join delay is 60 ticks: no second offer after join for a pack already loaded.
    await new Promise((resolve) => setTimeout(resolve, 6_000));
    expect(offers.length).toBe(1);
  });

test('smoke: /pm apply @a sends the pack again to online players', async ({ player, server }) => {
  const join = await nextOffer(player.bot);
  player.bot._client.write('resource_pack_receive', { uuid: join.uuid, result: 3 });
  player.bot._client.write('resource_pack_receive', { uuid: join.uuid, result: 0 });
  const again = nextOffer(player.bot);
  await server.execute('pm apply @a');
  const offer = await again;
  expect(offer.url).toBe(packUrl(server));
  expect(offer.hash).toBe(join.hash);
});

test('smoke: /pm tab-completes subcommands and player names for an operator', async ({ player }) => {
  await player.makeOp();
  const names = (matches: any[]) => matches.map((m) => (typeof m === 'string' ? m : m.match));
  const subcommands = names(await player.bot.tabComplete('/pm '));
  expect(subcommands).toContain('status');
  expect(subcommands).toContain('apply');
  expect(names(await player.bot.tabComplete('/pm apply '))).toContain(player.username);
});

test('smoke: a required pack carries the prompt and declining it kicks with enforce-required',
  async ({ server, createPlayer, cleanup }) => {
    await withConfig(server, cleanup, (original) => original
      .replace('  required: false', '  required: true')
      .replace(/^  prompt-message: (""|'')$/m, '  prompt-message: "<gold>Smoke prompt</gold>"')
      .replace('  enforce-required:\n    enabled: false', '  enforce-required:\n    enabled: true'));
    const decliner = await createPlayer();
    const offer = await new Promise<any>((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error('no resource pack offer')), 15_000);
      decliner.bot._client.once('add_resource_pack', (data: any) => { clearTimeout(timer); resolve(data); });
    });
    expect(offer.forced).toBe(true);
    expect(JSON.stringify(offer.promptMessage)).toContain('Smoke prompt');
    const kicked = new Promise<string>((resolve) =>
      decliner.bot.once('kicked', (reason: unknown) => resolve(JSON.stringify(reason))));
    decliner.bot._client.write('resource_pack_receive', { uuid: offer.uuid, result: 1 });
    await expect(server).toHaveReceivedMessage(
      `Kicking ${decliner.username}: declined the required resource pack (distribution.enforce-required)`);
    expect(await kicked).toContain('This server requires its resource pack');
  });
