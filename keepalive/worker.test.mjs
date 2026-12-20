import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import worker from './worker.mjs';

test('one IST day sends exactly 270 health checks at four-minute intervals', async t => {
  const config = JSON.parse(readFileSync(new URL('./wrangler.json', import.meta.url)));
  const [minutes, hours, ...rest] = config.triggers.crons[0].split(' ');
  assert.deepEqual(rest, ['*', '*', '*']);
  const [start, end] = hours.split('-').map(Number);
  const sent = [];
  const logs = t.mock.method(console, 'log', () => {});
  const midnight = Date.parse('2026-12-20T00:00:00+05:30');
  let now = midnight;
  t.mock.method(Date, 'now', () => now);
  t.mock.method(globalThis, 'fetch', async (url, options) => {
    assert.equal(options.redirect, 'manual');
    assert.equal(url, 'https://new-health-hub.onrender.com/api/health');
    sent.push((now - midnight) / 60000);
    return Response.json({ status: 'OK' });
  });
  for (let i = 0; i < 1440; i++) {
    now = midnight + i * 60000;
    const utc = new Date(now);
    if (utc.getUTCHours() >= start && utc.getUTCHours() <= end &&
        minutes.split(',').map(Number).includes(utc.getUTCMinutes())) {
      await worker.scheduled({ scheduledTime: now, noRetry() {} });
    }
  }
  now = midnight + 86400000;
  await worker.scheduled({ scheduledTime: now - 240000, noRetry() {} });
  assert.deepEqual(sent, Array.from({ length: 270 }, (_, i) => 360 + i * 4));
  assert.equal(logs.mock.calls[0].arguments[0], '[06:00:00 IST] GET /api/health | HTTP 200 | OK | 0 ms');
});

test('failed responses are logged and fail the scheduled run', async t => {
  const now = Date.parse('2026-12-20T12:00:00+05:30');
  t.mock.method(Date, 'now', () => now);
  const errors = t.mock.method(console, 'error', () => {});
  t.mock.method(globalThis, 'fetch', async () => new Response(null, { status: 503 }));
  await assert.rejects(worker.scheduled({ scheduledTime: now, noRetry() {} }));
  assert.match(errors.mock.calls[0].arguments[0], /HTTP 503 .*FAILED/);
});

test('redirects report the original HTTP status without following them', async t => {
  const now = Date.parse('2026-12-20T12:56:38+05:30');
  t.mock.method(Date, 'now', () => now);
  const errors = t.mock.method(console, 'error', () => {});
  t.mock.method(globalThis, 'fetch', async (_, options) => {
    assert.equal(options.redirect, 'manual');
    return Response.redirect('https://example.org/', 302);
  });
  await assert.rejects(worker.scheduled({ scheduledTime: now, noRetry() {} }));
  assert.match(errors.mock.calls[0].arguments[0], /HTTP 302 .*FAILED/);
});
