(function (root) {
  'use strict';

  const reader = typeof module === 'object' ? require('./reader.js') : root.Reader;
  const han = /\p{Script=Han}/u;
  const timing = /^[ \t]*\d{2,}:[0-5]\d:[0-5]\d[,.]\d{3}[ \t]*-->[ \t]*\d{2,}:[0-5]\d:[0-5]\d[,.]\d{3}(?:[ \t]+.*)?$/u;
  const styling = /<\/?(?:i|b|u|s|font)\b[^>]*>|\{\\[^}]*\}/giu;

  function parse(source) {
    const normalized = source.replace(/^\uFEFF/u, '').replace(/\r\n?/gu, '\n').trim();
    if (!normalized) throw new Error('This SRT file is empty.');
    return normalized.split(/\n(?:[ \t]*\n)+/u).map((block, position) => {
      const [number, time, ...lines] = block.split('\n');
      if (!/^[ \t]*\d+[ \t]*$/u.test(number) || !timing.test(time || '')) {
        throw new Error('Invalid SRT cue at position ' + (position + 1) + '. Check its number and timestamp.');
      }
      return { number, time, text: lines.join('\n') };
    });
  }

  function prepare(source) {
    const rows = [];
    const cues = parse(source).map(cue => {
      const plain = cue.text.replace(styling, '').replace(/\s+/gu, ' ').trim();
      if (!han.test(plain)) return { ...cue, parts: [cue.text] };
      const parts = reader.splitLongPassage(plain).map(text => {
        if (!han.test(text)) return text;
        const id = rows.length + 1;
        rows.push({ id, text });
        return id;
      });
      return { ...cue, parts };
    });
    return { cues, rows };
  }

  function create(base, subtitles, rows) {
    const translated = new Map(rows.map(row => [row.id, row]));
    if (subtitles.rows.some(row => !translated.has(row.id))) {
      throw new Error('Finish translating the subtitles before saving.');
    }

    return [
      ['pinyin', row => reader.readingLine(row.tokens, false)],
      ['pinyin-gloss', row => reader.readingLine(row.tokens, true)],
      ['english', row => row.english]
    ].map(([suffix, render]) => {
      const text = subtitles.cues.map(cue => {
        const body = cue.parts.map(part => typeof part === 'string' ? part
          : render(translated.get(part)).replace(/\s+/gu, ' ').trim()).join(' ');
        return cue.number + '\n' + cue.time + '\n' + body;
      }).join('\n\n') + '\n';
      return { name: base + '.' + suffix + '.srt', text };
    });
  }

  const api = { parse, prepare, create };
  if (typeof module === 'object') module.exports = api;
  else root.Subtitles = api;
})(globalThis);
