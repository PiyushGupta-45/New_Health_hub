// Cloudflare uses UTC. 06:00–24:00 IST is 00:30–18:30 UTC.
function inWindow(timestamp) {
  const date = new Date(timestamp);
  const minute = date.getUTCHours() * 60 + date.getUTCMinutes();
  return minute >= 30 && minute < 1110;
}

export default {
  async scheduled(event, env, ctx) {
    // Skip the partial hours and any delivery delayed past midnight IST.
    if (!inWindow(event.scheduledTime) || !inWindow(Date.now())) return;
    event.noRetry();
    const start = Date.now();
    const time = new Date(start).toLocaleTimeString('en-GB', { timeZone: 'Asia/Kolkata' });
    const request = `[${time} IST] GET /api/health`;
    let status = 'No response';
    try {
      const response = await fetch('https://new-health-hub.onrender.com/api/health', {
        redirect: 'manual',
        signal: AbortSignal.timeout(90000),
        cf: { cacheTtl: 0 },
      });
      status = `HTTP ${response.status}`;
      if (!response.ok || (await response.json()).status !== 'OK') {
        throw new Error('Health check failed');
      }
      console.log(`${request} | ${status} | OK | ${Date.now() - start} ms`);
    } catch (error) {
      console.error(`${request} | ${status} | FAILED | ${Date.now() - start} ms`, error.message);
      throw error;
    }
  },
};
