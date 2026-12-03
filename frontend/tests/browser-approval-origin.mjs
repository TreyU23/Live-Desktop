import assert from 'node:assert/strict';
import { chromium } from 'playwright';
import { mockDashboard } from './redesign-fixture.mjs';

const browser = await chromium.launch({
  ...(process.env.PLAYWRIGHT_EXECUTABLE_PATH ? { executablePath: process.env.PLAYWRIGHT_EXECUTABLE_PATH } : { channel: 'msedge' }),
});
const url = process.env.BROWSER_TEST_BASE_URL || 'http://127.0.0.1:4174';
const userRequest = 'Remember that I prefer mint tea.';
const action = {
  id: 'mint-tea', kind: 'remember', status: 'pending',
  arguments: { content: 'Prefers mint tea', category: 'preference' },
  reason: 'save a preference',
  origin: { conversationId: 'conversation-a', userMessageId: 'message-a' },
  originatingMessage: userRequest,
};
let ready = false;
try {
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 } });
  const errors = [];
  page.on('pageerror', error => errors.push(error.message));
  await mockDashboard(page, { handle: async (route, requestUrl) => {
    if (requestUrl.pathname !== '/api/actions') return false;
    await route.fulfill({ json: ready ? [action] : [] });
    return true;
  } });
  await page.goto(url);
  const nav = page.getByRole('navigation', { name: 'Primary navigation' });
  await nav.getByRole('button', { name: 'Conversations' }).click();
  await page.getByRole('heading', { name: 'Conversations', exact: true }).waitFor();
  ready = true;
  await page.evaluate(() => document.dispatchEvent(new Event('visibilitychange')));
  const sheet = page.getByRole('dialog', { name: 'Allow Live Desktop to save a preference?' });
  await sheet.getByText(userRequest, { exact: true }).waitFor();
  assert.match(await sheet.innerText(), /You asked/);
  await page.keyboard.press('Escape');

  await nav.getByRole('button', { name: /^Approvals/ }).click();
  await page.getByText(`You asked: ${userRequest}`, { exact: true }).waitFor();
  action.originatingMessage = null;
  await page.evaluate(() => document.dispatchEvent(new Event('visibilitychange')));
  await page.getByText('Original message unavailable.', { exact: true }).waitFor();
  assert.deepEqual(errors, []);
  console.log('approval provenance: ok');
} finally {
  await browser.close();
}
