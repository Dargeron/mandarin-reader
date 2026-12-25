'use strict';

const $ = id => document.getElementById(id);
const bridge = window.MandarinAndroid;

// Calls to the app

const waiting = new Map();
let sequence = 0;
window.nativeReply = (id, value, error, detail) => {
  const call = waiting.get(id);
  if (!call) return;
  waiting.delete(id);
  if (error) call.reject(Object.assign(new Error(error), { detail }));
  else call.resolve(value);
};

function native(method, data = {}) {
  return new Promise((resolve, reject) => {
    const id = String(++sequence);
    waiting.set(id, { resolve, reject });
    bridge.call(id, method, JSON.stringify(data));
  });
}

/** For taps: a failure is shown, never swallowed. */
function act(method, data) {
  return native(method, data).then(value => { update(); return value; }, error => { toast(error.message, true); throw error; }).catch(() => undefined);
}

// State. "app" is the app's; "ui" is what this screen remembers, saved with every change.

let app;
let ui = {
  tab: 'sub', selected: {}, open: false, engine: '', layers: { zh: true, py: true, gl: true, en: true }, size: 2,
  draft: { title: '', text: '' }, editing: false, theme: 'system'
};
let saveTimer;
/** False until the kept state has been read, so that a half-started page can never overwrite it. */
let started = false;

function remember(change) {
  Object.assign(ui, change);
  clearTimeout(saveTimer);
  saveTimer = setTimeout(saveUi, 300);
}

function saveUi() {
  clearTimeout(saveTimer);
  if (started) native('ui', { save: JSON.stringify(ui) }).catch(() => {});
}

let updating;
let again = false;
async function update() {
  if (updating) {
    again = true;
    return updating;
  }
  updating = native('state').then(state => { app = state; render(); }).finally(() => { updating = undefined; });
  await updating;
  if (again) {
    again = false;
    await update();
  }
}

window.nativeEvent = (name, text) => {
  if (!started) return;
  if (name === 'changed') update();
  else if (name === 'hidden') saveUi();
  else if (name === 'busy') toast(text + '…');
  else if (name === 'saved') toast(text);
  else if (name === 'error') toast(text, true);
  else if (name === 'folder') {
    update();
    if (text === 'start') begin();
  } else if (name === 'added') added(JSON.parse(text));
};
window.nativeTheme = name => { document.documentElement.dataset.theme = name; };
window.nativeBack = () => {
  if (!$('sheet').hidden) {
    closeSheet();
    return true;
  }
  if (document.querySelector('.pop')) {
    closePop();
    return true;
  }
  if (ui.open && narrow.matches) {
    showList();
    return true;
  }
  return false;
};

function added({ kind, first, count: number, problems }) {
  if (number) {
    remember({ tab: kind, selected: { ...ui.selected, [kind]: first }, open: kind === 'text' || ui.open && !narrow.matches });
    toast(number === 1 ? 'Added' : count(number, 'file') + ' added');
  } else {
    toast('');
  }
  update();
  if (problems.length) {
    sheet(problems.length === 1 ? 'One file was left out' : count(problems.length, 'file') + ' were left out',
      h('ul.problems', null, problems.map(problem => h('li', null, problem))));
  }
}

let toastTimer;
function toast(text, error = false) {
  clearTimeout(toastTimer);
  const node = $('toast');
  node.textContent = text;
  node.className = text ? error ? 'shown error' : 'shown' : '';
  if (text) toastTimer = setTimeout(() => { node.className = ''; }, error ? 7000 : 2600);
}

const narrow = matchMedia('(max-width: 759px)');
narrow.addEventListener('change', () => render());

// Drawing

const TABS = { sub: 'Subtitles', text: 'Books', engines: 'Engines' };
const engineOf = id => app.engines.find(engine => engine.id === id) || app.engines[app.engines.length - 1];
const chosen = () => engineOf(app.options.engine);
const itemsOf = kind => app.items.filter(item => item.kind === kind);
const selected = () => app.items.find(item => item.id === ui.selected[ui.tab] && item.kind === ui.tab);

function render() {
  if (!app) return;
  document.body.classList.toggle('open', ui.open);
  refresh($('tabs'), [ui.tab], () => Object.entries(TABS).map(([id, name]) =>
    h('button.tab', { 'aria-current': ui.tab === id ? 'page' : null, onclick: () => { remember({ tab: id, open: false, editing: false }); render(); } }, name)));
  if (ui.tab === 'engines') renderEngines();
  else renderItems();
  renderRun();
  renderPage();
}

function showList() {
  remember({ open: false });
  render();
}

