'use strict';

const elements = Object.fromEntries(Array.from(document.querySelectorAll('[id]'), node => [node.id, node]));
const android = globalThis.MandarinAndroid;
const pending = new Map();
let sequence = 0;
let documentImport;
let currentJob;
let busy = false;
let stopping = false;
let visible = 24;
let offlineReady = false;

globalThis.nativeReply = (id, value, error) => {
  const callback = pending.get(id);
  if (!callback) return;
  pending.delete(id);
  if (error) callback.reject(new Error(error));
  else callback.resolve(value);
};

function native(method, ...args) {
  if (!android) return Promise.reject(new Error('Open the Android app to use this feature.'));
  const id = String(++sequence);
  return new Promise((resolve, reject) => {
    pending.set(id, { resolve, reject });
    try {
      android[method](id, ...args);
    } catch (error) {
      pending.delete(id);
      reject(error);
    }
  });
}

const example = {
  title: 'Dumplings for dinner',
  rows: [
    {
      tokens: [
        ['今天', 'jīntiān', 'today'], ['天气', 'tiānqì', 'weather'],
        ['很', 'hěn', 'very'],
        ['冷', 'lěng', 'cold'],
        ['。', '。', '']
      ],
      english: 'It’s very cold today.'
    },
    {
      tokens: [
        ['我们', 'wǒmen', 'we'], ['回家', 'huíjiā', 'go home'], ['吃', 'chī', 'eat'],
        ['饺子', 'jiǎozi', 'dumplings'], ['吧', 'ba', ''], ['！', '！', '']
      ],
      english: 'Let’s go home and have dumplings!'
    },
    {
      tokens: [
        ['你', 'nǐ', 'you'], ['想', 'xiǎng', 'want'], ['吃', 'chī', 'eat'],
        ['几', 'jǐ', 'how many'], ['个', 'ge', ''], ['？', '？', '']
      ],
      english: 'How many would you like?'
    }
  ]
};

function setStatus(text, error = false) {
  elements.status.dataset.error = String(error);
  elements.status.textContent = text;
}

function updateCount() {
  const subtitles = documentImport?.subtitles;
  if (subtitles) {
    const count = subtitles.cues.length;
    elements['source-count'].textContent = count.toLocaleString() + (count === 1 ? ' cue' : ' cues');
    return;
  }
  const length = Array.from(elements.source.value).length;
  elements['source-count'].textContent = length.toLocaleString() + (length === 1 ? ' character' : ' characters');
}

function updateButtons() {
  const subtitleMode = Boolean(documentImport?.subtitles);
  for (const id of ['source', 'import', 'chapters', 'sample', 'mode', 'convert', 'prepare-offline',
    'gemini-store', 'gemini-forget', 'luna-store', 'luna-forget',
    'parallel', 'local-pinyin', 'gemini-key', 'luna-key', 'get-gemini-key', 'openai-credits', 'get-luna-key']) {
    elements[id].disabled = busy || (id === 'prepare-offline' && offlineReady);
  }
  elements.save.disabled = busy || !currentJob?.rows.length || (subtitleMode && currentJob.todo.length > 0);
  elements.stop.disabled = stopping;
  elements.convert.textContent = currentJob?.rows.length && currentJob.todo.length
    ? 'Resume conversion' : subtitleMode ? 'Translate subtitles' : 'Convert text';
  elements.save.textContent = subtitleMode ? 'Save 3 SRTs'
    : currentJob?.todo.length ? 'Save partial EPUB' : 'Save EPUB';
}

function updateSourceType(subtitleMode) {
  elements.source.readOnly = subtitleMode;
  elements['title-label'].textContent = subtitleMode ? 'Subtitle filename' : 'EPUB title';
}

function activeSections() {
  const text = elements.source.value.trim();
  if (documentImport && elements.chapters.value === 'all' && text === documentImport.fullText.trim()) {
    return documentImport.sections;
  }
  return [{ title: elements.chapters.value !== 'all' && documentImport
    ? documentImport.sections[Number(elements.chapters.value)]?.title
    : elements.title.value.trim(), text }];
}

