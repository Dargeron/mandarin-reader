'use strict';

/**
 * The interlinear page. Only the part near the screen exists as elements: lines are drawn in blocks of 40,
 * and a block that is far away is replaced by an empty space of the same height.
 */
class Reading {
  static BLOCK = 40;

  /**
   * @param scroller the element that scrolls
   * @param load (from, count) => promise of rows
   * @param moved called with the first line on screen after scrolling
   */
  constructor(scroller, load, moved, tapped) {
    this.scroller = scroller;
    this.load = load;
    this.moved = moved;
    this.tapped = tapped;
    this.root = h('div.reading');
    this.blocks = [];
    this.observer = new IntersectionObserver(entries => {
      for (const entry of entries) {
        const block = this.blocks[Number(entry.target.dataset.block)];
        if (!block || block.node !== entry.target) continue;
        if (entry.isIntersecting) this.fill(block);
        else this.empty(block);
      }
    }, { root: scroller, rootMargin: '1600px 0px' });
    this.onScroll = () => {
      clearTimeout(this.timer);
      this.timer = setTimeout(() => this.moved(this.first()), 250);
    };
    scroller.addEventListener('scroll', this.onScroll, { passive: true });
  }

  /** Lays out the given number of lines and goes to one of them. */
  async open(lines, at) {
    this.lines = lines;
    this.blocks = [];
    this.root.replaceChildren();
    for (let from = 0; from < lines; from += Reading.BLOCK) {
      const node = h('section.block', { 'data-block': String(this.blocks.length) });
      node.style.minHeight = Math.min(Reading.BLOCK, lines - from) * 104 + 'px';
      this.blocks.push({ from, node, filled: false });
      this.root.append(node);
    }
    if (at > 0 && at < lines) await this.goTo(at);
    for (const block of this.blocks) this.observer.observe(block.node);
  }

  async goTo(line) {
    const block = this.blocks[Math.floor(line / Reading.BLOCK)];
    if (!block) return;
    await this.fill(block);
    const row = block.node.querySelector(`[data-line="${line}"]`);
    if (row) this.scroller.scrollTop += row.getBoundingClientRect().top - this.scroller.getBoundingClientRect().top - 12;
  }

  async fill(block) {
    if (block.filled) return block.filled;
    block.filled = this.load(block.from, Reading.BLOCK).then(rows => {
      if (!block.filled) return;
      block.rows = rows;
      block.node.replaceChildren(...rows.map(row => this.row(row)));
      block.node.style.minHeight = '';
    }).catch(() => { block.filled = false; });
    return block.filled;
  }

  empty(block) {
    if (!block.rows) return;
    block.node.style.minHeight = block.node.offsetHeight + 'px';
    block.node.replaceChildren();
    block.filled = false;
    block.rows = undefined;
  }

  /** Brings in new translations without moving anything else. */
  async update() {
    for (const block of this.blocks) {
      if (!block.rows || block.rows.every(row => row.e)) continue;
      const rows = await this.load(block.from, Reading.BLOCK);
      if (!block.rows) continue;
      rows.forEach((row, i) => {
        if (JSON.stringify(row) === JSON.stringify(block.rows[i])) return;
        const old = block.node.children[i];
        if (old) old.replaceWith(this.row(row));
      });
      block.rows = rows;
    }
  }

  /** Draws the visible lines again, for a change that alters every one. */
  async redraw() {
    const line = this.first();
    for (const block of this.blocks) if (block.rows) this.empty(block);
    await this.goTo(line);
    for (const block of this.blocks) {
      this.observer.unobserve(block.node);
      this.observer.observe(block.node);
    }
  }

  first() {
    // goTo and hold leave 12 pixels above a line; a little more, so that the line before does not count.
    const top = this.scroller.getBoundingClientRect().top + 16;
    for (const block of this.blocks) {
      if (!block.rows || block.node.getBoundingClientRect().bottom < top) continue;
      for (const row of block.node.children) if (row.getBoundingClientRect().bottom > top) return Number(row.dataset.line);
    }
    return 0;
  }

  /** Runs a change of layout and keeps the line that is being read where it is. */
  hold(change) {
    const line = this.first();
    change();
    const row = this.root.querySelector(`[data-line="${line}"]`);
    if (row && line) this.scroller.scrollTop += row.getBoundingClientRect().top - this.scroller.getBoundingClientRect().top - 12;
  }

  row(row) {
    const words = h('p.words', { lang: 'zh-Hans' });
    // Marks belong to a word: opening ones to the next, all others to the one before.
    let opening = '';
    let last;
    for (const [text, pinyin, gloss] of row.t) {
      if (pinyin === undefined) {
        if (/^[“‘「『【（《〈(\[]$/.test(text) || !last) opening += text;
        else Reading.mark(last, text, 'after');
        continue;
      }
      const short = gloss.split(';')[0].trim();
      last = h('span.word', { role: 'button', onclick: event => this.tapped(event.currentTarget, text, pinyin, gloss) },
        h('span.py', { lang: 'zh-Latn' }, pinyin), h('span.zh', null, text), h('span.gl', { lang: 'en' }, short || '\u00a0'));
      if (opening) Reading.mark(last, opening, 'before');
      opening = '';
      words.append(last);
    }
    if (opening) words.append(h('span.zh', null, opening));
    return h('article.line', { 'data-line': String(row.i) },
      row.h && h('h2.chapter', null, row.h),
      row.at && h('time.at', null, row.at.replace(/^00:/, '')),
      words,
      h('p.en', { lang: 'en' }, row.e || h('span.wait', null, 'Not translated yet')));
  }

  /** Hangs a mark beside the characters, and beside the pinyin for when the characters are hidden. */
  static mark(word, text, side) {
    word.classList.add(side);
    for (const name of ['.zh', '.py']) {
      const node = word.querySelector(name);
      node.setAttribute('data-' + side, (node.getAttribute('data-' + side) || '') + text);
    }
  }

  close() {
    clearTimeout(this.timer);
    this.observer.disconnect();
    this.scroller.removeEventListener('scroll', this.onScroll);
  }
}