function select(id) {
  if (ui.tab === 'engines') remember({ engine: id, open: true });
  else remember({ selected: { ...ui.selected, [ui.tab]: id }, open: true });
  render();
}

/** What to say about an item, and whether it needs a closer look. */
function describe(item) {
  if (item.error) return [item.error, 'warn'];
  const waitingNow = app.run.active;
  if (item.state === 'done') {
    if (item.missing) return [count(item.missing, 'line') + ' not translated', 'warn'];
    return [Object.keys(item.outputs).length && item.kind === 'sub' ? 'Saved' : 'Ready', 'ok'];
  }
  if (item.state === 'queued') {
    if (item.done) return [item.done.toLocaleString('en') + ' of ' + item.lines.toLocaleString('en'), 'working'];
    return [waitingNow ? 'Waiting' : count(item.lines, 'line'), ''];
  }
  return [item.lines ? count(item.lines, 'line') : 'Not converted', ''];
}

function renderItems() {
  const items = itemsOf(ui.tab);
  const current = selected()?.id;
  const adders = ui.tab === 'sub'
    ? [h('button.quiet', { onclick: () => act('addSubtitles') }, icon('file'), 'Add files'),
      h('button.quiet', { onclick: () => act('addFolder') }, icon('folder'), 'Add folder')]
    : [h('button.quiet', { onclick: () => act('addDocument') }, icon('file'), 'Import a file'),
      h('button.quiet', { onclick: pasteSheet }, icon('paste'), 'Paste text')];
  const list = $('list');
  const key = [ui.tab, current, ui.editing, items.map(item => [item.id, item.title, item.state, item.done, item.lines, item.missing, item.error, Object.keys(item.outputs).length]), app.run.active];
  const top = list.scrollTop;
  const drawn = refresh(list, key, () => items.length ? [
    h('div.adders', null, adders, h('button.quiet.end', {
      'aria-pressed': String(ui.editing), 'aria-label': ui.editing ? 'Finish arranging' : 'Arrange or remove',
      onclick: () => { remember({ editing: !ui.editing }); render(); }
    }, ui.editing ? 'Done' : icon('sort'))),
    h('ol.items', null, items.map((item, index) => itemRow(item, index, items, current)))
  ] : h('div.first', null, ui.tab === 'sub' ? [
    h('p.nothing', null, 'Add Mandarin subtitles as SRT, ASS or VTT. A whole season at once is fine.'),
    h('button.main', { onclick: () => act('addSubtitles') }, 'Add subtitles'),
    h('button.quiet', { onclick: () => act('addFolder') }, icon('folder'), 'Add everything in a folder')
  ] : [
    h('p.nothing', null, 'Read a text line by line, and save it as a study EPUB.'),
    h('button.main', { onclick: () => act('addDocument') }, 'Import TXT, EPUB or PDF'),
    h('button.quiet', { onclick: pasteSheet }, icon('paste'), 'Paste text'),
    h('button.quiet', { onclick: () => act('sample').then(id => id && select(id)) }, icon('file'), 'Try a sample')
  ]));
  if (!drawn) return;
  list.scrollTop = top;
}

function itemRow(item, index, items, current) {
  const [status, tone] = describe(item);
  const move = to => {
    const ids = items.map(each => each.id);
    ids.splice(to, 0, ids.splice(index, 1)[0]);
    act('order', { ids });
  };
  const part = item.lines ? item.done / item.lines : 0;
  const thread = h('span.thread', null, h('i'));
  thread.firstChild.style.width = part * 100 + '%';
  return h('li.item', { 'data-state': item.state },
    h('button.slip', { 'aria-current': item.id === current ? 'true' : null, onclick: () => select(item.id) },
      h('span.name', null, item.title),
      h('span.status' + (tone ? '.' + tone : ''), null, tone === 'ok' && icon('check'), tone === 'warn' && icon('alert'), status),
      item.state === 'queued' && item.done > 0 && thread),
    ui.editing && h('span.arrange', null,
      h('button', { 'aria-label': 'Move up ' + item.title, disabled: index === 0, onclick: () => move(index - 1) }, icon('up')),
      h('button', { 'aria-label': 'Move down ' + item.title, disabled: index === items.length - 1, onclick: () => move(index + 1) }, icon('down')),
      h('button', { 'aria-label': 'Remove ' + item.title, onclick: () => act('remove', { ids: [item.id] }) }, icon('close'))));
}

// The run

const OUTPUTS = [['pinyin', 'Pinyin'], ['gloss', 'Pinyin with word glosses'], ['english', 'English']];

