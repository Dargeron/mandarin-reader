const assert = require('node:assert/strict');
const test = require('node:test');
const fs = require('node:fs');
const vm = require('node:vm');
const Reader = require('../app/src/main/assets/reader.js');
const asset = name => fs.readFileSync(__dirname + '/../app/src/main/assets/' + name, 'utf8');

async function launch(store) {
  const node = id => ({
    id, value: '', dataset: {}, addEventListener(event, fn) { this[event] = fn; },
    querySelector() { return this; }, replaceChildren() {}, append() {}, focus() {}
  });
  const ui = Object.fromEntries([...asset('index.html').matchAll(/ id="([^"]+)"/g)]
    .map(([, id]) => [id, node(id)]));
  const context = {
    Reader, document: { querySelectorAll: () => Object.values(ui), createElement: node, createTextNode: node },
    MandarinAndroid: {
      manageKey(id, mode, action, value) {
        if (action === 'save') store.set(mode, value);
        if (action === 'forget') store.delete(mode);
        context.nativeReply(id, store.has(mode) ? 'saved' : 'empty');
      },
      annotateGemini(id, payload) {
        assert.equal(arguments.length, 2);
        assert.ok(store.has('gemini'));
        assert.ok(!payload.includes(store.get('gemini')));
        context.nativeReply(id, null, 'Simulated quota limit');
      }
    }
  };
  vm.runInNewContext(asset('app.js'), context);
  await new Promise(resolve => setImmediate(resolve));
  ui.mode.value = 'gemini';
  ui.parallel.value = '2';
  ui.source.value = '你好。';
  return ui;
}

test('online keys survive UI restart, stay separate and never refill the fields', async () => {
  const store = new Map();
  let ui = await launch(store);
  ui['gemini-key'].value = 'mock-google';
  await ui.convert.click();
  assert.equal(ui.status.textContent, 'Simulated quota limit');
  assert.equal(store.get('gemini'), 'mock-google');
  assert.equal(ui['gemini-key'].value, '');
  ui['luna-key'].value = 'mock-openai';
  await ui['luna-store'].click();
  ui = await launch(store);
  assert.equal(ui['gemini-key'].value, '');
  assert.equal(ui['luna-key'].value, '');
  assert.equal(ui['gemini-forget'].hidden, false);
  await ui.convert.click();
  assert.equal(ui.status.textContent, 'Simulated quota limit');
  ui['gemini-key'].value = 'replacement';
  await ui['gemini-store'].click();
  assert.equal(store.get('gemini'), 'replacement');
  await ui['gemini-forget'].click();
  assert.equal(store.has('gemini'), false);
  assert.equal(store.get('luna'), 'mock-openai');
  await ui.convert.click();
  assert.match(ui.status.textContent, /Enter your Google/);
});