function replaceSource() {
  const id = elements.chapters.value;
  elements.source.value = id === 'all' ? documentImport.fullText : documentImport.sections[Number(id)].text;
  resetOutput();
  updateCount();
}

function resetOutput() {
  currentJob = undefined;
  visible = 24;
  setStatus('');
  elements.progress.hidden = true;
  render();
}

async function openDocument() {
  busy = true;
  updateButtons();
  setStatus('Waiting for a file…');
  try {
    const result = await native('chooseFile');
    if (!result) {
      setStatus('');
      return;
    }
    const file = JSON.parse(result);
    if (typeof file.subtitle === 'string') {
      const subtitles = Subtitles.prepare(file.subtitle);
      if (!subtitles.rows.length) throw new Error('No Mandarin text was found in the subtitles.');
      documentImport = { subtitles };
      updateSourceType(true);
      elements.title.value = file.title;
      elements.chapters.replaceChildren();
      elements['chapters-field'].hidden = true;
      elements['source-file'].textContent = 'Imported SRT';
      elements.source.value = file.subtitle;
      resetOutput();
      updateCount();
      setStatus('SRT imported. Choose a translation mode to continue.');
      return;
    }
    documentImport = { ...file, fullText: file.sections.map(section => section.text).join('\n\n') };
    updateSourceType(false);
    elements.title.value = file.title;
    elements.chapters.replaceChildren(new Option('All sections', 'all'));
    file.sections.forEach((section, index) => elements.chapters.add(new Option(section.title, String(index))));
    elements['chapters-field'].hidden = file.sections.length <= 1;
    elements['source-file'].textContent = 'Imported file';
    replaceSource();
    setStatus('Imported. You can edit the text before converting.');
  } catch (error) {
    setStatus(error.message, true);
  } finally {
    busy = false;
    updateButtons();
  }
}

function showSample() {
  documentImport = undefined;
  updateSourceType(false);
  elements['chapters-field'].hidden = true;
  elements.chapters.replaceChildren();
  elements['source-file'].textContent = 'Sample text';
  elements.title.value = example.title;
  elements.source.value = example.rows.map(row => row.tokens.map(token => token[0]).join('')).join('\n');
  updateCount();
  const sections = activeSections();
  currentJob = {
    mode: 'demo',
    sections,
    rows: Reader.prepare(sections).map((row, index) => ({
      ...row,
      tokens: example.rows[index].tokens.map(([text, pinyin, gloss]) => ({ text, pinyin, gloss })),
      english: example.rows[index].english
    })),
    todo: []
  };
  elements.progress.hidden = true;
  setStatus('Sample loaded.');
  visible = 24;
  render();
}

async function prepareOffline() {
  if (offlineReady) return;
  setStatus('Setting up the Chinese translation model…');
  await native('prepareOffline');
  offlineReady = true;
  elements['prepare-offline'].textContent = 'Offline model ready';
}

async function downloadModel() {
  busy = true;
  updateButtons();
  try {
    await prepareOffline();
    setStatus('Offline model ready.');
  } catch (error) {
    setStatus(error.message, true);
  } finally {
    busy = false;
    updateButtons();
  }
}

const savedKeys = new Set();

async function manageKey(mode, action) {
  const field = elements[mode + '-key'];
  const state = await native('manageKey', mode, action, action === 'save' ? field.value.trim() : '');
  const saved = state === 'saved';
  if (saved) savedKeys.add(mode);
  else savedKeys.delete(mode);
  if (action !== 'status') field.value = '';
  elements[mode + '-state'].textContent = saved
    ? 'Key saved on this device. Leave blank to use it.'
    : 'Saved on this device when you translate.';
  field.placeholder = saved ? 'Enter a replacement key' : 'Paste API key';
  elements[mode + '-forget'].hidden = !saved;
  elements[mode + '-store'].textContent = saved ? 'Replace key' : 'Save key';
  elements[mode + '-store'].hidden = !field.value.trim();
}

