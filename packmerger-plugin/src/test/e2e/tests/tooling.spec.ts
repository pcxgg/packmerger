import { expect, test } from '@plugwright/runner';
import { createHash } from 'node:crypto';
import { existsSync, mkdirSync, readFileSync, renameSync, rmSync, writeFileSync } from 'node:fs';
import {
  consoleCommand, downloadPack, entryText, nextResourcePackOffer, PACK_URL, PLUGIN_DIR, readZip, RUN_DIR,
  serverLogMark,
} from './support/pack.js';

// /pm lint, /pm diff, /pm preview, output optimisation and per-client-version variants
// on a real Paper server. The bots are protocol-level clients: nothing here shows what a
// vanilla client renders.

const CONFIG = `${PLUGIN_DIR}config.yml`;

/** Reloads and waits until the pack is published again. */
async function reload(server: any): Promise<void> {
  const mark = serverLogMark(server);
  await server.execute('pm reload');
  await expect(server).toHaveReceivedMessage(`Pack uploaded successfully: ${PACK_URL}`, { since: mark, timeout: 30_000 });
}

/** Rewrites config.yml and reloads; the returned function restores it (and reloads). */
async function editConfig(server: any, edit: (original: string) => string): Promise<() => Promise<void>> {
  const original = readFileSync(CONFIG, 'utf8');
  const edited = edit(original);
  expect(edited).not.toBe(original);
  writeFileSync(CONFIG, edited);
  await reload(server);
  return async () => {
    writeFileSync(CONFIG, original);
    await reload(server);
  };
}

/** Adds a pack to packs/ in one rename, so a watcher never sees it half-written. */
function addPack(name: string, files: Record<string, string>): string {
  const target = `${PLUGIN_DIR}packs/${name}`;
  const staging = `${RUN_DIR}e2e-staging/${name}`;
  rmSync(staging, { recursive: true, force: true });
  const all: Record<string, string> = {
    'pack.mcmeta': JSON.stringify({ pack: { description: name, min_format: 84, max_format: 97 } }),
    ...files,
  };
  for (const [path, content] of Object.entries(all)) {
    const file = `${staging}/${path}`;
    mkdirSync(file.substring(0, file.lastIndexOf('/')), { recursive: true });
    writeFileSync(file, content);
  }
  renameSync(staging, target);
  return target;
}

function sha1(bytes: Buffer): string {
  return createHash('sha1').update(bytes).digest('hex');
}

test('/pm lint summarises the merged pack and writes the full report', async ({ player }) => {
  await player.makeOp();
  const report = `${PLUGIN_DIR}output/lint-report.txt`;
  rmSync(report, { force: true });
  player.chat('/pm lint');
  await expect(player).toHaveReceivedMessage('Linting the merged pack...');
  await expect(player).toHaveReceivedMessage(/^Lint: \d+ finding\(s\) \(.*\); vanilla asset index off/, { timeout: 20_000 });
  expect(existsSync(report)).toBe(true);
});

