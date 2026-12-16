const assert = require('node:assert/strict');
const { readFileSync } = require('node:fs');
const { join } = require('node:path');
const test = require('node:test');
const { runInNewContext } = require('node:vm');

const apiSource = readFileSync(join(__dirname, '../../main/resources/static/js/api.js'), 'utf8');

test('authenticated password updates send the session token and public sign-in omits it', async () => {
  const requests = [];
  const storage = new Map([['token', 'example-token']]);
  const window = {};
  runInNewContext(apiSource, {
    window,
    FormData: class {},
    localStorage: {
      getItem: key => storage.get(key) ?? null,
      setItem: (key, value) => storage.set(key, value)
    },
    fetch: async (url, options) => {
      requests.push({ url, ...options });
      return { ok: true, status: 200, json: async () => ({ success: true }) };
    }
  });

  await window.api.changePassword('old-example', 'new-example');
  await window.api.login('example-user', 'example-password');

  const [passwordUpdate, signIn] = requests;
  assert.equal(passwordUpdate.url, '/api/auth/change-password');
  assert.equal(passwordUpdate.method, 'POST');
  assert.equal(passwordUpdate.headers.Authorization, 'Bearer example-token');
  assert.deepEqual(JSON.parse(passwordUpdate.body), {
    currentPassword: 'old-example',
    newPassword: 'new-example'
  });
  assert.equal(signIn.url, '/api/auth/login');
  assert.equal(signIn.headers.Authorization, undefined);
});