for (const mode of ['gemini', 'luna']) {
  const field = elements[mode + '-key'];
  field.addEventListener('input', () => {
    elements[mode + '-store'].hidden = !field.value.trim();
  });
  for (const action of ['store', 'forget']) {
    elements[mode + '-' + action].addEventListener('click', async () => {
      busy = true;
      updateButtons();
      try {
        await manageKey(mode, action === 'store' ? 'save' : 'forget');
        setStatus(action === 'store' ? 'API key saved.' : 'API key removed from this device.');
      } catch (error) {
        setStatus(error.message, true);
      } finally {
        busy = false;
        updateButtons();
      }
    });
  }
  if (android) manageKey(mode, 'status').catch(error => setStatus(error.message, true));
}

async function convert() {
  const mode = elements.mode.querySelector('input:checked').value;
  const local = mode !== 'offline' && elements['local-pinyin'].checked;
  const limit = mode === 'offline' ? 1 : Number(elements.parallel.value);
  const keyField = elements[`${mode}-key`];
  if (keyField && !keyField.value.trim() && !savedKeys.has(mode)) {
    setStatus(`Enter your ${mode === 'gemini' ? 'Google AI Studio' : 'OpenAI'} API key.`, true);
    keyField.focus();
    return;
  }

  const subtitles = documentImport?.subtitles;
  const sections = subtitles ? [] : activeSections();
  const source = subtitles ? subtitles.rows : Reader.prepare(sections);
  if (!source.length) {
    setStatus('Paste or import some Mandarin text first.', true);
    elements.source.focus();
    return;
  }

  if (!currentJob || currentJob.mode !== mode || !currentJob.todo.length) {
    currentJob = { sections, source, mode, subtitles, rows: [], todo: Reader.batches(source) };
    visible = 24;
    render();
  }
  const job = currentJob;
  busy = true;
  stopping = false;
  elements.stop.hidden = false;
  updateButtons();
  elements.progress.hidden = false;
  elements.progress.max = job.source.length;
  elements.progress.value = job.rows.length;
  try {
    if (keyField?.value.trim()) await manageKey(mode, 'save');
    if (mode === 'offline') await prepareOffline();
    function progress() {
      elements.progress.value = job.rows.length;
      if (!stopping) setStatus('Translated ' + job.rows.length.toLocaleString() + ' of '
        + job.source.length.toLocaleString() + ' passages…');
      if (job.rows.length <= visible + 14) render();
    }
    progress();
    await Reader.runBatches(job, limit, async batch => {
      if (mode === 'offline') {
        const response = await native('annotateOffline', JSON.stringify(batch.map(({ id, text }) => ({ id, text }))));
        return Reader.parseRows(JSON.parse(response).rows, batch);
      }
      const readings = local
        ? JSON.parse(await native('localPinyin', JSON.stringify(batch.map(row => row.text))))
        : undefined;
      const gemini = mode === 'gemini';
      const make = gemini ? Reader.makeGeminiRequest : Reader.makeRequest;
      const parse = gemini ? Reader.parseGeminiReply : Reader.parseReply;
      const payload = make(batch, Boolean(subtitles), readings);
      const response = await native(gemini ? 'annotateGemini' : 'annotate', JSON.stringify(payload));
      return parse(response, batch, readings);
    }, () => stopping, progress);
    if (job.todo.length) {
      setStatus(subtitles ? 'Paused. Resume to finish translating the subtitles.'
        : 'Paused. Resume here or save the completed passages.');
    } else {
      setStatus(subtitles ? 'All three subtitle files are ready to save.'
        : job.rows.length.toLocaleString() + (job.rows.length === 1 ? ' passage ready.' : ' passages ready.'));
    }
  } catch (error) {
    setStatus(error.message || 'Conversion could not finish.', true);
  } finally {
    busy = false;
    stopping = false;
    elements.stop.hidden = true;
    render();
  }
}

function textElement(tag, className, value, lang) {
  const element = document.createElement(tag);
  element.className = className;
  if (lang) element.lang = lang;
  if (value) element.textContent = value;
  return element;
}