function outputNames() {
  const names = OUTPUTS.filter(([id]) => app.options[id]).map(([id]) => ({ pinyin: 'Pinyin', gloss: 'glosses', english: 'English' })[id]);
  if (!names.length) return 'Nothing chosen';
  const text = names.length === 1 ? names[0] : names.slice(0, -1).join(', ') + ' and ' + names[names.length - 1];
  return text[0].toUpperCase() + text.slice(1);
}

function renderRun() {
  const bar = $('run');
  const run = app.run;
  const waitingItems = app.items.filter(item => item.state === 'queued');
  const fresh = itemsOf('sub').filter(item => item.state !== 'done');
  bar.hidden = ui.tab === 'engines' && !run.active || ui.tab === 'text' && !run.active && !waitingItems.length || ui.tab === 'sub' && !itemsOf('sub').length;
  if (bar.hidden) return;

  if (run.active) {
    // The files of this run, those that are finished too: the bar never goes back.
    const { lines, done } = run;
    const message = run.device === 'downloading' ? 'Downloading the on-device model'
      : run.phase === 'waiting' ? run.message + (run.until ? '. Continues ' + (/ at /.test(clock(run.until)) ? '' : 'at ') + clock(run.until) : '. Continues by itself')
        : run.message || (run.engine ? 'With ' + run.engine : 'Preparing');
    const left = itemsOf('sub').filter(item => item.state === 'new');
    refresh(bar, ['active', left.length], () => [
      h('div.total', null, h('strong.figure'), h('span.left')), h('span.thread.wide', null, h('i')), h('p.note'),
      left.length > 0 && h('button.link', { onclick: () => act('start', { ids: left.map(item => item.id) }) }, 'Translate the other ' + (left.length === 1 ? 'file' : left.length + ' files') + ' too'),
      h('button.main', { onclick: () => act('pause') }, 'Pause')]);
    bar.querySelector('.figure').textContent = done.toLocaleString('en') + ' of ' + lines.toLocaleString('en') + ' lines';
    bar.querySelector('.left').textContent = run.phase === 'working' && run.remaining > 0 ? duration(run.remaining) + ' left' : '';
    bar.querySelector('.thread i').style.width = (lines ? done / lines * 100 : 0) + '%';
    bar.querySelector('.note').textContent = message;
    return;
  }

  const paused = run.phase === 'paused' && run.message;
  const interrupted = waitingItems.length > 0;
  const lines = fresh.reduce((sum, item) => sum + item.lines - item.done, 0);
  const requests = fresh.reduce((sum, item) => sum + Math.ceil((item.lines - item.done) / chosen().batch), 0);
  const engine = chosen();
  refresh(bar, ['idle', app.options, app.folder, paused, run.until, interrupted, lines, requests, fresh.length, engine, ui.tab], () => [
    paused && h('div.paused', null, icon('alert'), h('p', null, run.message, run.until > Date.now() ? ' It is back ' + (/ at /.test(clock(run.until)) ? '' : 'at ') + clock(run.until) + '.' : ''),
      run.detail && h('button.link', { onclick: () => sheet('What the service said', h('pre.detail', null, run.detail)) }, 'Details')),
    h('dl.setup', null,
      setting('Engine', engine.name, optionsSheet), setting('Files', outputNames(), optionsSheet),
      setting('Folder', app.folder || 'Choose where they go', () => act('chooseFolder'))),
    fresh.length > 0 && !interrupted && !app.options.english && !app.options.checkGlosses && h('p.note', null, count(lines, 'line') + ', made on this device without an engine.'),
    fresh.length > 0 && !interrupted && needsEngine() && h('p.note', null, count(lines, 'line') + (engine.online ? ' in ' + count(requests, 'request')
      + (engine.perDay ? '. This engine allows about ' + engine.perDay + ' a day.' : '.') : '. Nothing leaves the tablet.')),
    interrupted ? h('button.main', { onclick: start }, 'Continue')
      : fresh.length ? h('button.main', { onclick: start }, (needsEngine() ? 'Translate ' : 'Make pinyin for ') + (fresh.length === 1 ? '1 file' : fresh.length + ' files')) : h('p.note', null, 'Every file is done.')
  ]);
}

function setting(name, value, change) {
  return h('button.setting', { onclick: change }, h('dt', null, name), h('dd', null, value), icon('next'));
}

const needsEngine = () => app.options.english || app.options.checkGlosses || ui.tab === 'text';

function canStart() {
  if (!chosen().problem || !needsEngine()) return true;
  toast(chosen().name + ': ' + chosen().problem.toLowerCase() + '.', true);
  remember({ tab: 'engines', engine: chosen().id, open: true });
  render();
  return false;
}

