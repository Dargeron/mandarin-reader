'use strict';
// Checks that need no Android: the page and the app agree on names, and nothing can inject markup.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');

const main = path.join(__dirname, '../app/src/main');
const asset = name => fs.readFileSync(path.join(main, 'assets', name), 'utf8');
const java = name => fs.readFileSync(path.join(main, 'java/com/dargeron/mandarinreader', name), 'utf8');
const { ENGINE_NOTES } = require('../app/src/main/assets/engines.js');

const engines = [...java('engine/Engines.java').matchAll(/new EngineSpec\((?:"([\w-]+)"|(\w+)),/g)]
  .map(([, id, constant]) => id || { CUSTOM: 'custom', DEVICE: 'device' }[constant]);

test('every engine is described, and only those', () => {
  assert.equal(engines.length, 10);
  assert.deepEqual(Object.keys(ENGINE_NOTES).sort(), [...engines].sort());
  for (const note of Object.values(ENGINE_NOTES)) {
    for (const field of ['cost', 'limits', 'quality', 'place', 'privacy']) assert.ok(note[field], field);
  }
});

test('the page calls only methods and links that the app has', () => {
  const bridge = java('Bridge.java');
  const cases = new Set([...bridge.matchAll(/case "([\w-]+)"/g)].map(match => match[1]));
  const calls = [...asset('app.js').matchAll(/\b(?:native|act|save)\('(\w+)'/g)].map(match => match[1]);
  assert.ok(calls.length > 20);
  for (const call of calls) assert.ok(cases.has(call), call);
  for (const { link, more } of Object.values(ENGINE_NOTES)) {
    for (const each of [link, more]) if (each) assert.ok(cases.has(each[0]), each[0]);
  }
});

test('the page takes text as text and loads nothing from outside', () => {
  for (const name of ['app.js', 'dom.js', 'reading.js']) {
    assert.doesNotMatch(asset(name), /innerHTML|insertAdjacentHTML|document\.write|\beval\b/);
  }
  assert.match(asset('index.html'), /default-src 'none'/);
  assert.doesNotMatch(asset('index.html') + asset('style.css'), /https?:/);
});

test('every icon that is used is drawn', () => {
  const drawn = new Set([...asset('dom.js').matchAll(/^  (\w+): '[Mm]/gm)].map(match => match[1]));
  for (const [, name] of (asset('app.js') + asset('dom.js')).matchAll(/\bicon\('(\w+)'\)/g)) assert.ok(drawn.has(name), name);
});
