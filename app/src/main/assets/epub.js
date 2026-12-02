(function (root) {
  'use strict';

  const encoder = new TextEncoder();
  const escape = value => String(value).replace(/[^\u0009\u000A\u000D\u0020-\uD7FF\uE000-\uFFFD\u{10000}-\u{10FFFF}]/gu, '')
    .replace(/[&<>"']/gu, character => ({
      '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&apos;'
    })[character]);

  const crcTable = Uint32Array.from({ length: 256 }, (_, value) => {
    for (let i = 0; i < 8; i++) {
      value = (value >>> 1) ^ ((value & 1) ? 0xedb88320 : 0);
    }
    return value;
  });

  function crc32(bytes) {
    let crc = 0xffffffff;
    for (const byte of bytes) crc = crcTable[(crc ^ byte) & 255] ^ (crc >>> 8);
    return (crc ^ 0xffffffff) >>> 0;
  }

  function header(size) {
    const bytes = new Uint8Array(size);
    const view = new DataView(bytes.buffer);
    return { bytes, word: (offset, value) => view.setUint16(offset, value, true),
      long: (offset, value) => view.setUint32(offset, value, true) };
  }

  function zip(entries) {
    if (entries.length > 65535) throw new Error('This book has too many EPUB sections.');
    const file = [];
    const directory = [];
    let localOffset = 0;
    let directoryLength = 0;
    const date = new Date();
    const dosTime = (date.getHours() << 11) | (date.getMinutes() << 5) | (date.getSeconds() >> 1);
    const dosDate = ((date.getFullYear() - 1980) << 9) | ((date.getMonth() + 1) << 5) | date.getDate();
    for (const [path, contents] of entries) {
      const name = encoder.encode(path);
      const data = encoder.encode(contents);
      const crc = crc32(data);

      const local = header(30);
      local.long(0, 0x04034b50);
      local.word(4, 20);
      local.word(10, dosTime);
      local.word(12, dosDate);
      local.long(14, crc);
      local.long(18, data.length);
      local.long(22, data.length);
      local.word(26, name.length);
      file.push(local.bytes, name, data);

      const central = header(46);
      central.long(0, 0x02014b50);
      central.word(4, 20);
      central.word(6, 20);
      central.word(12, dosTime);
      central.word(14, dosDate);
      central.long(16, crc);
      central.long(20, data.length);
      central.long(24, data.length);
      central.word(28, name.length);
      central.long(42, localOffset);
      directory.push(central.bytes, name);
      directoryLength += central.bytes.length + name.length;
      localOffset += local.bytes.length + name.length + data.length;
    }
    const end = header(22);
    end.long(0, 0x06054b50);
    end.word(8, entries.length);
    end.word(10, entries.length);
    end.long(12, directoryLength);
    end.long(16, localOffset);
    const bytes = new Uint8Array(localOffset + directoryLength + end.bytes.length);
    let offset = 0;
    for (const part of [...file, ...directory, end.bytes]) {
      bytes.set(part, offset);
      offset += part.length;
    }
    return bytes;
  }

  const xml = '<?xml version="1.0" encoding="utf-8"?>\n';
  const xhtml = (title, body) => xml + '<html xmlns="http://www.w3.org/1999/xhtml" ' +
    'xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="en" lang="en"><head><title>' +
    escape(title) + '</title><link rel="stylesheet" href="reader.css" /></head><body>' + body + '</body></html>';

  function create(title, sections, rows, includeOriginal, readingLine, google) {
    const entries = [
      ['mimetype', 'application/epub+zip'],
      ['META-INF/container.xml', xml +
        '<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">' +
        '<rootfiles><rootfile full-path="EPUB/book.opf" media-type="application/oebps-package+xml" /></rootfiles></container>'],
      ['EPUB/reader.css', 'body{line-height:1.5} .sentence{margin:1.1em 0;break-inside:avoid}' +
        'p{margin:.2em 0}.pinyin,.gloss{color:#794415}.gloss span{color:#3e4143}.source{font-size:.92em}']
    ];
    const chapters = new Map();
    for (const row of rows) {
      if (!chapters.has(row.chapter)) chapters.set(row.chapter, []);
      chapters.get(row.chapter).push(row);
    }
    let nav = '';
    let manifest = '';
    let spine = '';
    let number = 0;
    for (const [chapter, content] of chapters) {
      const name = sections[chapter].title || title;
      const id = 'chapter-' + (++number);
      nav += '<li><a href="' + id + '.xhtml">' + escape(name) + '</a></li>';
      manifest += '<item id="' + id + '" href="' + id + '.xhtml" media-type="application/xhtml+xml" />';
      spine += '<itemref idref="' + id + '" />';
      const body = content.map(row => {
        const gloss = escape(readingLine(row.tokens, true)).replace(/\[[^\]]*\]/gu, '<span>$&</span>');
        return '<div class="sentence">' +
          (includeOriginal ? '<p class="source" xml:lang="zh">' + escape(row.text) + '</p>' : '') +
          '<p class="pinyin" xml:lang="zh-Latn">' + escape(readingLine(row.tokens, false)) + '</p>' +
          '<p class="gloss">' + gloss + '</p><p class="english">' + escape(row.english) + '</p></div>';
      }).join('');
      const attribution = google ? '<p class="source">Translated by Google</p>' : '';
      entries.push(['EPUB/' + id + '.xhtml', xhtml(name, '<h1>' + escape(name) + '</h1>' + attribution + body)]);
    }
    entries.push(['EPUB/nav.xhtml', xhtml('Contents',
      '<nav epub:type="toc" id="toc"><h1>Contents</h1><ol>' + nav + '</ol></nav>')]);
    const id = 'urn:uuid:' + uuid();
    const modified = new Date().toISOString().replace(/\.\d{3}Z/u, 'Z');
    entries.push(['EPUB/book.opf', xml +
      '<package version="3.0" xmlns="http://www.idpf.org/2007/opf" unique-identifier="book-id">' +
      '<metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="book-id">' + id +
      '</dc:identifier><dc:title>' + escape(title) + '</dc:title><dc:language>en</dc:language>' +
      '<dc:language>zh-Latn</dc:language><meta property="dcterms:modified">' + modified + '</meta></metadata>' +
      '<manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav" />' +
      '<item id="css" href="reader.css" media-type="text/css" />' + manifest +
      '</manifest><spine>' + spine + '</spine></package>']);
    return zip(entries);
  }

  function uuid() {
    const bytes = globalThis.crypto.getRandomValues(new Uint8Array(16));
    bytes[6] = (bytes[6] & 15) | 64;
    bytes[8] = (bytes[8] & 63) | 128;
    const hex = Array.from(bytes, byte => byte.toString(16).padStart(2, '0')).join('');
    return [hex.slice(0, 8), hex.slice(8, 12), hex.slice(12, 16), hex.slice(16, 20), hex.slice(20)].join('-');
  }

  const api = { create };
  if (typeof module === 'object') module.exports = api;
  else root.Epub = api;
})(globalThis);