/** What the main button starts: whatever was queued, and on the subtitles screen every file that is not done. */
const toStart = () => app.items.filter(item => item.state === 'queued' || ui.tab === 'sub' && item.kind === 'sub' && item.state !== 'done');
const begin = () => act('start', { ids: toStart().map(item => item.id) });

function start() {
  if (!canStart()) return;
  const files = toStart().some(item => item.kind === 'sub');
  if (files && !OUTPUTS.some(([id]) => app.options[id])) optionsSheet();
  else if (files && !app.folder) act('chooseFolder', { start: true });
  else begin();
}

// Sheets

let sheetFocus;
function sheet(title, ...content) {
  sheetFocus = document.activeElement;
  const box = $('sheet');
  box.replaceChildren(h('div.box', { role: 'dialog', 'aria-modal': 'true', 'aria-label': title },
    h('header', null, h('h2', null, title), h('button.round', { 'aria-label': 'Close', onclick: closeSheet }, icon('close'))), content));
  box.hidden = false;
  box.onclick = event => { if (event.target === box) closeSheet(); };
  box.querySelector('button').focus();
}

function closeSheet() {
  $('sheet').hidden = true;
  $('sheet').replaceChildren();
  sheetFocus?.focus?.();
}
document.addEventListener('keydown', event => { if (event.key === 'Escape') window.nativeBack(); });

function choice(type, name, value, checked, label, hint, change) {
  return h('label.choice', null, h('input', { type, name, value, checked, onchange: change }), h('span', null, label, hint && h('small', null, hint)));
}

function optionsSheet() {
  const set = change => {
    app.options = { ...app.options, ...change };
    native('options', app.options).then(update, error => toast(error.message, true));
  };
  const ready = app.engines.filter(engine => !engine.problem);
  const terms = h('textarea', { rows: '3', placeholder: '李晓明 = Li Xiaoming', spellcheck: 'false', 'aria-label': 'Names and terms', onchange: event => set({ terms: event.target.value }) });
  terms.value = app.options.terms;
  sheet('For every file',
    h('fieldset', null, h('legend', null, 'Translate with'),
      ready.map(engine => choice('radio', 'engine', engine.id, engine.id === app.options.engine, engine.name,
        engine.until ? 'Used up until ' + clock(engine.until) : engine.free ? 'Free' : 'Paid', () => set({ engine: engine.id }))),
      h('button.link', { onclick: () => { closeSheet(); remember({ tab: 'engines', open: false }); render(); } }, 'Set up another engine')),
    h('fieldset', null, h('legend', null, 'If it reaches its limit'),
      choice('radio', 'fallback', 'online', app.options.fallback === 'online', 'Go on with my other free online engines', 'The style may change a little part of the way through.', () => set({ fallback: 'online' })),
      choice('radio', 'fallback', 'any', app.options.fallback === 'any', 'Go on with any engine, and with this device last', 'Always finishes, at lower quality.', () => set({ fallback: 'any' })),
      choice('radio', 'fallback', 'none', app.options.fallback === 'none', 'Pause until it is back', 'Every line comes from the same engine.', () => set({ fallback: 'none' }))),
    h('fieldset', null, h('legend', null, 'Write these SRT files'),
      OUTPUTS.map(([id, name]) => choice('checkbox', id, id, app.options[id], name, null, event => set({ [id]: event.target.checked })))),
    h('fieldset', null, h('legend', null, 'Pinyin and glosses'),
      choice('checkbox', 'check', '1', app.options.checkGlosses, 'Let the engine correct glosses in context', 'Runs after all the English is done and takes about three times as many requests in all. Without it, glosses come from the dictionary.', event => set({ checkGlosses: event.target.checked })),
      choice('checkbox', 'spoken', '1', app.options.spoken, 'Write 不 and 一 as they are spoken', 'bú shì and yí ge instead of the dictionary’s bù shì and yī ge.', event => { set({ spoken: event.target.checked }); reading?.redraw(); })),
    h('fieldset', null, h('legend', null, 'Names and terms'), h('p.hint', null, 'One to a line. They are written the same way in every file.'), terms));
}

function pasteSheet() {
  const title = h('input', { type: 'text', value: ui.draft.title, maxlength: '160', placeholder: 'Title', 'aria-label': 'Title' });
  const text = h('textarea', { rows: '12', lang: 'zh-Hans', spellcheck: 'false', placeholder: '在这里粘贴中文', 'aria-label': 'Chinese text' });
  text.value = ui.draft.text;
  const keep = () => remember({ draft: { title: title.value, text: text.value } });
  title.addEventListener('input', keep);
  text.addEventListener('input', keep);
  sheet('Paste text', title, text, h('div.actions', null, h('button.main', { onclick: () => {
    native('addText', { title: title.value, text: text.value }).then(id => {
      remember({ draft: { title: '', text: '' }, selected: { ...ui.selected, text: id }, open: true });
      closeSheet();
      update();
    }, error => toast(error.message, true));
  } }, 'Add')));
  text.focus();
}

