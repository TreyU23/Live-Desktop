import assert from 'node:assert/strict';
import { chromium } from 'playwright';
import { mockDashboard } from './redesign-fixture.mjs';

const browser = await chromium.launch({
  ...(process.env.PLAYWRIGHT_EXECUTABLE_PATH
    ? { executablePath: process.env.PLAYWRIGHT_EXECUTABLE_PATH }
    : { channel: 'msedge' }),
  headless: true,
});
const page = await browser.newPage({ viewport: { width: 1440, height: 900 } });
const phone = '/api/integrations/phone-link';
const calendar = '/api/integrations/icloud-calendar';
const paths = [phone, calendar];
const started = new Set();
const fresh = [];
let holdPolls = false;
let entered;
const bothStarted = new Promise(resolve => { entered = resolve; });
let release;
const gate = new Promise(resolve => { release = resolve; });
try {
  await mockDashboard(page, { handle: async (route, url) => {
    if (!paths.includes(url.pathname)) return false;
    if (url.searchParams.has('refresh')) {
      fresh.push(url.pathname);
      const date = url.searchParams.get('date');
      await route.fulfill({ json: url.pathname === phone
        ? { installed: true, connected: true, deviceName: 'Refreshed synthetic phone', osName: 'iOS' }
        : { connected: true, status: 'connected', date, events: [
          { id: 'fresh', title: 'Refreshed work session', allDay: true },
        ] } });
      return true;
    } else if (holdPolls) {
      started.add(url.pathname);
      if (started.size === paths.length) entered();
      await gate;
    }
    return false;
  } });
  await page.goto(process.env.BROWSER_TEST_BASE_URL || 'http://127.0.0.1:4174');
  await page.getByText('Synthetic work session', { exact: true }).waitFor();
  await page.getByText('Synthetic phone', { exact: true }).first().waitFor();
  holdPolls = true;
  await page.evaluate(() => document.dispatchEvent(new Event('visibilitychange')));
  let timer;
  try {
    await Promise.race([bothStarted, new Promise((_, reject) => {
      timer = setTimeout(() => reject(new Error('Both ordinary polls must be pending')), 5000);
    })]);
  } finally { clearTimeout(timer); }

  await page.getByRole('button', { name: 'Refresh Phone Link information' }).click();
  await page.getByRole('button', { name: 'Refresh iCloud Calendar' }).click();
  assert.deepEqual(fresh, [], 'The manual read must wait for its pending poll');
  holdPolls = false;
  release();
  await page.getByText('Refreshed synthetic phone', { exact: true }).first().waitFor({ timeout: 8000 });
  await page.getByText('Refreshed work session', { exact: true }).waitFor({ timeout: 8000 });
  assert.deepEqual(fresh.sort(), paths.slice().sort(), 'Each manual action needs a cache-bypassing read');
  console.log('manual refresh after overlapping polls: ok');
} finally {
  release();
  await browser.close();
}
