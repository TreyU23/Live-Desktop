// Thread loading, retry, and follow-up sends (issues #36 and #59). Run from the repo root against a served
// build (BROWSER_TEST_BASE_URL, default http://127.0.0.1:4174), like browser-redesign.mjs.
import assert from 'node:assert/strict';
import { chromium } from 'playwright';
import { mockDashboard } from './redesign-fixture.mjs';

const browser = await chromium.launch({ ...(process.env.PLAYWRIGHT_EXECUTABLE_PATH ? { executablePath: process.env.PLAYWRIGHT_EXECUTABLE_PATH } : { channel: 'msedge' }) });
const url = process.env.BROWSER_TEST_BASE_URL || 'http://127.0.0.1:4174';
const errors = [];

async function open(scenario, { draft, chats = [] } = {}) {
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 } });
  page.on('pageerror', error => errors.push(error.message));
  const threadReads = []; const badRequests = [];
  await mockDashboard(page, { handle: async (route, requestUrl) => {
    if (requestUrl.pathname === '/api/chat' && route.request().method() === 'POST') {
      chats.push(route.request().postDataJSON());
      await route.fulfill({ json: { conversationId: 'c1' } });
      return true;
    }
    if (/\/api\/conversations\/(undefined|null)$/.test(requestUrl.pathname)) badRequests.push(`${route.request().method()} ${requestUrl.pathname}`);
    if (requestUrl.pathname === '/api/conversations/c1' && route.request().method() === 'GET') {
      threadReads.push(requestUrl.pathname);
      return scenario(route, threadReads.length);
    }
    return false;
  } });
  await page.goto(url);
  await page.getByRole('navigation').getByText('Conversations', { exact: true }).first().click();
  if (draft) await page.getByRole('textbox', { name: 'Message input' }).fill(draft);
  await page.getByText('Synthetic conversation', { exact: true }).first().click();
  return { page, threadReads, badRequests };
}

try {
  // A held GET cannot turn an existing-thread follow-up into a request without a conversation ID.
  {
    let release;
    const gate = new Promise(resolve => { release = resolve; });
    const chats = [];
    const { page } = await open(async (_route, attempt) => {
      if (attempt === 1) await gate;
      return false;
    }, { draft: 'Follow-up with history', chats });
    try {
      await page.getByRole('heading', { name: 'Loading conversation', exact: true }).waitFor();
      assert.equal(await page.getByRole('button', { name: 'Send', exact: true }).isDisabled(), true);
      assert.deepEqual(chats, []);
    } finally {
      release();
    }
    await page.getByText('What is running on this PC?', { exact: true }).waitFor();
    const sent = page.waitForRequest(request => request.url().endsWith('/api/chat') && request.method() === 'POST');
    await page.getByRole('button', { name: 'Send', exact: true }).click();
    assert.deepEqual((await sent).postDataJSON(), { message: 'Follow-up with history', conversationId: 'c1' });
    await page.close();
  }
  // A failed read can be retried: the retry reloads the same thread, not the thread list.
  {
    const chats = [];
    const { page, threadReads, badRequests } = await open(async (route, attempt) => {
      if (attempt === 1) { await route.fulfill({ status: 500, json: { error: 'The thread could not be read.' } }); return true; }
      return false;
    }, { draft: 'Send after retry', chats });
    await page.getByRole('heading', { name: 'Conversation could not load', exact: true }).waitFor();
    assert.equal(await page.getByRole('button', { name: 'Send', exact: true }).isDisabled(), true);
    assert.deepEqual(chats, []);
    const refresh = page.getByRole('button', { name: 'Refresh conversation' });
    await refresh.waitFor();
    await refresh.click();
    await page.getByText('What is running on this PC?', { exact: true }).waitFor();
    await page.getByRole('button', { name: 'Delete conversation' }).waitFor();
    assert.equal(threadReads.length, 2, 'The retry did not reload the open thread');
    const sent = page.waitForRequest(request => request.url().endsWith('/api/chat') && request.method() === 'POST');
    await page.getByRole('button', { name: 'Send', exact: true }).click();
    assert.deepEqual((await sent).postDataJSON(), { message: 'Send after retry', conversationId: 'c1' });
    assert.deepEqual(badRequests, []);
    await page.close();
  }
  // An explicit New selection leaves a failed thread and is allowed to send without an ID.
  {
    const { page } = await open(async route => {
      await route.fulfill({ status: 500, json: { error: 'The thread could not be read.' } });
      return true;
    }, { draft: 'Start separately' });
    await page.getByRole('heading', { name: 'Conversation could not load', exact: true }).waitFor();
    await page.getByRole('button', { name: 'New conversation' }).click();
    await page.getByRole('heading', { name: 'New conversation', exact: true }).waitFor();
    const sent = page.waitForRequest(request => request.url().endsWith('/api/chat') && request.method() === 'POST');
    await page.getByRole('button', { name: 'Send', exact: true }).click();
    assert.deepEqual((await sent).postDataJSON(), { message: 'Start separately', conversationId: null });
    await page.close();
  }
  // A thread deleted elsewhere closes instead of becoming an empty, deletable thread.
  {
    const { page, badRequests } = await open(async route => { await route.fulfill({ status: 404, json: { error: 'Conversation not found.' } }); return true; });
    await page.getByLabel('Notifications').getByText('That conversation no longer exists.', { exact: true }).waitFor();
    assert.equal(await page.getByRole('button', { name: 'Refresh conversation' }).count(), 0, 'A refresh is still offered for a missing thread');
    assert.equal(await page.getByRole('button', { name: 'Delete conversation' }).count(), 0, 'A missing thread can still be deleted');
    assert.deepEqual(badRequests, []);
    await page.close();
  }
  assert.deepEqual(errors, []);
  console.log('conversation refresh: ok');
} finally { await browser.close(); }