// The page

let reading;
let pageOf;

function renderPage() {
  const page = $('page');
  if (ui.tab === 'engines') {
    closeReading();
    const engine = engineOf(ui.engine || app.options.engine);
    if (page.contains(document.activeElement) && document.activeElement.tagName === 'INPUT' && pageOf === 'engine ' + engine.id) return;
    pageOf = 'engine ' + engine.id;
    refresh(page, ['engine', engine, app.options.engine, app.run.device], () => enginePage(engine));
    return;
  }
  const item = selected();
  if (!item) {
    closeReading();
    pageOf = '';
    refresh(page, ['specimen', ui.tab], specimen);
    return;
  }
  if (item.kind === 'text' && !item.lines) {
    closeReading();
    if (pageOf === 'draft ' + item.id) return;
    pageOf = 'draft ' + item.id;
    page.dataset.key = pageOf;
    draftPage(item);
    return;
  }
  if (pageOf !== 'item ' + item.id + ' ' + item.lines) {
    closeReading();
    pageOf = 'item ' + item.id + ' ' + item.lines;
    page.dataset.key = pageOf;
    readingPage(item);
  }
  refresh(page.querySelector('.head'), [item.title, item.state, item.missing, item.error, item.outputs, item.engines, app.run.active, app.folder, ui.layers, ui.size], () => readingHead(item));
  if (reading.seen !== item.done) {
    reading.seen = item.done;
    reading.update();
  }
}

function closeReading() {
  reading?.close();
  reading = undefined;
  closePop();
}

const backButton = () => h('button.round.back', { 'aria-label': 'Back to the list', onclick: showList }, icon('back'));

function readingPage(item) {
  const page = $('page');
  const body = h('div.body');
  page.replaceChildren(h('header.head'), body);
  applyLook();
  reading = new Reading(body, (from, number) => native('rows', { id: item.id, from, count: number }).then(answer => answer.rows),
    at => native('readAt', { id: item.id, at }).catch(() => {}), showWord);
  reading.root.classList.toggle('timed', item.kind === 'sub');
  reading.seen = item.done;
  body.append(reading.root);
  reading.open(item.lines, item.readAt);
}

const LAYERS = [['py', 'Pinyin'], ['zh', 'Chinese'], ['gl', 'Glosses'], ['en', 'English']];

function madeBy(item) {
  const used = Object.entries(item.engines).sort((a, b) => b[1] - a[1]);
  if (!used.length) return '';
  if (used.length === 1) return used[0][0] === 'device' ? 'Translated by Google on this device' : 'Translated by ' + engineOf(used[0][0]).name;
  return 'Translated by ' + used.map(([id, lines]) => engineOf(id).name + ' (' + count(lines, 'line') + ')').join(' and ');
}

function readingHead(item) {
  const saved = Object.values(item.outputs);
  const actions = [];
  if (item.missing && !app.run.active) actions.push(h('button', { onclick: () => canStart() && act('again', { id: item.id }) }, 'Try the missing lines'));
  if (item.kind === 'sub' && item.done && item.state !== 'queued' && (!saved.length || item.error)) {
    actions.push(h('button', { onclick: () => app.folder ? act('saveSubtitles', { id: item.id }).then(() => toast('Saved to ' + app.folder)) : act('chooseFolder') }, icon('save'), app.folder ? 'Save the files' : 'Choose a folder'));
  }
  if (item.kind === 'text' && item.done) actions.push(h('button', { onclick: () => act('saveEpub', { id: item.id }) }, icon('save'), item.done < item.lines ? 'Save this part as EPUB' : 'Save as EPUB'));
  const note = item.error || (item.missing ? count(item.missing, 'line') + ' could not be translated and stay in Chinese.' : madeBy(item));
  return [
    h('div.title', null, backButton(), h('h1', null, item.title), h('button.round', { 'aria-label': 'More for this file', onclick: () => itemSheet(item) }, icon('more'))),
    h('div.look', { role: 'group', 'aria-label': 'Show' },
      LAYERS.map(([id, name]) => h('button.layer.for-' + id, { 'aria-pressed': String(ui.layers[id]), onclick: () => look({ layers: { ...ui.layers, [id]: !ui.layers[id] } }) }, name)),
      h('span.sizes', null,
        h('button', { 'aria-label': 'Smaller text', disabled: ui.size <= 0, onclick: () => look({ size: ui.size - 1 }) }, h('span.small', null, 'A')),
        h('button', { 'aria-label': 'Larger text', disabled: ui.size >= 5, onclick: () => look({ size: ui.size + 1 }) }, h('span.large', null, 'A')))),
    (note || actions.length > 0) && h('div.about' + (item.error || item.missing ? '.warn' : ''), null, note && h('p', null, note), actions)
  ];
}

