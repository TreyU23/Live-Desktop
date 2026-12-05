// Run against a served build (BROWSER_TEST_BASE_URL defaults to http://127.0.0.1:4174).
import assert from 'node:assert/strict';
import { chromium } from 'playwright';
import { mockDashboard } from './redesign-fixture.mjs';

const browser = await chromium.launch({
  ...(process.env.PLAYWRIGHT_EXECUTABLE_PATH ? { executablePath: process.env.PLAYWRIGHT_EXECUTABLE_PATH } : { channel: 'msedge' }),
});
const url = process.env.BROWSER_TEST_BASE_URL || 'http://127.0.0.1:4174';
const errors = [];
try {
  const context = await browser.newContext({ viewport: { width: 1440, height: 900 } });
  const older = await context.newPage();
  const newer = await context.newPage();
  // Simulate a tab whose storage notification has not yet reached the UI.
  await older.addInitScript(() => {
    window.delayProfileEvents = true;
    window.addEventListener('storage', (event) => {
      if (window.delayProfileEvents && event.key === 'live-desktop.profiles') event.stopImmediatePropagation();
    }, true);
  });
  for (const tab of [older, newer]) {
    tab.on('pageerror', error => errors.push(error.message));
    await mockDashboard(tab);
    await tab.goto(url);
  }
  async function manage(tab, name) {
    await tab.getByRole('button', { name: `${name}, switch profile` }).click();
    await tab.getByRole('menuitem', { name: /Manage profiles/ }).click();
  }

  await manage(older, 'Local user');
  await manage(newer, 'Local user');
  await Promise.all([newer.waitForEvent('load'), newer.getByRole('button', { name: 'New profile' }).click()]);
  const newProfileButton = newer.getByRole('button', { name: 'Profile 2, switch profile' });
  await newProfileButton.waitFor();
  const originalDialog = older.getByRole('dialog');
  assert.equal(await originalDialog.getByText('Profile 2', { exact: true }).count(), 0, 'The old tab should still show its stale list');

  await originalDialog.getByRole('textbox', { name: 'Profile name' }).fill('Renamed');
  await originalDialog.getByRole('button', { name: 'Done' }).click();
  await older.getByRole('button', { name: 'Renamed, switch profile' }).waitFor();
  assert.deepEqual(await older.evaluate(() => JSON.parse(localStorage.getItem('live-desktop.profiles')).map(({ name }) => name)), ['Renamed', 'Profile 2']);

  // The rename reaches the other tab without selecting the renamed profile there.
  await newProfileButton.click();
  await newer.getByRole('menuitem', { name: /Renamed/ }).waitFor();
  assert.equal(await newProfileButton.count(), 1);
  assert.deepEqual(errors, []);
  console.log('profile sync: ok');
} finally { await browser.close(); }
