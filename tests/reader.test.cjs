const assert = require('node:assert/strict');
const { spawnSync } = require('node:child_process');
const test = require('node:test');
const Reader = require('../app/src/main/assets/reader.js');
const Epub = require('../app/src/main/assets/epub.js');

const sections = [
  { title: 'A & B', text: '我们吃饺子吧！\nEnglish-only material.' },
  { title: '第二节', text: '「你吃几个？」\n我想吃三个。' }
];
const input = Reader.prepare(sections);
const token = ([text, pinyin, gloss]) => ({ text, pinyin, gloss });
const firstTokens = [
  ['我们', 'wǒmen', 'we'], ['吃', 'chī', 'eat'], ['饺子', 'jiǎozi', 'dumplings'],
  ['吧', 'ba', ''], ['！', '！', '']
].map(token);
const secondTokens = [
  ['「', '「', ''], ['你', 'nǐ', 'you'], ['吃', 'chī', 'eat'], ['几', 'jǐ', 'how many'],
  ['个', 'ge', ''], ['？', '？', ''], ['」', '」', '']
].map(token);

test('keeps Mandarin paragraphs in source order and skips English-only text', () => {
  assert.deepEqual(input.map(({ chapter, text }) => [chapter, text]), [
    [0, '我们吃饺子吧！'], [1, '「你吃几个？」'], [1, '我想吃三个。']
  ]);
  const long = Reader.prepare([{ text: '鹅'.repeat(1000) }]);
  assert.equal(long.map(row => row.text).join('').length, 1000);
  assert.ok(Reader.batches(long).every(batch => batch.length <= 14
    && batch.reduce((sum, row) => sum + row.text.length, 0) <= 420));
});

test('draws each word gloss in order and leaves particles and counters unglossed', () => {
  assert.equal(Reader.readingLine(firstTokens, false), 'wǒmen chī jiǎozi ba！');
  assert.equal(Reader.readingLine(firstTokens, true), 'wǒmen [we] chī [eat] jiǎozi [dumplings] ba！');
  assert.equal(Reader.readingLine(secondTokens, true), '「nǐ [you] chī [eat] jǐ [how many] ge？」');
});

test('rejects dropped sentences or altered Chinese in model replies', () => {
  const row = { id: 1, tokens: firstTokens, english: 'Let’s eat dumplings!' };
  const wire = value => JSON.stringify({ choices: [{ message: { content: JSON.stringify({ rows: value }) } }] });
  assert.equal(Reader.parseReply(wire([row]), input.slice(0, 1))[0].english, row.english);
  assert.throws(() => Reader.parseReply(wire([]), input.slice(0, 1)), Reader.ResponseError);
  assert.throws(() => Reader.parseReply(wire([{ ...row, tokens: firstTokens.slice(1) }]), input.slice(0, 1)),
    Reader.ResponseError);
});

test('sends the same passages and structured output schema to both online models', () => {
  const batch = input.slice(0, 2);
  const luna = Reader.makeRequest(batch);
  const gemini = Reader.makeGeminiRequest(batch);
  assert.equal(luna.model, 'gpt-6-luna');
  assert.equal(luna.store, false);
  assert.equal(gemini.systemInstruction.parts[0].text, luna.messages[0].content);
  assert.deepEqual(JSON.parse(gemini.contents[0].parts[0].text), JSON.parse(luna.messages[1].content));
  assert.equal(gemini.generationConfig.responseFormat.text.mimeType, 'APPLICATION_JSON');
  assert.deepEqual(gemini.generationConfig.responseFormat.text.schema, luna.response_format.json_schema.schema);
});

test('reads Gemini JSON parts, rejects truncated replies, and uses the original-text check', () => {
  const row = { id: 1, tokens: firstTokens, english: 'Let’s eat dumplings!' };
  const wire = (value, finishReason = 'STOP') => {
    const text = JSON.stringify({ rows: value });
    return JSON.stringify({ candidates: [{ finishReason, content: { parts: [
      { thought: true, text: 'Thinking…' }, { text: text.slice(0, 15) }, { text: text.slice(15) }
    ] } }] });
  };
  const batch = input.slice(0, 1);
  assert.equal(Reader.parseGeminiReply(wire([row]), batch)[0].english, row.english);
  assert.throws(() => Reader.parseGeminiReply(wire([row], 'MAX_TOKENS'), batch), Reader.ResponseError);
  assert.throws(() => Reader.parseGeminiReply(wire([{ ...row, tokens: firstTokens.slice(1) }]), batch),
    Reader.ResponseError);
});