function look(change) {
  if (change.layers && !Object.values(change.layers).some(Boolean)) return;
  remember(change);
  reading.hold(applyLook);
  render();
}

function applyLook() {
  const page = $('page');
  for (const [id] of LAYERS) page.classList.toggle('no-' + id, !ui.layers[id]);
  page.dataset.size = ui.size;
}

function itemSheet(item) {
  const name = h('input', { type: 'text', value: item.title, maxlength: '160', 'aria-label': 'Name', onchange: event => act('rename', { id: item.id, title: event.target.value }) });
  const idle = !app.run.active;
  sheet('This file', name,
    Object.keys(item.outputs).length > 0 && h('div', null, h('p.hint', null, 'Saved in ' + (app.folder || 'the folder you chose')), h('ul.saved', null, Object.values(item.outputs).map(file => h('li', null, file)))),
    h('div.actions.stack', null,
      item.kind === 'sub' && idle && app.folder && item.done > 0 && h('button', { onclick: () => { closeSheet(); act('saveSubtitles', { id: item.id }).then(() => toast('Saved to ' + app.folder)); } }, 'Write the files again'),
      item.kind === 'text' && h('label.choice', null, h('input', { type: 'checkbox', checked: app.original, onchange: event => act('original', { on: event.target.checked }) }), h('span', null, 'Include the Chinese in the EPUB')),
      item.kind === 'text' && idle && h('button', { onclick: () => { closeSheet(); act('reopen', { id: item.id }); } }, 'Change the sections or the text'),
      idle && item.done > 0 && h('button', { onclick: () => { closeSheet(); if (canStart()) act('again', { id: item.id, all: true }); } }, 'Translate again with ' + chosen().name),
      h('button.danger', { onclick: () => { closeSheet(); showList(); act('remove', { ids: [item.id] }); } }, 'Remove from the app')));
}

function closePop() {
  document.querySelector('.pop')?.remove();
  document.querySelector('.word.shown')?.classList.remove('shown');
}
document.addEventListener('click', event => { if (!event.target.closest('.word, .pop')) closePop(); });

/** The full entry for one word. */
function showWord(node, text, pinyin, gloss) {
  const same = node.classList.contains('shown');
  closePop();
  if (same) return;
  node.classList.add('shown');
  const pop = h('div.pop', { role: 'status' }, h('span.zh', { lang: 'zh-Hans' }, text), h('span.py', { lang: 'zh-Latn' }, pinyin),
    h('span.gl', null, gloss || 'A particle: it has no meaning of its own'));
  const body = $('page').querySelector('.body');
  body.append(pop);
  const box = node.getBoundingClientRect();
  const frame = body.getBoundingClientRect();
  const left = Math.min(Math.max(12, box.left - frame.left + box.width / 2 - pop.offsetWidth / 2), frame.width - pop.offsetWidth - 12);
  const above = box.top - frame.top > pop.offsetHeight + 16;
  pop.style.left = left + 'px';
  pop.style.top = body.scrollTop + (above ? box.top - frame.top - pop.offsetHeight - 6 : box.bottom - frame.top + 6) + 'px';
}

const SPECIMEN = {
  sub: [[['今天', 'jīntiān', 'today'], ['天气', 'tiānqì', 'weather'], ['很', 'hěn', 'very'], ['冷', 'lěng', 'cold'], ['。']], 'It’s very cold today.'],
  text: [[['我们', 'wǒmen', 'we'], ['回家', 'huíjiā', 'go home'], ['吃', 'chī', 'eat'], ['饺子', 'jiǎozi', 'dumplings'], ['吧', 'ba', ''], ['！']], 'Let’s go home and have dumplings!']
};

function specimen() {
  const [words, english] = SPECIMEN[ui.tab];
  const line = Reading.prototype.row.call({ tapped() {} }, { i: 0, t: words, e: english });
  applyLook();
  return [h('div.specimen', null, line,
    h('p', null, ui.tab === 'sub'
      ? 'Each line of your subtitles will look like this: pinyin above the Chinese, the meaning of each word below, and the English underneath. The pinyin is there as soon as you add a file.'
      : 'Each sentence will look like this. Tap a word for its full meaning. You can read here, or save the text as an EPUB for your e-reader.'))];
}