function render() {
  const rows = currentJob?.rows || [];
  elements.reading.replaceChildren();
  elements.empty.hidden = rows.length > 0;
  elements.more.hidden = rows.length <= visible;
  elements.attribution.hidden = currentJob?.mode !== 'offline' || !rows.length;
  let previous = -1;
  for (const row of rows.slice(0, visible)) {
    if (row.chapter !== previous && currentJob.sections.length > 1) {
      elements.reading.append(textElement('h3', 'chapter-title', currentJob.sections[row.chapter].title));
    }
    previous = row.chapter;
    const entry = textElement('article', 'entry');
    if (elements['show-original'].checked) entry.append(textElement('p', 'original', row.text, 'zh'));
    entry.append(textElement('p', 'pinyin', Reader.readingLine(row.tokens, false), 'zh-Latn'));
    const gloss = textElement('p', 'gloss');
    Reader.readingLine(row.tokens, true).split(/(\[[^\]]*\])/gu).forEach(part => {
      if (part.startsWith('[') && part.endsWith(']')) gloss.append(textElement('span', '', part, 'en'));
      else gloss.append(document.createTextNode(part));
    });
    entry.append(gloss, textElement('p', 'english', row.english, 'en'));
    elements.reading.append(entry);
  }
  updateButtons();
}

async function saveOutput() {
  if (!currentJob?.rows.length) return;
  busy = true;
  updateButtons();
  const title = elements.title.value.trim() || 'Mandarin Reader';
  const name = title.replace(/[\\/:*?"<>|\x00-\x1f]/gu, '_');
  try {
    if (currentJob.subtitles) {
      const base = name.slice(0, 75).replace(/[\uD800-\uDBFF]$/u, '');
      const files = Subtitles.create(base, currentJob.subtitles, currentJob.rows);
      setStatus('Choose a folder for the 3 SRT files.');
      const saved = await native('saveSubtitles', JSON.stringify(files));
      setStatus(saved ? 'Saved all 3 SRT files.' : 'All three subtitle files are ready to save.');
      return;
    }
    const filename = name.slice(0, 100) + '.epub';
    const bytes = Epub.create(title, currentJob.sections, currentJob.rows, elements['show-original'].checked,
      Reader.readingLine, currentJob.mode === 'offline');
    if (android) {
      const chunks = [];
      for (let offset = 0; offset < bytes.length; offset += 24_576) {
        chunks.push(String.fromCharCode(...bytes.subarray(offset, offset + 24_576)));
      }
      const saved = await native('save', filename, btoa(chunks.join('')));
      if (saved) setStatus('EPUB saved.');
    } else {
      const url = URL.createObjectURL(new Blob([bytes], { type: 'application/epub+zip' }));
      const anchor = document.createElement('a');
      anchor.href = url;
      anchor.download = filename;
      anchor.click();
      setTimeout(() => URL.revokeObjectURL(url), 30_000);
    }
  } catch (error) {
    setStatus(error.message || 'Export failed.', true);
  } finally {
    busy = false;
    updateButtons();
  }
}

elements.import.addEventListener('click', openDocument);
elements.chapters.addEventListener('change', replaceSource);
elements.sample.addEventListener('click', showSample);
elements.source.addEventListener('input', () => { resetOutput(); updateCount(); });
function showModeSettings() {
  const mode = elements.mode.querySelector('input:checked').value;
  elements['online-settings'].hidden = mode === 'offline';
  for (const option of ['offline', 'gemini', 'luna']) elements[`${option}-settings`].hidden = option !== mode;
}
showModeSettings();
elements['local-pinyin'].addEventListener('change', () => {
  if (currentJob?.mode !== 'demo') resetOutput();
});
elements.mode.addEventListener('change', () => {
  showModeSettings();
  if (currentJob?.mode !== 'demo') resetOutput();
});
for (const id of ['get-gemini-key', 'openai-credits', 'get-luna-key']) {
  elements[id].addEventListener('click', () => {
    native('openSetup', id).catch(error => setStatus(error.message, true));
  });
}
elements['prepare-offline'].addEventListener('click', downloadModel);
elements.convert.addEventListener('click', convert);
elements.stop.addEventListener('click', () => {
  stopping = true;
  elements.stop.disabled = true;
  setStatus('Pausing after active batches finish…');
});
elements['show-original'].addEventListener('change', render);
elements.more.addEventListener('click', () => { visible += 48; render(); });
elements.save.addEventListener('click', saveOutput);
