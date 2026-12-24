'use strict';

/** h('button.main', { onclick }, 'Text', child): builds an element. Text always goes in as text, never as HTML. */
function h(spec, props, ...children) {
  const [tag, ...classes] = spec.split('.');
  const node = document.createElement(tag || 'div');
  if (classes.length) node.className = classes.join(' ');
  for (const [name, value] of Object.entries(props || {})) {
    if (value === undefined || value === null || value === false) continue;
    if (name.startsWith('on')) node.addEventListener(name.slice(2), value);
    else if (name === 'value' || name === 'checked' || name === 'disabled' || name === 'readOnly') node[name] = value;
    else node.setAttribute(name, value === true ? '' : value);
  }
  node.append(...children.flat().filter(child => child !== null && child !== undefined && child !== false && child !== ''));
  return node;
}

// One stroke, one size, one corner: every icon is drawn on the same 24-unit grid.
const ICONS = {
  add: 'M12 5v14M5 12h14',
  file: 'M7 3.5h7l4 4v13H7zM14 3.5v4h4',
  folder: 'M3.5 6.5h6l2 2.5h9v10h-17z',
  paste: 'M6 5h12v15.5H6zM9.5 3.5h5v3h-5zM9 11h6M9 14.5h6',
  back: 'M14.5 5.5 8 12l6.5 6.5',
  next: 'M9.5 5.5 16 12l-6.5 6.5',
  up: 'M12 19V5.5M6 11l6-6 6 6',
  down: 'M12 5v13.5M6 13l6 6 6-6',
  close: 'M6 6l12 12M18 6 6 18',
  check: 'M5 12.5l4.5 4.5L19 7.5',
  alert: 'M12 4 21 19.5H3zM12 10v4.5M12 17v.4',
  more: 'M5.500 12h.01M12 12h.01M18.500 12h.01',
  save: 'M12 4v11M7 10.5l5 5 5-5M5 20h14',
  sort: 'M8 5v14M4.500 15.500 8 19l3.500-3.500M16 19V5M12.500 8.500 16 5l3.500 3.500'
};

function icon(name) {
  const svg = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
  svg.setAttribute('viewBox', '0 0 24 24');
  svg.setAttribute('aria-hidden', 'true');
  svg.setAttribute('class', name === 'more' ? 'icon dots' : 'icon');
  const path = document.createElementNS('http://www.w3.org/2000/svg', 'path');
  path.setAttribute('d', ICONS[name]);
  svg.append(path);
  return svg;
}

const count = (number, one, many = one + 's') => number.toLocaleString('en') + ' ' + (number === 1 ? one : many);

/** Milliseconds as "about 40 seconds" or "about 3 minutes". */
function duration(millis) {
  const seconds = Math.max(1, Math.round(millis / 1000));
  if (seconds < 55) return 'about ' + count(Math.ceil(seconds / 5) * 5, 'second');
  const minutes = Math.round(seconds / 60);
  if (minutes < 90) return 'about ' + count(Math.max(1, minutes), 'minute');
  return 'about ' + count(Math.round(minutes / 60), 'hour');
}

/** "7:41 AM", "tomorrow at 7:41 AM" or "Dec 26 at 7:41 AM". */
function clock(time) {
  const date = new Date(time);
  const text = date.toLocaleTimeString('en', { hour: 'numeric', minute: '2-digit' });
  const day = offset => new Date(Date.now() + offset * 86400000).toDateString();
  if (date.toDateString() === day(0)) return text;
  return (date.toDateString() === day(1) ? 'tomorrow' : date.toLocaleDateString('en', { month: 'short', day: 'numeric' })) + ' at ' + text;
}

/** Replaces children only when their description changed, so taps and scrolling are never interrupted. */
function refresh(parent, key, build) {
  const text = JSON.stringify(key);
  if (parent.dataset.key === text) return false;
  parent.dataset.key = text;
  parent.replaceChildren(...[build()].flat().filter(Boolean));
  return true;
}