async function draftPage(item) {
  const page = $('page');
  page.replaceChildren(h('header.head', null, h('div.title', null, backButton(), h('h1', null, item.title))), h('div.body'));
  const body = page.querySelector('.body');
  const sections = await native('sections', { id: item.id });
  if (pageOf !== 'draft ' + item.id) return;
  const total = h('p.hint');
  const convert = h('button.main', { onclick: async () => {
    await commit();
    if (canStart()) act('start', { ids: [item.id] });
  } }, 'Translate this text');
  let edit = async () => {};
  const commit = () => edit();
  const sum = () => {
    const length = sections.filter(section => section.on).reduce((all, section) => all + section.length, 0);
    total.textContent = length.toLocaleString('en') + ' characters chosen, with ' + chosen().name;
    convert.disabled = !length;
  };
  const toggle = () => { sum(); native('saveSection', { id: item.id, on: sections.map(section => section.on) }).catch(error => toast(error.message, true)); };
  const open = async (index, holder) => {
    await commit();
    const area = h('textarea.editor', { rows: '14', lang: 'zh-Hans', spellcheck: 'false', 'aria-label': 'Text of ' + sections[index].title });
    area.value = await native('section', { id: item.id, n: index });
    let timer;
    let saved = area.value;
    edit = async () => {
      clearTimeout(timer);
      if (area.value === saved) return;
      saved = area.value;
      sections[index].length = saved.length;
      sum();
      await native('saveSection', { id: item.id, n: index, text: saved });
    };
    area.addEventListener('input', () => { clearTimeout(timer); timer = setTimeout(edit, 600); });
    body.querySelector('.editor')?.remove();
    holder.append(area);
  };
  if (sections.length === 1) {
    const holder = h('div');
    body.append(h('div.draft', null, holder, total, convert));
    await open(0, holder);
  } else {
    const boxes = [];
    const all = on => { sections.forEach((section, i) => { section.on = on; boxes[i].checked = on; }); toggle(); };
    body.append(h('div.draft', null, h('div.pick', null, h('p.hint', null, count(sections.length, 'section')), h('button.link', { onclick: () => all(true) }, 'Choose all'), h('button.link', { onclick: () => all(false) }, 'Choose none')),
      h('ol.sections', null, sections.map((section, i) => {
        boxes[i] = h('input', { type: 'checkbox', checked: section.on, 'aria-label': section.title, onchange: event => { section.on = event.target.checked; toggle(); } });
        const row = h('li', null, boxes[i], h('button', { onclick: () => row.querySelector('.editor') ? commit().then(() => row.querySelector('.editor').remove()) : open(i, row) },
          h('span', null, section.title), h('small', null, section.length.toLocaleString('en'))));
        return row;
      })), h('div.foot', null, total, convert)));
  }
  sum();
}

// Engines

function renderEngines() {
  const current = (engineOf(ui.engine || app.options.engine)).id;
  const line = engine => {
    if (engine.id === app.options.engine && !engine.problem && !engine.until) return ['In use', 'ok'];
    if (engine.until) return ['Used up until ' + clock(engine.until), 'warn'];
    if (engine.problem) return [engine.problem, ''];
    if (!engine.online && app.run.device !== 'ready') return ['Downloads its model on first use', ''];
    return ['Ready', ''];
  };
  const group = (title, engines) => [h('h2.group', null, title), h('ol.items', null, engines.map(engine => {
    const [status, tone] = line(engine);
    return h('li.item', null, h('button.slip', { 'aria-current': engine.id === current ? 'true' : null, onclick: () => select(engine.id) },
      h('span.name', null, engine.name), h('span.status' + (tone ? '.' + tone : ''), null, tone === 'ok' && icon('check'), tone === 'warn' && icon('alert'), status)));
  }))];
  refresh($('list'), ['engines', current, app.options.engine, app.engines.map(engine => [engine.id, engine.problem, engine.until, engine.name]), app.run.device], () => [
    group('Free', app.engines.filter(engine => engine.free)), group('Paid or your own', app.engines.filter(engine => !engine.free)),
    h('h2.group', null, 'Appearance'), h('div.themes', { role: 'radiogroup', 'aria-label': 'Appearance' }, [['system', 'Like the tablet'], ['light', 'Light'], ['dark', 'Dark']].map(([id, name]) =>
      choice('radio', 'theme', id, ui.theme === id, name, null, () => { remember({ theme: id }); act('theme', { name: id }); }))),
    h('p.credits', null, 'Dictionary: CC-CEDICT, CC BY-SA 4.0. Word frequencies: jieba, MIT. Reading rules: learned from the g2pM CPP data, Apache 2.0. Type: Gentium Book Plus and Source Sans 3, SIL OFL.')
  ].flat());
}

