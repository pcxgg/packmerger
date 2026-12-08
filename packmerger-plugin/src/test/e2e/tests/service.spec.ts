import { createServer, type IncomingMessage } from 'node:http';
import { existsSync, readFileSync } from 'node:fs';
import { expect, test } from '@plugwright/runner';
import { PLUGIN_DIR, SERVICE_PORT } from './support/pack.js';

// The PCX service client against a stand-in for api.pcx.sh on 127.0.0.1:SERVICE_PORT, where the
// server's -Dpackmerger.service.url points (packmerger-plugin/build.gradle). Nothing listens there
// outside this spec, so the start-up check of this server found the service unreachable, as a
// server without internet would: /pm changelog then asks again.

const RECORD = {
  name: 'PackMerger',
  latest: '9.9.9',
  latest_url: 'https://example.org/packmerger/9.9.9',
  latest_notes: 'Stand-in release.',
  announcements: [],
  compatibility: { minecraft: {} },
  unsafe_versions: [],
  changelog: [{ version: '9.9.9', date: '2026-12-07', notes: ['Stand-in release.'] }],
};

interface Seen { method: string; path: string; userAgent: string; body: string; headers: string[] }

function read(req: IncomingMessage): Promise<string> {
  return new Promise((resolve) => {
    const chunks: Buffer[] = [];
    req.on('data', (chunk: Buffer) => chunks.push(chunk));
    req.on('end', () => resolve(Buffer.concat(chunks).toString('utf8')));
  });
}

test('/pm changelog and /pm report go to the PCX service, and only what the admin saw is sent',
  async ({ player, cleanup }) => {
    const seen: Seen[] = [];
    const stub = createServer(async (req, res) => {
      const body = await read(req);
      seen.push({
        method: req.method ?? '', path: req.url ?? '', userAgent: String(req.headers['user-agent'] ?? ''), body,
        headers: Object.keys(req.headers).sort(),
      });
      if (req.method === 'GET' && req.url === '/v1/plugins/packmerger') {
        res.writeHead(200, { 'content-type': 'application/json', etag: '"e2e"' }).end(JSON.stringify(RECORD));
      } else if (req.method === 'POST' && req.url === '/v1/reports') {
        res.writeHead(201, { 'content-type': 'application/json' })
          .end(JSON.stringify({ id: 'e2e', url: 'https://paste.pcx.sh/e2e', expires: '2027-01-06T00:00:00Z' }));
      } else {
        res.writeHead(404, { 'content-type': 'application/json' }).end('{"error":{"code":"not_found"}}');
      }
    });
    await new Promise<void>((resolve) => stub.listen(SERVICE_PORT, '127.0.0.1', resolve));
    cleanup(() => new Promise<void>((resolve) => stub.close(() => resolve())));
    await player.makeOp();

    let since = player.getMessageBufferIndex();
    player.chat('/pm changelog');
    await expect(player).toHaveReceivedMessage(/PackMerger releases \(this server runs [0-9.]+\)/, { since });
    await expect(player).toHaveReceivedMessage(/9\.9\.9 2026-12-07/, { since });
    await expect(player).toHaveReceivedMessage(/- Stand-in release\./, { since });
    expect(seen.map((s) => `${s.method} ${s.path}`)).toEqual(['GET /v1/plugins/packmerger']);
    expect(seen[0].userAgent).toMatch(/^PackMerger\/[0-9]/);
    expect(seen[0].body).toBe('');

    since = player.getMessageBufferIndex();
    player.chat('/pm report seen in the e2e run');
    await expect(player).toHaveReceivedMessage(/Your notes: seen in the e2e run/, { since });
    await expect(player).toHaveReceivedMessage(/Run \/pm report confirm within 5 minutes/, { since });
    const previewFile = `${PLUGIN_DIR}report-preview.txt`;
    expect(existsSync(previewFile)).toBe(true);
    expect(seen.length).toBe(1);

    since = player.getMessageBufferIndex();
    player.chat('/pm report confirm');
    await expect(player).toHaveReceivedMessage(/Report sent: https:\/\/paste\.pcx\.sh\/e2e/, { since });
    const posted = seen.filter((s) => s.method === 'POST');
    expect(posted.length).toBe(1);
    const report = JSON.parse(posted[0].body);
    expect(Object.keys(report).sort()).toEqual(
      ['config', 'error', 'java_version', 'minecraft_version', 'notes', 'platform', 'plugin', 'plugin_version']);
    expect(report.plugin).toBe('packmerger');
    expect(report.notes).toBe('seen in the e2e run');
    expect(report.minecraft_version).toBe('26.3');
    // Every byte that went out was in the preview the admin could read first.
    const preview = readFileSync(previewFile, 'utf8');
    expect(preview).toContain(report.config);
    expect(preview).toContain(report.error);
    expect(report.config).not.toContain('127.0.0.1');

    since = player.getMessageBufferIndex();
    player.chat('/pm report confirm');
    await expect(player).toHaveReceivedMessage(/No report is waiting/, { since });
    expect(seen.filter((s) => s.method === 'POST').length).toBe(1);
  });
