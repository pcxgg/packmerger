import { expect, joinViaProxy, poll, proxyOf, sleep, step, test } from '@plugwright/runner';
import type { TestContext } from '@plugwright/runner';
import { createRequire } from 'node:module';
import { PROXY_PACK_ID } from '../support/proxy.js';

// Real proxies (plugwright test kit), run by ./gradlew :packmerger-plugin:plugwrightTestProxy: a
// Velocity 4.3.1 (proxyVelocity: Paper lobby, Folia survival, modern forwarding, on 26.3;
// proxyVelocity1214: the same on 1.21.4), a Velocity 3.4.0 (proxyVelocity3: Paper and Folia 1.21.4)
// and a BungeeCord (proxyBungee: Paper lobby, Spigot survival with -PspigotJar, else Paper, on
// 26.3; proxyBungee1214: the same on 1.21.4) in front of two backends, each proxy with PackMerger's
// proxy jar and both backends with PackMerger (see the proxy section of build.gradle). The lobby
// publishes its pack to the proxy (distribution.proxy-notify), both backends take the proxy's
// acknowledgement (distribution.proxy-handshake), all signed with one secret. The proxy offers the
// network pack itself on Velocity; on BungeeCord, which has no resource-pack API, it asks the
// backend to send it.
// What a real proxy cannot be made to do on demand (a forged or unsigned message, an offer for
// another player, a relay with nobody online) stays in tests/proxy.spec.ts, where the bot's own
// connection stands in for the proxy.
const PROXIES = {
  environments: ['proxyVelocity', 'proxyVelocity1214', 'proxyVelocity3', 'proxyBungee', 'proxyBungee1214'],
  timeoutMs: 180_000,
};

const strip = (text: string) => text.replace(/§[0-9a-fk-orx]/gi, '');
const escape = (text: string) => text.replace(/[.*+?^${}()|[\]\\/]/g, '\\$&');

type Ctx = TestContext;

/** Runs `pmproxy <args>` on the proxy console until its output matches; returns it. */
async function proxyCommand(ctx: Ctx, args: string, expected: RegExp): Promise<string> {
  const proxy = proxyOf(ctx);
  let last = '';
  return poll(async () => {
    last = strip(await proxy.execute(`pmproxy ${args}`, { quietMs: 500, timeoutMs: 5_000 }));
    return expected.test(last) ? last : undefined;
  }, { timeout: 60_000, interval: 1_000, message: () => `pmproxy ${args} never printed ${expected}; last output:\n${last}` });
}

/** A backend's published pack, from `pm status`. */
async function backendPack(ctx: Ctx, backend: string): Promise<{ url: string; sha1: string }> {
  const proxy = proxyOf(ctx);
  let last = '';
  return poll(async () => {
    last = strip(await proxy.backend(backend).execute('pm status'));
    const url = /Pack URL: (\S+)/.exec(last)?.[1];
    const sha1 = /SHA1: ([0-9a-f]{40})/.exec(last)?.[1];
    return url && sha1 && url.startsWith('http') ? { url, sha1 } : undefined;
  }, { timeout: 60_000, interval: 1_000, message: () => `${backend} published no pack; pm status said:\n${last}` });
}

interface Offer { state: string; uuid: string; url: string; hash: string }

/** minecraft-protocol from the runner's own dependencies (this package does not depend on it). */
function minecraftProtocol(): any {
  const runner = createRequire(import.meta.url).resolve('@plugwright/runner');
  return createRequire(runner)('minecraft-protocol');
}

/**
 * A raw protocol client through the proxy that records every resource pack offer from the moment
 * it connects (a mineflayer bot is handed over only once it has spawned, and the proxy may offer
 * the pack before that) and answers each as a vanilla client does: accepted, then loaded.
 */
async function rawJoin(ctx: Ctx, username: string)
  : Promise<{ offers: Offer[] }> {
  const mc = minecraftProtocol();
  const { host, port } = ctx.server.session.env.connection();
  const client = mc.createClient({ host, port, username, auth: 'offline', version: ctx.player.bot.version });
  ctx.cleanup(async () => client.end());
  const offers: Offer[] = [];
  client.on('add_resource_pack', (data: any) => {
    offers.push({ state: client.state, uuid: data.uuid, url: data.url, hash: data.hash });
    client.write('resource_pack_receive', { uuid: data.uuid, result: 3 });
    client.write('resource_pack_receive', { uuid: data.uuid, result: 0 });
  });
  await new Promise<void>((resolve, reject) => {
    const timer = setTimeout(() => reject(new Error(`${username} did not reach the play state`)), 30_000);
    client.once('login', () => { clearTimeout(timer); resolve(); });
    client.once('error', (e: Error) => { clearTimeout(timer); reject(e); });
    client.once('end', (reason: string) => { clearTimeout(timer); reject(new Error(`disconnected: ${reason}`)); });
  });
  return { offers };
}

