import { existsSync, readFileSync, writeFileSync } from 'node:fs';
import { expect, test } from '@plugwright/runner';
import { PACK_URL, PLUGIN_DIR, nextResourcePackOffer, serverLogMark } from './support/pack.js';

// Named to run after distribution.spec, whose first test needs a server where no pack is published yet.
const CONFIG = `${PLUGIN_DIR}config.yml`;
const LAST_GOOD = `${PLUGIN_DIR}config.last-good.yml`;

test('a config.yml that is not valid YAML keeps the settings in use and is never overwritten', async ({ player, server, createPlayer, cleanup }) => {
  const original = readFileSync(CONFIG, 'utf8');
  cleanup(async () => {
    writeFileSync(CONFIG, original);
    const mark = serverLogMark(server);
    player.chat('/pm reload');
    await expect(server).toHaveReceivedMessage(`Pack uploaded successfully: ${PACK_URL}`, { since: mark, timeout: 20_000 });
  });
  await player.makeOp();
  expect(existsSync(LAST_GOOD)).toBe(true);
  const lastGood = readFileSync(LAST_GOOD, 'utf8');

  const broken = original + '\nbroken-by-e2e: [unclosed\n';
  writeFileSync(CONFIG, broken);
  let since = player.getMessageBufferIndex();
  const mark = serverLogMark(server);
  player.chat('/pm reload');
  await expect(player).toHaveReceivedMessage(
    /Reload failed: config\.yml is not valid YAML \(.* at line \d+, column \d+\)\. The settings in use are unchanged; fix the file and run \/pm reload\./,
    { since, timeout: 10_000 });
  await expect(server).toHaveReceivedMessage('Reload failed: config.yml is not valid YAML (', { since: mark });
  expect(readFileSync(CONFIG, 'utf8')).toBe(broken);
  expect(readFileSync(LAST_GOOD, 'utf8')).toBe(lastGood);

  // A command that saves a setting refuses instead of writing over the file.
  since = player.getMessageBufferIndex();
  player.chat('/pm verbose off');
  await expect(player).toHaveReceivedMessage(/config\.yml is not valid YAML \(.*\), so it was not changed\./, { since });
  expect(readFileSync(CONFIG, 'utf8')).toBe(broken);

  // The settings in memory still apply: a joining player gets the published pack.
  const joining = await createPlayer();
  expect((await nextResourcePackOffer(joining.bot)).url).toBe(PACK_URL);
});
