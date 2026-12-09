const assert = require('node:assert/strict');
const test = require('node:test');
const Reader = require('../app/src/main/assets/reader.js');
const Subtitles = require('../app/src/main/assets/subtitles.js');

const source = '\uFEFF7\r\n00:00:01,001 --> 00:00:02,002 X1:0 X2:99\r\n<i>你好</i>\r\n朋友！\r\n\r\n'
  + '10\r\n00:00:02,005 --> 00:00:03,000\r\n[Music]\r\n\r\n'
  + '10\r\n00:00:04,000 --> 00:00:05,000\r\n吃饭了。\r\n';

test('exports three timed tracks with the same cue numbers, timestamps and order', () => {
  const subtitles = Subtitles.prepare(source);
  assert.deepEqual(subtitles.rows, [{ id: 1, text: '你好 朋友！' }, { id: 2, text: '吃饭了。' }]);
  const translations = Reader.parseRows([
    { id: 1, tokens: [
      { text: '你好', pinyin: 'nǐ hǎo', gloss: 'hello' },
      { text: '朋友', pinyin: 'péngyou', gloss: 'friend' },
      { text: '！', pinyin: '！', gloss: '' }
    ], english: 'Hello,\n\nfriend!' },
    { id: 2, tokens: [
      { text: '吃饭', pinyin: 'chīfàn', gloss: 'eat' },
      { text: '了', pinyin: 'le', gloss: '' },
      { text: '。', pinyin: '。', gloss: '' }
    ], english: 'Time to eat.' }
  ], subtitles.rows);

  const files = Subtitles.create('Episode 1', subtitles, translations);
  assert.deepEqual(files.map(file => file.name), [
    'Episode 1.pinyin.srt', 'Episode 1.pinyin-gloss.srt', 'Episode 1.english.srt'
  ]);
  const expectedText = [
    ['nǐ hǎo péngyou！', '[Music]', 'chīfàn le。'],
    ['nǐ hǎo [hello] péngyou [friend]！', '[Music]', 'chīfàn [eat] le。'],
    ['Hello, friend!', '[Music]', 'Time to eat.']
  ];
  for (const [index, file] of files.entries()) {
    const cues = Subtitles.parse(file.text);
    assert.deepEqual(cues.map(({ number, time }) => ({ number, time })),
      subtitles.cues.map(({ number, time }) => ({ number, time })));
    assert.deepEqual(cues.map(cue => cue.text), expectedText[index]);
  }
});

test('keeps long cues in one time slot and prevents incomplete exports', () => {
  const subtitles = Subtitles.prepare('1\n00:00:00,000 --> 00:00:01,000\n' + '我'.repeat(800));
  assert.equal(subtitles.cues.length, 1);
  assert.equal(subtitles.rows.map(row => row.text).join('').length, 800);
  assert.ok(subtitles.rows.every(row => row.text.length <= 380));
  assert.throws(() => Subtitles.create('partial', subtitles, subtitles.rows.slice(0, 1)), /Finish translating/u);
  const rows = subtitles.rows.map(row => ({ ...row, tokens: [{ text: '我', pinyin: 'wǒ', gloss: 'I' }], english: 'I' }));
  assert.equal(Subtitles.parse(Subtitles.create('complete', subtitles, rows)[2].text)[0].text, 'I I I');
});

test('reports malformed cue headers and handles empty subtitle input', () => {
  assert.throws(() => Subtitles.parse(' '), /empty/u);
  assert.throws(() => Subtitles.parse('1\nnot a timestamp\n你好'), /position 1/u);
});