function enginePage(engine) {
  const notes = ENGINE_NOTES[engine.id];
  const result = h('p.result', { role: 'status' });
  const using = engine.id === app.options.engine;
  const save = (method, data, done) => native(method, data).then(() => { toast(done); document.activeElement?.blur(); update(); }, error => toast(error.message, true));
  const test = event => {
    const button = event.currentTarget;
    button.disabled = true;
    result.className = 'result';
    result.textContent = 'Translating three lines…';
    native('test', { id: engine.id }).then(answer => { result.classList.add('good'); result.textContent = 'It works. “' + answer.sample + '” took ' + (answer.millis / 1000).toFixed(1) + ' seconds.'; },
      error => { result.classList.add('bad'); result.textContent = error.message; if (error.detail) result.append(' ', h('button.link', { onclick: () => sheet('What the service said', h('pre.detail', null, error.detail)) }, 'Details')); })
      .finally(() => { button.disabled = false; });
  };
  const field = (label, props, button, submit, hint) => {
    const input = h('input', { autocomplete: 'off', autocapitalize: 'off', spellcheck: 'false', 'aria-label': label, ...props });
    return h('form.field', { onsubmit: event => { event.preventDefault(); submit(input); } }, h('label', null, label), h('div', null, input, h('button', { type: 'submit' }, button)), hint && h('p.hint', null, hint));
  };
  const fact = (name, text) => [h('dt', null, name), h('dd', null, text)];
  const shares = engine.key === 'gemini' ? 'Both Gemini engines use the same key. ' : '';
  return [
    h('header.head', null, h('div.title', null, backButton(), h('h1', null, engine.name))),
    h('div.body', null, h('div.engine', null,
      h('dl.facts', null, fact('Cost', notes.cost), fact('Limits', notes.limits), fact('Quality', notes.quality), fact('Mainland China', notes.place), fact('Privacy', notes.privacy),
        engine.today > 0 && fact('Today', count(engine.today, 'request') + ' sent')),
      engine.online && h('section', null,
        engine.keySaved ? h('div.key', null, h('p', null, icon('check'), 'Key saved on this device'), h('button.link', { onclick: () => save('key', { provider: engine.key, forget: true }, 'Key removed') }, 'Remove')) : null,
        notes.account && field('Account ID', { value: engine.account, placeholder: '32 letters and digits' }, 'Save', input => save('engine', { id: engine.id, account: input.value }, 'Saved'), 'On the Workers page of your Cloudflare dashboard.'),
        notes.url && field('Address', { value: engine.url, type: 'url', placeholder: 'https://api.example.com/v1' }, 'Save', input => save('engine', { id: engine.id, url: input.value }, 'Saved')),
        field(engine.keySaved ? 'Replace the key' : 'API key', { type: 'password', placeholder: 'Paste the key' }, 'Save', input => save('key', { provider: engine.key, value: input.value }, 'Key saved').then(() => { input.value = ''; }),
          shares + (notes.keyHint || 'It is encrypted on this tablet and sent only to ' + (notes.url ? 'that address' : 'this provider') + '.')),
        notes.link && h('div.links', null, h('button.link', { onclick: () => act('link', { to: notes.link[0] }) }, notes.link[1]), notes.more && h('button.link', { onclick: () => act('link', { to: notes.more[0] }) }, notes.more[1])),
        h('details', { open: !engine.model }, h('summary', null, 'Model', icon('next')), field('Model name', { value: engine.model, placeholder: engine.presetModel }, 'Save', input => save('engine', { id: engine.id, model: input.value }, 'Saved'),
          engine.presetModel ? 'Change this only if the provider renames or retires the model. Leave it empty to go back to ' + engine.presetModel + '.' : 'As your provider writes it.'))),
      h('div.actions', null,
        h('button.main', { disabled: Boolean(engine.problem) || using, onclick: () => act('options', { ...app.options, engine: engine.id }) }, using ? 'In use' : 'Use this engine'),
        h('button', { disabled: Boolean(engine.problem), onclick: test }, 'Test it')),
      result))
  ];
}

// Start

(async () => {
  document.documentElement.dataset.theme = location.hash === '#dark' ? 'dark' : 'light';
  try {
    const kept = await native('ui');
    if (kept) ui = { ...ui, ...JSON.parse(kept) };
  } catch {
    // Nothing kept yet, or not readable: start fresh.
  }
  started = true;
  await update();
})();