test('/pm diff lists what a new pack added against the previous published pack', async ({ player, server, cleanup }) => {
  await player.makeOp();
  const original = (await downloadPack()).sha1;
  const added = addPack('diff-pack', { 'assets/pmtest/diff_added.txt': 'added by diff-pack' });
  cleanup(async () => {
    rmSync(added, { recursive: true, force: true });
    await expect.poll(async () => (await downloadPack()).sha1, { timeout: 20_000 }).toBe(original);
  });
  await expect.poll(async () => (await downloadPack()).sha1 !== original, { timeout: 20_000 }).toBe(true);
  // The new pack is published (and its manifest recorded) once the URL serves it.
  await expect(server).toHaveReceivedMessage(`Pack uploaded successfully: ${PACK_URL}`, { timeout: 10_000 });

  player.chat('/pm diff');
  await expect(player).toHaveReceivedMessage(
    new RegExp(`^Diff of the live pack against ${original.substring(0, 8)}, published .*: 1 added, 0 removed`),
    { timeout: 20_000 });
  await expect(player).toHaveReceivedMessage(/^\+ assets\/pmtest\/diff_added\.txt \(/);
  const text = readFileSync(`${PLUGIN_DIR}output/last-diff-report.txt`, 'utf8');
  expect(text).toContain('+ assets/pmtest/diff_added.txt');
});

test('/pm preview sends the candidate to one player only, leaves the published pack alone, and confirm publishes it',
  async ({ player: admin, server, createPlayer, cleanup }) => {
    // Both bots first get their join-time offer, so a later offer can only be the preview.
    const adminJoined = nextResourcePackOffer(admin.bot, 20_000);
    await admin.makeOp();
    // Hot reload off, so adding a pack does not publish it by itself.
    const restore = await editConfig(server, (c) => c.replace('  hot-reload:\n    enabled: true', '  hot-reload:\n    enabled: false'));
    let added = '';
    cleanup(async () => {
      if (added) rmSync(added, { recursive: true, force: true });
      await restore();
    });
    const published = (await downloadPack()).sha1;
    added = addPack('preview-pack', { 'assets/pmtest/preview.txt': 'only in the preview' });

    const target = await createPlayer();
    expect((await nextResourcePackOffer(target.bot, 20_000)).hash).toBe(published);
    expect((await adminJoined).hash).toBe(published);
    const offer = nextResourcePackOffer(target.bot, 30_000);
    const adminOffer = nextResourcePackOffer(admin.bot, 15_000).then(() => 'offered', () => 'not offered');
    admin.chat(`/pm preview ${target.username}`);
    await expect(admin).toHaveReceivedMessage(`Building a preview pack for ${target.username}...`);
    const candidate = await offer;
    expect(candidate.hash).not.toBe(published);
    await expect(admin).toHaveReceivedMessage(new RegExp(`^Preview [0-9a-f]+ sent to ${target.username}`), { timeout: 10_000 });

    // The candidate is served at its own URL; the published URL still serves the published pack.
    const res = await fetch(candidate.url);
    const candidateBytes = Buffer.from(await res.arrayBuffer());
    expect(sha1(candidateBytes)).toBe(candidate.hash);
    expect(readZip(candidateBytes).has('assets/pmtest/preview.txt')).toBe(true);
    expect((await downloadPack()).sha1).toBe(published);
    expect((await consoleCommand(server, 'pm status'))).toContain(published.substring(0, 8));
    expect(await adminOffer).toBe('not offered');

    const mark = serverLogMark(server);
    admin.chat('/pm preview confirm');
    await expect(admin).toHaveReceivedMessage(`Publishing preview ${candidate.hash.substring(0, 8)}...`);
    await expect(server).toHaveReceivedMessage(`Pack uploaded successfully: ${PACK_URL}`, { since: mark, timeout: 20_000 });
    await expect.poll(async () => (await downloadPack()).sha1, { timeout: 20_000 }).toBe(candidate.hash);
  });

test('output optimisation minifies JSON in the published pack and reports it', async ({ server, cleanup }) => {
  const mark = serverLogMark(server);
  const restore = await editConfig(server, (c) => c.replace('    minify-json: false', '    minify-json: true'));
  cleanup(restore);
  await expect(server).toHaveReceivedMessage('Output optimisation:', { since: mark, timeout: 10_000 });
  const pack = await downloadPack();
  const lang = entryText(pack, 'assets/minecraft/lang/en_us.json');
  expect(lang).not.toContain('\n');
  expect(JSON.parse(lang)['pmtest.base_only']).toBe('Base only');
});

test('a per-client-version variant is built for an older format and served next to the pack',
  async ({ player, server, cleanup }) => {
    const mark = serverLogMark(server);
    const restore = await editConfig(server, (c) => c.replace('  variants: {}',
      '  variants:\n    legacy:\n      protocols: "769"\n      pack-format: 46'));
    cleanup(restore);
    const pattern = /Variant legacy \(protocols 769-769, format 46\) uploaded: (\S+) \(SHA1: ([0-9a-f]{40})\)/;
    await expect(server).toHaveReceivedMessage(pattern, { since: mark, timeout: 10_000 });
    const line = server.session.consoleLog.slice(mark).find((l: string) => pattern.test(l))!;
    const [, url, variantSha] = line.match(pattern)!;
    expect(url.startsWith(`${PACK_URL}?variant=`)).toBe(true);

    const res = await fetch(url);
    const bytes = Buffer.from(await res.arrayBuffer());
    expect(sha1(bytes)).toBe(variantSha);
    const mcmeta = JSON.parse(readZip(bytes).get('pack.mcmeta')!.toString('utf8'));
    expect(mcmeta.pack.pack_format).toBe(46);
    expect(mcmeta.pack.min_format).toBeUndefined();
    expect(mcmeta.overlays).toBeUndefined();

    // This server has no ViaVersion, so the bot's protocol is unknown: it gets the main pack.
    const main = (await downloadPack()).sha1;
    const offer = nextResourcePackOffer(player.bot, 15_000);
    await consoleCommand(server, `pm apply ${player.username}`);
    expect((await offer).hash).toBe(main);
  });