test('exports an EPUB with ordered sections, correct ZIP structure, and all three lines', () => {
  const rows = [
    { ...input[0], tokens: firstTokens, english: 'Let’s eat dumplings!' },
    { ...input[1], tokens: secondTokens, english: 'How many do you want?' }
  ];
  const bytes = Epub.create('Dumplings & tea', sections, rows, false, Reader.readingLine, true);
  const script = [
    'import io, sys, zipfile, xml.etree.ElementTree as ET',
    'with zipfile.ZipFile(io.BytesIO(sys.stdin.buffer.read())) as book:',
    '    assert book.testzip() is None',
    '    mimetype = book.infolist()[0]',
    '    assert mimetype.filename == "mimetype" and mimetype.compress_type == zipfile.ZIP_STORED',
    '    assert not mimetype.extra and book.read(mimetype) == b"application/epub+zip"',
    '    for member in book.namelist():',
    '        if member.endswith((".xml", ".opf", ".xhtml")): ET.fromstring(book.read(member))',
    '    package = book.read("EPUB/book.opf").decode()',
    '    assert package.index("chapter-1.xhtml") < package.index("chapter-2.xhtml")',
    '    xhtml = book.read("EPUB/chapter-1.xhtml").decode()',
    '    assert "A &amp; B" in xhtml and "Translated by Google" in xhtml',
    '    assert "我们吃饺子吧" not in xhtml and xhtml.count("class=\\"pinyin\\"") == 1',
    '    assert "[dumplings]" in xhtml and "Let’s eat dumplings!" in xhtml'
  ].join('\n');
  const verified = spawnSync('python3', ['-c', script], { input: bytes });
  assert.equal(verified.status, 0, verified.stderr.toString());
});

test('local pinyin sends words only and aligns both providers with the dictionary', () => {
  const input = [{ id: 1, text: '好！' }];
  const readings = [[{ text: '好', pinyin: 'hǎo', gloss: 'good' }, { text: '！', pinyin: '！' }]];
  const luna = Reader.makeRequest(input, true, readings);
  const gemini = Reader.makeGeminiRequest(input, true, readings);
  assert.equal(luna.messages[1].content, gemini.contents[0].parts[0].text);
  assert.deepEqual(JSON.parse(luna.messages[1].content), [{ id: 1, words: ['好', '！'] }]);
  assert.doesNotMatch(JSON.stringify([luna, gemini]), /pinyin|hǎo/);
  const rows = [{ id: 1, glosses: ['OK', ''], english: 'All right!' }];
  const text = JSON.stringify({ rows });
  const a = Reader.parseReply(JSON.stringify({ choices: [{ message: { content: text } }] }), input, readings);
  const b = Reader.parseGeminiReply(JSON.stringify({ candidates: [
    { finishReason: 'STOP', content: { parts: [{ text }] } }
  ] }), input, readings);
  assert.deepEqual(a, b);
  assert.equal(Reader.readingLine(a[0].tokens, true), 'hǎo [OK]！');
  rows[0].glosses.pop();
  assert.throws(() => Reader.parseRows(rows, input, readings), Reader.ResponseError);
});

test('bounded requests preserve order and retain later successes after a rate limit', async () => {
  const job = { todo: [[1], [2], [3], [4]], rows: [] };
  let finish;
  const first = Reader.runBatches(job, 2, async ([id]) => {
    if (id === 1) throw new Error('quota');
    assert.equal(id, 2);
    return new Promise(resolve => { finish = resolve; });
  }, () => false, () => {});
  finish([2]);
  await assert.rejects(first, /quota/);
  assert.deepEqual(job.rows, []);
  const resumed = [];
  await Reader.runBatches(job, 1, async batch => {
    resumed.push(...batch);
    return batch;
  }, () => false, () => {});
  assert.deepEqual(resumed, [1, 3, 4]);
  assert.deepEqual(job.rows, [1, 2, 3, 4]);
});

test('pause drains active requests and split retries retain order', async () => {
  const job = { todo: [[1, 2], [3], [4]], rows: [] };
  let pause = false;
  const translate = async batch => {
    if (batch.length > 1) throw new Reader.ResponseError('bad response');
    return batch;
  };
  await Reader.runBatches(job, 2, translate, () => pause, () => { pause = true; });
  assert.deepEqual(job.todo, [[1], [2], [3], [4]]);
  await Reader.runBatches(job, 2, translate, () => false, () => {});
  assert.deepEqual(job.rows, [1, 2, 3, 4]);
});