test('the proxy and both backends run PackMerger with the shared secret', PROXIES, async (ctx) => {
  const proxy = proxyOf(ctx);
  const status = await proxyCommand(ctx, 'status', /PackMerger proxy \S+ \(message protocol v3\)/);
  await expect(status).toContain('Mode: network (accept-from lobby)');
  await expect(status).toContain('Secret: set (messages signed, handshake acknowledgements sent)');
  for (const backend of proxy.backends) {
    const pack = await backendPack(ctx, backend);
    await expect(pack.url).toMatch(/^http:\/\/localhost:\d+\/pack$/);
    const info = strip(await proxy.backend(backend).execute('pm status'));
    await expect(info).toContain('handshake on');
  }
});

test('a player joining through the proxy gets the lobby\'s pack from the proxy, once per session',
  PROXIES, async (ctx) => {
    const proxy = proxyOf(ctx);
    const [lobby, survival] = proxy.backends;
    const lobbyPack = await backendPack(ctx, lobby);

    await step('the lobby relays its pack to the proxy through a player', async () => {
      // The test's own bot is on the lobby: the lobby relays its pack through it.
      await proxy.expectOn(ctx.player, lobby);
      const status = await proxyCommand(ctx, 'status',
        new RegExp(`Network pack: ${escape(lobbyPack.url)} \\(${lobbyPack.sha1}, from lobby`));
      await expect(status).toContain(`Backend lobby: ${lobbyPack.url}`);
    });

    const name = `pm_${Math.random().toString(36).slice(2, 8)}`;
    const { offers } = await rawJoin(ctx, name);
    await proxy.expectOn(name, lobby);

    await step('the joining player is offered the network pack under the network pack id', async () => {
      await poll(async () => (offers.length > 0 ? true : undefined),
        { timeout: 30_000, interval: 250, message: () => `${name} was never offered a pack` });
      await expect(offers[0].uuid).toBe(PROXY_PACK_ID);
      await expect(offers[0].hash).toBe(lobbyPack.sha1);
      await expect(offers[0].url).toBe(lobbyPack.url);
      if (proxy.type === 'bungeecord') {
        // BungeeCord has no resource-pack API: it asks the lobby, which sends the pack and sees
        // the player load it. (On Velocity the proxy sends it, and the answer goes to the proxy.)
        await expect(ctx.server).toHaveReceivedMessage(`[proxy] sending the proxy's pack to ${name}`, { since: 0, timeout: 20_000 });
        await expect(ctx.server).toHaveReceivedMessage(`${name} successfully loaded the resource pack`,
          { since: 0, timeout: 20_000 });
      }
    });

    await step('the lobby does not send its own copy, and a server switch offers nothing new', async () => {
      // The proxy acknowledged the pack to the lobby (proxy handshake), which therefore skips its
      // own send; wait past the handshake's 60 ticks.
      await sleep(6_000);
      await expect(offers.length).toBe(1);
      await proxy.execute(`send ${name} ${survival}`);
      await proxy.expectOn(name, survival, 20_000);
      // The survival server also takes the proxy's acknowledgement and stays quiet.
      await sleep(6_000);
      await expect(offers.length).toBe(1);
    });
  });

test('pmproxy reload re-reads config.properties and keeps the published pack', PROXIES, async (ctx) => {
  const proxy = proxyOf(ctx);
  const lobbyPack = await backendPack(ctx, proxy.backends[0]);
  // A bot publishes the lobby's pack if no earlier test did (the relay needs a player online).
  await joinViaProxy(ctx);
  await proxyCommand(ctx, 'status', new RegExp(`Network pack: \\S+ \\(${lobbyPack.sha1}, from lobby`));
  const reload = await proxyCommand(ctx, 'reload', /Reloaded config\.properties\./);
  await expect(reload).not.toContain('Warning');
  await proxyCommand(ctx, 'status', new RegExp(`Network pack: \\S+ \\(${lobbyPack.sha1}, from lobby`));
});
