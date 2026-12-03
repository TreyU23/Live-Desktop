import assert from 'node:assert/strict';
import { chromium } from 'playwright';
import { mockDashboard } from './redesign-fixture.mjs';

const browser = await chromium.launch({
  ...(process.env.PLAYWRIGHT_EXECUTABLE_PATH ? { executablePath: process.env.PLAYWRIGHT_EXECUTABLE_PATH } : { channel: 'msedge' }),
  headless: true,
});
const page = await browser.newPage({ viewport: { width: 1440, height: 900 } });
let muted = false;
let trackAvailable = true;
let succeed = false;
let commands = 0;

try {
  await page.clock.install();
  await mockDashboard(page, { handle: async (route, url) => {
    if (url.pathname === '/api/integrations/media-session') {
      await route.fulfill({ json: {
        available: trackAvailable, ready: trackAvailable,
        title: trackAvailable ? 'Synthetic track' : 'Nothing playing', muted,
        elapsed: 0, duration: 0,
      } });
      return true;
    }
    if (url.pathname === '/api/integrations/media-session/mute') {
      assert.equal(route.request().method(), 'POST');
      commands++;
      if (succeed) muted = !muted;
      await route.fulfill({ json: { muted, actionSucceeded: succeed } });
      return true;
    }
    return false;
  } });
  await page.goto(process.env.BROWSER_TEST_BASE_URL || 'http://127.0.0.1:4174');
  const mute = page.getByRole('button', { name: /^(Mute Windows system audio|Toggle mute)$/ });
  await page.getByText('Synthetic track', { exact: true }).waitFor();

  await mute.click();
  await page.getByLabel('Notifications').getByText(/did not accept the command|could not change or confirm system audio mute/).waitFor();
  assert.equal(await mute.getAttribute('aria-pressed'), 'false', 'A rejected command must not flip the button');
  assert.equal(commands, 1);
  await page.getByText('Synthetic track', { exact: true }).waitFor();

  // An external keyboard/OS change comes in through the next ordinary poll, even without a media session.
  muted = true;
  trackAvailable = false;
  await page.clock.runFor(5100);
  await page.getByText('Nothing playing', { exact: true }).waitFor();
  await page.getByRole('button', { name: 'Mute Windows system audio', pressed: true }).waitFor();

  succeed = true;
  await mute.click();
  await page.getByRole('button', { name: 'Mute Windows system audio', pressed: false }).waitFor();
  assert.equal(commands, 2, 'Mute must work without a media session');

  muted = null;
  await page.clock.runFor(5100);
  await page.getByRole('button', { name: 'Mute Windows system audio', disabled: true }).waitFor();
  assert.equal(await mute.getAttribute('aria-pressed'), null, 'Unknown is not unmuted');
  console.log('PASS: system mute reflects command and poll results, independently of a media session');
} finally { await browser.close(); }
