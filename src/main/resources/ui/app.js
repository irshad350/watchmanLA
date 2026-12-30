'use strict';
const main = document.getElementById('main');
const tip = document.getElementById('tip');

// --- helpers ---
/** Builds an element. Text always goes in as text nodes, so log content can never become markup. */
function h(tag, props, ...kids) {
  const e = document.createElement(tag);
  for (const [k, v] of Object.entries(props || {})) {
    if (v == null || v === false) continue;
    if (k.startsWith('on')) e.addEventListener(k.slice(2), v);
    else if (k === 'class') e.className = v;
    else if (k === 'style') Object.assign(e.style, v);
    else if (k in e && typeof v !== 'string') e[k] = v;
    else e.setAttribute(k, v);
  }
  e.append(...kids.flat(9).filter(x => x != null && x !== false));
  return e;
}
async function api(method, path, body) {
  let res;
  try {
    res = await fetch('/api' + path, { method, headers: { 'Content-Type': 'application/json' }, body: body === undefined ? undefined : JSON.stringify(body) });
  } catch (e) {
    document.getElementById('offline').hidden = false;
    throw new Error("Can't reach watchmanLA");
  }
  document.getElementById('offline').hidden = true;
  const data = await res.json();
  if (!res.ok) throw new Error(data.error || 'Something went wrong');
  return data;
}
const num = n => Number(n).toLocaleString();
const plural = (n, one, many) => `${num(n)} ${n === 1 ? one : many || one + 's'}`;
const time = ms => new Date(ms).toLocaleString(undefined, { month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit', second: '2-digit' });
function span(ms) {
  if (ms == null) return '–';
  if (ms < 1000) return ms + ' ms';
  if (ms < 60000) return (ms / 1000).toFixed(ms < 10000 ? 2 : 1).replace(/\.0+$/, '') + ' s';
  if (ms < 3600000) return (ms / 60000).toFixed(1).replace(/\.0$/, '') + ' min';
  return (ms / 3600000).toFixed(1).replace(/\.0$/, '') + ' h';
}
const file = p => p.split(/[\\/]/).pop();
const SEVERITY = { CRITICAL: ['critical', '!', 'Critical'], WARNING: ['warning', '!', 'Warning'], INFO: ['info', 'i', 'Info'] };
const state = (cls, icon, text) => h('span', { class: 'state ' + cls }, h('i', { 'aria-hidden': 'true' }, icon), text);
const severity = s => state(...SEVERITY[s]);
const REASON = { TIMEOUT: 'Ran out of time', RESTARTED: 'Next flow started first', SKIPPED: 'Missed a step' };
const outcome = f => f.status === 'COMPLETED' ? state('good', '✓', 'Completed') : state(SEVERITY[f.severity][0], SEVERITY[f.severity][1], REASON[f.reason]);

function table(heads, rows) {
  return h('div', { class: 'scroll' }, h('table', {},
    h('thead', {}, h('tr', {}, heads.map(x => h('th', { scope: 'col', class: x.startsWith('#') ? 'n' : null }, x.replace('#', ''))))),
    h('tbody', {}, rows)));
}
function row(href, ...cells) {
  return h('tr', { class: 'go', onclick: e => { if (!e.target.closest('a,button') && !String(getSelection())) location.hash = href; } }, cells);
}
function hover(el, text) {
  el.addEventListener('pointermove', e => {
    tip.textContent = text;
    tip.hidden = false;
    const x = Math.min(e.clientX + 12, innerWidth - tip.offsetWidth - 8);
    tip.style.left = x + 'px';
    tip.style.top = Math.max(4, e.clientY - 34) + 'px';
  });
  el.addEventListener('pointerleave', () => { tip.hidden = true; });
  return el;
}
/** Runs a button's action once at a time and shows a failure beside it. */
function busy(button, errorEl, fn) {
  return async e => {
    e?.preventDefault();
    if (button.disabled) return;
    button.disabled = true;
    errorEl.textContent = '';
    try { await fn(); } catch (err) { errorEl.textContent = err.message; } finally { button.disabled = false; }
  };
}
const errorLine = () => h('p', { class: 'error', role: 'alert' });

// --- routing ---
let refresh = null, visit = 0;
const ROUTES = [
  [/^\/?$/, overview], [/^\/sources$/, sources], [/^\/source\/(new|\d+)$/, sourceForm], [/^\/watch\/new$/, () => watchForm()],
  [/^\/watch\/(\d+)$/, watchPage], [/^\/watch\/(\d+)\/edit$/, watchForm], [/^\/flow\/(\d+)$/, flowPage], [/^\/settings$/, settings],
];
async function route() {
  const path = location.hash.slice(1).split('?')[0];
  refresh = null;
  tip.hidden = true;
  const mine = ++visit;
  document.querySelectorAll('[data-nav]').forEach(a => {
    const on = a.dataset.nav ? path.startsWith('/' + a.dataset.nav.replace(/s$/, '')) && !path.startsWith('/watch') : !/^\/(source|settings)/.test(path);
    on ? a.setAttribute('aria-current', 'page') : a.removeAttribute('aria-current');
  });
  const hit = ROUTES.map(([re, fn]) => [path.match(re), fn]).find(([m]) => m);
  try {
    if (!hit) throw new Error("That page doesn't exist");
    const page = await hit[1](...hit[0].slice(1));
    if (mine !== visit) return; // the user has moved on
    main.replaceChildren(...[page].flat());
    scrollTo(0, 0);
    main.focus({ preventScroll: true });
  } catch (e) {
    if (mine === visit) main.replaceChildren(h('h1', {}, e.message), h('p', {}, h('a', { href: '#/' }, 'Go to the overview')));
  }
}
addEventListener('hashchange', route);
setInterval(async () => {
  // Leave the page alone while someone is reading a selection or using a control inside it.
  if (!refresh || document.hidden || String(getSelection()) || (main.contains(document.activeElement) && document.activeElement !== main)) return;
  const mine = visit;
  try { const apply = await refresh(); if (mine === visit) apply(); } catch (e) { /* the offline notice covers this */ }
}, 3000);

// --- overview ---
async function overview() {
  const box = h('div');
  const draw = d => box.replaceChildren(...overviewBody(d));
  const [data, srcs] = await Promise.all([api('GET', '/overview'), api('GET', '/sources')]);
  if (!data.watches.length) {
    return h('div', { class: 'panel empty' }, h('h1', {}, 'Find the calls that never finished'),
      h('p', {}, srcs.length ? 'Your log source is ready. Now describe what should happen in it.'
        : 'Point watchmanLA at a log file, then describe what should happen in it. You’ll see which flows stop part way, and where.'),
      h('a', { class: 'button primary', href: srcs.length ? '#/watch/new' : '#/source/new' }, srcs.length ? 'Create a watch' : 'Add a log source'));
  }
  draw(data);
  refresh = async () => { const d = await api('GET', '/overview'); return () => draw(d); };
  return [h('div', { class: 'title' }, h('h1', {}, 'Overview')), box];
}
function watchState(w) {
  if (!w.enabled) return state('', '–', 'Paused');
  if (w.counters?.error) return state('critical', '!', 'Can’t read logs');
  if (!w.counters) return state('', '…', 'Starting');
  if (!w.counters.events) return state('warning', '!', w.counters.unparsed ? 'Format doesn’t fit' : 'No logs yet');
  return state('good', '✓', 'Watching');
}
function overviewBody(d) {
  return [
    h('section', { style: { marginTop: '16px' } }, h('h2', {}, 'Watches'),
      table(['Watch', 'Source', 'State', '#Found', '#Stopped part way', '#In progress', 'Latest'], d.watches.map(w => row(`#/watch/${w.id}`,
        h('td', {}, h('a', { href: `#/watch/${w.id}` }, w.name)), h('td', {}, w.source), h('td', {}, watchState(w)),
        h('td', { class: 'n' }, num(w.type === 'MATCH' ? w.matches : w.completed + w.incomplete)),
        h('td', { class: 'n' }, w.type === 'MATCH' ? '–' : num(w.incomplete)),
        h('td', { class: 'n' }, w.type === 'MATCH' ? '–' : num(w.open)),
        h('td', { class: 't' }, w.last ? time(w.last) : '–'))))),
    h('section', {}, h('h2', {}, 'Latest problems'), d.problems.length
      ? table(['Started', 'Watch', 'Flow', 'What happened', 'Severity'], d.problems.map(f => row(`#/flow/${f.id}`,
        h('td', { class: 't' }, h('a', { href: `#/flow/${f.id}` }, time(f.startedAt))), h('td', {}, f.watchName), h('td', {}, h('code', {}, f.key)),
        h('td', {}, f.message), h('td', {}, severity(f.severity)))))
      : h('p', { class: 'sub' }, 'Nothing has stopped part way.')),
  ];
}

// --- watch results ---
async function watchPage(id) {
  const LIMIT = 50;
  let detail = await api('GET', `/watches/${id}`);
  const seq = detail.watch.definition.type === 'SEQUENCE';
  const filter = { status: seq && detail.totals.incomplete ? 'INCOMPLETE' : '', q: '', offset: 0 };
  const list = () => api('GET', `/watches/${id}/${seq ? 'flows' : 'matches'}?limit=${LIMIT}&offset=${filter.offset}&status=${filter.status}&q=${encodeURIComponent(filter.q)}`);
  let items = await list();
  const stats = h('div'), results = h('div'), err = errorLine();
  const drawStats = () => stats.replaceChildren(...(seq ? sequenceStats(detail) : matchStats(detail)));
  const drawList = () => {
    const page = (label, delta, off) => h('button', { disabled: off, onclick: () => { filter.offset += delta; reload(); } }, label);
    results.replaceChildren(items.length ? (seq ? flowTable(items) : matchTable(items))
      : h('p', { class: 'sub' }, filter.q || filter.status ? 'Nothing matches these filters.' : 'Nothing found yet.'),
    filter.offset || items.length === LIMIT ? h('div', { class: 'actions', style: { marginTop: '12px' } },
      page('Newer', -LIMIT, !filter.offset), page('Older', LIMIT, items.length < LIMIT)) : '');
  };
  let request = 0;
  const reload = async () => {
    const mine = ++request;
    try { const got = await list(); if (mine === request) { items = got; drawList(); err.textContent = ''; } } catch (e) { err.textContent = e.message; }
  };
  let timer;
  const search = h('input', { type: 'search', placeholder: seq ? 'Search flows and their log lines' : 'Search log lines', 'aria-label': 'Search',
    oninput: e => { clearTimeout(timer); timer = setTimeout(() => { filter.q = e.target.value; filter.offset = 0; reload(); }, 250); } });
  const status = seq && h('select', { 'aria-label': 'Outcome', style: { width: 'auto' }, onchange: e => { filter.status = e.target.value; filter.offset = 0; reload(); } },
    [['', 'All outcomes'], ['INCOMPLETE', 'Stopped part way'], ['COMPLETED', 'Completed']].map(([v, t]) => h('option', { value: v, selected: v === filter.status }, t)));
  drawStats(); drawList();
  refresh = async () => {
    const mine = request;
    const [d, l] = await Promise.all([api('GET', `/watches/${id}`), list()]);
    return () => { detail = d; drawStats(); if (mine === request) { items = l; drawList(); } };
  };

  const w = detail.watch;
  const pause = h('button', {}, w.enabled ? 'Pause' : 'Resume');
  pause.onclick = busy(pause, err, async () => { await api('PUT', `/watches/${id}/enabled`, { enabled: !w.enabled }); route(); });
  const replay = h('button', {}, 'Read again from start');
  replay.onclick = busy(replay, err, async () => {
    if (!confirm(`Clear the results of “${w.name}” and read its logs again from the beginning?\n\nResults from logs that have since been deleted or expired can't be rebuilt.`)) return;
    await api('POST', `/watches/${id}/replay`); route();
  });
  return [
    h('div', { class: 'title' }, h('h1', {}, w.name), h('div', { class: 'actions' }, pause, replay, h('a', { class: 'button', href: `#/watch/${id}/edit` }, 'Edit'))),
    h('p', { class: 'sub' }, `${detail.source.name}, `, h('code', {}, detail.source.path)), err, stats,
    h('section', {}, h('h2', {}, seq ? 'Flows' : 'Matching entries'), h('div', { class: 'filters' }, search, status), results),
  ];
}
function notices(d) {
  const c = d.counters, out = [];
  if (!d.watch.enabled) out.push('This watch is paused. It will carry on from the same place when you resume it.');
  if (c?.error) out.push(`The logs can't be read: ${c.error}`);
  if (c && !c.events && !c.unparsed) out.push('No log entries have been read yet. Check the source if you expected some.');
  if (c && c.unparsed > c.events) out.push(['Most lines don’t fit this source’s log format, so they were ignored. ', h('a', { href: `#/source/${d.source.id}` }, 'Check the format')]);
  if (c?.withoutKey) out.push(`${plural(c.withoutKey, 'matching line')} had no ${d.watch.definition.groupBy}, so ${c.withoutKey === 1 ? 'it' : 'they'} couldn't be placed in a flow.`);
  return out.map(t => h('p', { class: 'notice' }, t));
}
const facts = list => h('dl', { class: 'facts' }, list.map(([k, v]) => h('div', {}, h('dt', {}, k), h('dd', {}, v))));
function sequenceStats(d) {
  const t = d.totals, all = t.completed + t.incomplete, started = d.steps[0].reached;
  return [...notices(d),
    facts([['Finished flows', num(all)], ['Stopped part way', all ? `${num(t.incomplete)} (${(100 * t.incomplete / all).toFixed(t.incomplete && t.incomplete / all < .1 ? 1 : 0)}%)` : '0'],
      ['In progress', num(t.open)], ['Typical time', span(d.p50)], ['Slowest 5% take over', span(d.p95)]]),
    started ? h('section', { class: 'panel' }, h('h2', {}, 'How far flows get'),
      h('div', { class: 'step head' }, h('span', {}, 'Step'), h('span', {}, 'Flows that reached it'), h('span', { class: 'n' }, 'Reached'), h('span', { class: 'n' }, 'Typical wait before it')),
      d.steps.map((s, i) => {
        const pct = 100 * s.reached / started;
        return hover(h('div', { class: 'step' }, h('span', { class: 'label' }, s.label),
          h('div', { class: 'track', 'aria-hidden': 'true' }, h('span', { class: 'hit', style: { width: pct + '%' } })),
          h('span', { class: 'n' }, `${num(s.reached)} (${pct > 99 && pct < 100 ? pct.toFixed(1) : Math.round(pct)}%)`),
          h('span', { class: 'n gap' }, i ? span(s.p50) : '')),
        i ? `${num(started - s.reached)} never got here. Wait from previous step: ${span(s.p50)} typical, ${span(s.p95)} at p95` : `${plural(started, 'flow')} started`);
      }), started >= d.sample ? h('p', { class: 'hint', style: { marginTop: '10px' } }, `Steps and times use the latest ${num(d.sample)} flows.`) : '') : ''];
}
function matchStats(d) {
  const max = Math.max(1, ...d.buckets.map(b => b.count));
  return [...notices(d),
    facts([['Matches', num(d.totals.matches)], ['Latest', d.totals.last ? time(d.totals.last) : '–']]),
    d.buckets.length ? h('section', { class: 'panel' }, h('h2', {}, `Matches per ${{ 1000: 'second', 60000: 'minute', 3600000: 'hour', 86400000: 'day', 604800000: 'week' }[d.bucketMs] || span(d.bucketMs)}`),
      h('p', { class: 'hint' }, `Busiest: ${num(max)}`),
      h('div', { class: 'bars', role: 'img', 'aria-label': `Matches over time, at most ${max} in one bar` },
        d.buckets.map(b => hover(h('div', {}, h('i', { style: { height: b.count ? `max(2px, ${100 * b.count / max}%)` : '0' } })), `${time(b.at)}: ${plural(b.count, 'match', 'matches')}`))),
      h('div', { class: 'axis', style: { maxWidth: d.buckets.length * 30 + 'px' } }, h('span', {}, time(d.buckets[0].at)), d.buckets.length > 9 ? h('span', {}, time(d.buckets.at(-1).at)) : ''),
      d.totals.matches > d.sample ? h('p', { class: 'hint' }, `Based on the latest ${num(d.sample)} matches.`) : '') : '',
    d.top.length ? h('section', { class: 'panel' }, h('h2', {}, 'Most common values'), h('div', { class: 'columns' }, d.top.map(t => h('div', {},
      h('h3', {}, t.field), t.distinct > 1 && t.values[0].count === 1 ? h('p', { class: 'hint' }, `${num(t.distinct)} values, all different`) : h('ol', {}, t.values.map(v => h('li', {}, h('code', {}, v.value || '(empty)'), h('span', {}, num(v.count))))),
      t.distinct > t.values.length && t.values[0].count > 1 ? h('p', { class: 'hint' }, `and ${num(t.distinct - t.values.length)} more`) : '')))) : ''];
}
const flowTable = items => table(['Started', 'Flow', 'Outcome', 'What happened', '#Took'], items.map(f => row(`#/flow/${f.id}`,
  h('td', { class: 't' }, h('a', { href: `#/flow/${f.id}` }, time(f.startedAt))), h('td', {}, h('code', {}, f.key)), h('td', {}, outcome(f)),
  h('td', {}, f.message || 'Every step appeared'), h('td', { class: 'n' }, span(f.durationMs)))));
const matchTable = items => table(['Time', 'Entry', 'From'], items.map(m => h('tr', {}, h('td', { class: 't' }, time(m.at)),
  h('td', {}, h('pre', { style: { margin: 0, whiteSpace: 'pre-wrap', overflowWrap: 'anywhere' } }, m.line)), h('td', { title: m.instance }, file(m.instance)))));

async function flowPage(id) {
  const f = await api('GET', `/flows/${id}`);
  const at = new Map(f.steps.map(s => [s.index, s.at]));
  let before = f.startedAt;
  return [
    h('p', { class: 'sub' }, h('a', { href: `#/watch/${f.watchId}` }, f.watchName)),
    h('div', { class: 'title' }, h('h1', {}, f.message || 'Completed')), f.message ? outcome(f) : '',
    facts([['Flow', h('code', {}, f.key)], ['Started', time(f.startedAt)], ['Took', span(f.durationMs)]]),
    f.labels ? h('section', {}, h('h2', {}, 'Steps'), h('ol', { class: 'timeline panel' }, f.labels.map((l, i) => {
      const seen = at.get(i), wait = seen == null ? null : seen - before;
      if (seen != null) before = seen;
      return h('li', { class: seen == null ? 'off' : null }, state(seen == null ? 'critical' : 'good', seen == null ? '×' : '✓', ''), h('span', {}, l),
        h('span', {}, seen == null ? 'Never appeared' : i ? '+' + span(Math.max(0, wait)) : 'Start'));
    }))) : h('p', { class: 'notice' }, 'The watch has been edited since, so this flow’s original steps aren’t shown.'),
    h('section', {}, h('h2', {}, 'Log lines'), h('pre', { class: 'lines' }, f.lines.join('\n')),
      f.droppedLines ? h('p', { class: 'hint' }, `${plural(f.droppedLines, 'more line')} not kept.`) : '', h('p', { class: 'hint' }, f.instance)),
  ];
}

// --- sources ---
async function sources() {
  const list = await api('GET', '/sources');
  return [h('div', { class: 'title' }, h('h1', {}, 'Log sources'), h('a', { class: 'button', href: '#/source/new' }, 'Add a log source')),
    list.length ? table(['Name', 'Reads', 'Format'], list.map(s => row(`#/source/${s.id}`, h('td', {}, h('a', { href: `#/source/${s.id}` }, s.name)),
      h('td', {}, s.type === 'KAFKA' ? ['Kafka topic ', h('code', {}, s.path), ' on ', h('code', {}, s.brokers)] : h('code', {}, s.path)), h('td', {}, s.format ? h('code', {}, s.format) : 'Whole line'))))
      : h('p', { class: 'sub' }, 'No log sources yet. Add one to start watching.')];
}
async function sourceForm(id) {
  const editing = id !== 'new';
  const s = editing ? (await api('GET', '/sources')).find(x => x.id === +id) : { name: '', type: 'FILE', path: '', format: '', brokers: '', settingsFile: '' };
  if (!s) throw new Error('That source no longer exists');
  const name = h('input', { type: 'text', id: 'name', value: s.name, placeholder: 'order-api', autocomplete: 'off' });
  const mono = (iid, value, placeholder) => h('input', { type: 'text', id: iid, class: 'mono', value, placeholder, spellcheck: 'false', autocomplete: 'off' });
  const path = mono('path', s.type === 'FILE' ? s.path : '', '/var/log/order-api/*.log');
  const brokers = mono('brokers', s.brokers, 'localhost:9092'), topic = mono('topic', s.type === 'KAFKA' ? s.path : '', 'order-api-logs');
  const settingsFile = mono('settingsFile', s.settingsFile, '/etc/watchman-la/kafka.properties');
  const kind = v => h('input', { type: 'radio', name: 'type', value: v, checked: s.type === v, onchange: () => { show(); preview(); } });
  const isFile = kind('FILE'), isKafka = kind('KAFKA');
  const body = () => ({ name: name.value, type: isKafka.checked ? 'KAFKA' : 'FILE', path: isKafka.checked ? topic.value : path.value,
    brokers: brokers.value, settingsFile: settingsFile.value, format: format.value });
  const ready = () => isKafka.checked ? brokers.value.trim() && topic.value.trim() : path.value.trim();
  const format = h('input', { type: 'text', id: 'format', class: 'mono', value: s.format, placeholder: '{timestamp} - {thread} - {class} - {message}', spellcheck: 'false', autocomplete: 'off' });
  const out = h('div', { class: 'preview', 'aria-live': 'polite' }), err = errorLine();
  let touched = !!s.format, seq = 0, timer;
  async function preview() {
    const mine = ++seq;
    if (!ready()) { out.replaceChildren(); return; }
    try {
      let p = await api('POST', '/preview', body());
      if (mine !== seq) return;
      if (!touched && p.suggested && !format.value) {
        format.value = p.suggested;
        p = await api('POST', '/preview', body());
        if (mine !== seq) return;
      }
      out.replaceChildren(...previewBody(p));
    } catch (e) { if (mine === seq) out.replaceChildren(h('p', { class: 'error' }, e.message)); }
  }
  function previewBody(p) {
    const kafka = isKafka.checked;
    if (!kafka && !p.fileCount) return [h('p', { class: 'notice' }, 'No files match this path yet. You can still save it; files are picked up when they appear.')];
    const good = p.lines.filter(l => l.fields).length, bad = p.lines.filter(l => !l.fields && !l.continuation).length;
    const cols = [...new Set(p.lines.flatMap(l => l.fields ? Object.keys(l.fields) : []))];
    const use = p.suggested && p.suggested !== format.value.trim() && h('p', { class: 'hint', style: { marginTop: '8px' } }, 'This looks like a better fit: ',
      h('button', { type: 'button', class: 'link mono', onclick: () => { format.value = p.suggested; preview(); } }, p.suggested));
    return [h('p', { class: 'hint', style: { margin: '0 0 8px' } }, kafka ? 'Connected. ' : `${plural(p.fileCount, 'file')} found. `, !p.lines.length ? (kafka ? 'The topic is empty.' : 'The newest one is empty.') : good ? `This is how the latest ${kafka ? 'records' : 'lines of the newest one'} read${bad ? `; ${plural(bad, 'line')} didn’t fit` : ''}.` : `None of the latest ${kafka ? 'records' : 'lines'} fit this format.`),
      p.lines.length ? h('div', { class: 'scroll' }, h('table', {}, cols.length ? h('thead', {}, h('tr', {}, cols.map(c => h('th', { scope: 'col' }, c)))) : '',
        h('tbody', {}, p.lines.map(l => h('tr', {}, l.fields ? cols.map(c => h('td', {}, l.fields[c])) : h('td', { colSpan: cols.length || 1, style: { color: 'var(--muted)' } }, (l.continuation ? '↳ ' : '× ') + l.raw)))))) : '',
      !good || bad ? use : ''];
  }
  const later = () => { clearTimeout(timer); timer = setTimeout(preview, 350); };
  path.oninput = brokers.oninput = topic.oninput = settingsFile.oninput = later;
  format.oninput = () => { touched = true; later(); };
  const field = (label, input, hint) => h('div', { class: 'field' }, h('label', { for: input.id }, label), input, hint && h('p', { class: 'hint' }, hint));
  const filePart = h('div', {}, field('Log file', path, 'Use * to cover several files, including rotated ones. Compressed files are skipped.'));
  const kafkaPart = h('div', {}, field('Kafka servers', brokers, 'Separate several with commas.'), field('Topic', topic, 'One log entry per record. Each watch reads the whole topic and commits nothing to Kafka.'),
    field('Settings file (optional)', settingsFile, 'A Kafka client properties file on the watchmanLA machine, for TLS or a login. Passwords stay in the file.'));
  function show() { filePart.hidden = !isFile.checked; kafkaPart.hidden = !isKafka.checked; }
  show();
  if (editing) preview();
  const save = h('button', { class: 'primary' }, editing ? 'Save changes' : 'Add source');
  const del = editing && h('button', { type: 'button', class: 'danger' }, 'Delete source');
  if (del) del.onclick = busy(del, err, async () => { if (confirm(`Delete “${s.name}”? The logs themselves aren't touched.`)) { await api('DELETE', `/sources/${id}`); location.hash = '#/sources'; } });
  const form = h('form', {},
    h('div', { class: 'field' }, h('label', { for: 'name' }, 'Name'), name),
    h('fieldset', { class: 'field' }, h('legend', {}, 'Read from'), h('div', { class: 'choices' },
      h('label', { class: 'choice' }, isFile, h('span', {}, h('b', {}, 'Log files'))), h('label', { class: 'choice' }, isKafka, h('span', {}, h('b', {}, 'A Kafka topic'))))),
    filePart, kafkaPart,
    h('div', { class: 'field' }, h('label', { for: 'format' }, 'Log format'), format,
      h('p', { class: 'hint' }, 'Write one line of your log with {timestamp}, {thread}, {level}, {class} and {message} in place of the values. You can add your own, such as {traceId}. Leave it empty to treat each line as a message.'), out),
    err, h('div', { class: 'actions' }, save, h('a', { class: 'button', href: '#/sources' }, 'Cancel'), del));
  form.onsubmit = busy(save, err, async () => {
    await api(editing ? 'PUT' : 'POST', '/sources' + (editing ? '/' + id : ''), body());
    location.hash = editing || (await api('GET', '/overview')).watches.length ? '#/sources' : '#/watch/new';
  });
  return [h('div', { class: 'title', style: { marginBottom: '20px' } }, h('h1', {}, editing ? s.name : 'Add a log source')), form];
}

// --- watch form ---
async function watchForm(id) {
  const srcs = await api('GET', '/sources');
  if (!srcs.length) return h('div', { class: 'panel empty' }, h('h1', {}, 'Add a log source first'), h('p', {}, 'A watch needs logs to read.'), h('a', { class: 'button primary', href: '#/source/new' }, 'Add a log source'));
  const old = id ? (await api('GET', `/watches/${id}`)).watch : null;
  const d = old?.definition || { type: 'SEQUENCE', groupBy: '', start: '', steps: [''], end: '', withinMs: 10000, severity: 'WARNING', message: '', pattern: '' };
  const input = (iid, value, placeholder, mono) => h('input', { type: 'text', id: iid, value: value || '', placeholder: placeholder || '', class: mono ? 'mono' : null, spellcheck: 'false', autocomplete: 'off' });
  const name = input('name', old?.name, 'Create order call');
  const source = h('select', { id: 'source' }, srcs.map(s => h('option', { value: String(s.id), selected: s.id === old?.sourceId }, s.name)));
  const type = v => h('input', { type: 'radio', name: 'type', value: v, checked: d.type === v, onchange: show });
  const seqType = type('SEQUENCE'), matchType = type('MATCH');
  const groupBy = input('groupBy', d.groupBy, 'thread', true); groupBy.setAttribute('list', 'fields');
  const fields = h('datalist', { id: 'fields' });
  const start = input('start', d.start, 'Received POST /orders', true), end = input('end', d.end, 'Response sent', true);
  const pattern = input('pattern', d.pattern, 'NullPointerException', true);
  const message = input('message', d.message, "Order call on {thread} stopped after '{lastStep}'");
  const unit = d.withinMs % 3600000 === 0 ? 3600000 : d.withinMs % 60000 === 0 ? 60000 : d.withinMs % 1000 === 0 ? 1000 : 1;
  const within = h('input', { type: 'number', id: 'within', min: '1', value: String((d.withinMs || 10000) / unit) });
  const units = h('select', { 'aria-label': 'Unit' }, [[1, 'milliseconds'], [1000, 'seconds'], [60000, 'minutes'], [3600000, 'hours']].map(([v, t]) => h('option', { value: String(v), selected: v === unit }, t)));
  const sev = h('select', { id: 'severity', style: { width: 'auto' } }, Object.entries(SEVERITY).map(([k, v]) => h('option', { value: k, selected: k === d.severity }, v[2])));
  const existing = h('input', { type: 'checkbox', checked: true });
  let steps = (d.steps?.length ? d.steps : old ? [] : ['']).map(v => input(null, v, 'Order validated', true));
  const path = h('ol', { class: 'path' });
  const add = h('button', { type: 'button', onclick: () => { const s = input(null, '', '', true); steps.push(s); drawSteps(); s.focus(); } }, 'Add a step');
  function drawSteps() {
    start.id = 'start'; end.id = 'end';
    path.replaceChildren(h('li', {}, h('label', { for: 'start' }, 'Starts with'), start, h('span', { class: 'remove' })),
      ...steps.map((s, i) => { s.id = 'step' + i; return h('li', {}, h('label', { for: s.id }, 'Then'), s, h('button', { type: 'button', class: 'remove', 'aria-label': `Remove step ${i + 1}`, onclick: () => { steps.splice(i, 1); drawSteps(); add.focus(); } }, 'Remove')); }),
      h('li', {}, h('label', { for: 'end' }, 'Ends with'), end, h('span', { class: 'remove' })));
  }
  drawSteps();
  const seqPart = h('div', {},
    h('div', { class: 'field' }, h('label', { for: 'groupBy' }, 'Follow each'), groupBy, fields,
      h('p', { class: 'hint' }, 'Lines with the same value belong to one flow. Use thread when one thread handles a whole request. If work moves between threads, use an ID such as traceId or orderId, and capture it in every message below, like: order={orderId}')),
    h('fieldset', { class: 'field' }, h('legend', {}, 'What should happen, in order'), path, add,
      h('p', { class: 'hint' }, 'Part of the message is enough. {name} captures a value, and regex: at the start switches to a regular expression.')),
    h('div', { class: 'field' }, h('label', { for: 'within' }, 'Finished within'), h('div', { class: 'row' }, within, units)),
    h('div', { class: 'field' }, h('label', { for: 'message' }, 'Message when it doesn’t finish'), message,
      h('p', { class: 'hint' }, 'Optional. You can use {lastStep}, {missingStep} and any captured value.')),
    h('div', { class: 'field' }, h('label', { for: 'severity' }, 'Severity'), sev));
  const matchPart = h('div', { class: 'field' }, h('label', { for: 'pattern' }, 'Message contains'), pattern,
    h('p', { class: 'hint' }, 'Put {name} where a value appears to count its most common values, like: Payment failed for {customerId}. Start with regex: to use a regular expression. Stack traces are searched too.'));
  function show() { seqPart.hidden = !seqType.checked; matchPart.hidden = seqType.checked; }
  function suggest() {
    const f = srcs.find(s => s.id === +source.value).format, names = [...f.matchAll(/\{([a-zA-Z][a-zA-Z0-9]*)\}/g)].map(m => m[1]).filter(n => !['timestamp', 'message', 'level', 'class'].includes(n));
    fields.replaceChildren(...names.map(n => h('option', { value: n })));
    if (!groupBy.value && names.includes('thread')) groupBy.value = 'thread';
  }
  source.onchange = suggest; suggest(); show();
  const body = () => ({ name: name.value, sourceId: +source.value, includeExisting: existing.checked, definition: seqType.checked
    ? { type: 'SEQUENCE', groupBy: groupBy.value, start: start.value, steps: steps.map(s => s.value), end: end.value, withinMs: Math.round(within.value * units.value), message: message.value, severity: sev.value }
    : { type: 'MATCH', pattern: pattern.value } });
  const err = errorLine(), out = h('div', { 'aria-live': 'polite' });
  const save = h('button', { class: 'primary' }, old ? 'Save changes' : 'Create watch');
  const test = h('button', { type: 'button' }, 'Try on existing logs');
  test.onclick = busy(test, err, async () => { out.replaceChildren(h('p', { class: 'sub' }, 'Reading logs…')); try { out.replaceChildren(testResult(await api('POST', '/watches/test', body()))); } catch (e) { out.replaceChildren(); throw e; } });
  const del = old && h('button', { type: 'button', class: 'danger' }, 'Delete watch');
  if (del) del.onclick = busy(del, err, async () => { if (confirm(`Delete “${old.name}” and all its results?`)) { await api('DELETE', `/watches/${id}`); location.hash = '#/'; } });
  const form = h('form', {},
    h('div', { class: 'field' }, h('label', { for: 'name' }, 'Name'), name),
    h('div', { class: 'field' }, h('label', { for: 'source' }, 'Log source'), source),
    h('fieldset', { class: 'field' }, h('legend', {}, 'Watch for'), h('div', { class: 'choices' },
      h('label', { class: 'choice' }, seqType, h('span', {}, h('b', {}, 'A flow that should finish'), h('small', {}, 'Steps in order, such as one API call. Reports any that stop part way.'))),
      h('label', { class: 'choice' }, matchType, h('span', {}, h('b', {}, 'A message that appears'), h('small', {}, 'Counts matches and the values inside them.'))))),
    seqPart, matchPart,
    old ? h('p', { class: 'hint', style: { marginBottom: '18px' } }, 'If you change what to look for, results start fresh from new log lines. To cover older logs too, use “Read again from start” on the watch.')
      : h('label', { class: 'field check' }, existing, h('span', {}, 'Include logs already there', h('small', {}, 'Turn this off to only watch new lines.'))),
    err, h('div', { class: 'actions' }, save, test, h('a', { class: 'button', href: id ? `#/watch/${id}` : '#/' }, 'Cancel'), del), h('section', {}, out));
  form.onsubmit = busy(save, err, async () => {
    const r = await api(old ? 'PUT' : 'POST', '/watches' + (old ? '/' + id : ''), body());
    location.hash = `#/watch/${old ? id : r.id}`;
  });
  return [h('div', { class: 'title', style: { marginBottom: '20px' } }, h('h1', {}, old ? `Edit ${old.name}` : 'New watch')), form];
}
function testResult(r) {
  const seq = r.completed + r.incomplete + r.open;
  const kids = [h('h2', {}, 'On existing logs'), h('p', { class: 'sub' }, `Read ${plural(r.events, 'entry', 'entries')}${r.truncated ? ' (stopped at 64 MB)' : ''}${r.unparsed ? `; ${plural(r.unparsed, 'line')} didn’t fit the log format` : ''}. Nothing was saved.`)];
  if (r.matches) kids.push(facts([['Matches', num(r.matches)]]), h('pre', { class: 'lines', style: { marginTop: '16px' } }, r.recentMatches.map(m => m.line).join('\n')));
  else if (seq) kids.push(facts([['Completed', num(r.completed)], ['Stopped part way', num(r.incomplete)], ['Still open at the end', num(r.open)]]),
    r.problems.length ? h('div', { style: { marginTop: '16px' } }, table(['Started', 'Flow', 'What happened'], r.problems.map(f => h('tr', {}, h('td', { class: 't' }, time(f.startedAt)), h('td', {}, h('code', {}, f.key)), h('td', {}, f.message))))) : '');
  else kids.push(h('p', { class: 'notice' }, 'This watch found nothing in the existing logs. Check the wording against a real log line.'));
  return h('div', { class: 'panel' }, kids);
}

// --- settings ---
async function settings() {
  const s = await api('GET', '/settings');
  const days = h('input', { type: 'number', id: 'days', min: '1', max: '3650', value: String(s.retentionDays) });
  const poll = h('input', { type: 'number', id: 'poll', min: '200', max: '60000', step: '100', value: String(s.pollMs) });
  const err = errorLine(), done = h('span', { role: 'status', class: 'sub' }), save = h('button', { class: 'primary' }, 'Save settings');
  const form = h('form', {},
    h('div', { class: 'field' }, h('label', { for: 'days' }, 'Keep results for'), h('div', { class: 'row' }, days, 'days'), h('p', { class: 'hint' }, 'Older flows and matches are deleted from the database. Your logs aren’t touched.')),
    h('div', { class: 'field' }, h('label', { for: 'poll' }, 'Check logs every'), h('div', { class: 'row' }, poll, 'milliseconds')),
    err, h('div', { class: 'actions' }, save, done));
  form.oninput = () => { done.textContent = ''; };
  form.onsubmit = busy(save, err, async () => { await api('PUT', '/settings', { retentionDays: +days.value, pollMs: +poll.value }); done.textContent = 'Settings saved'; });
  return [h('div', { class: 'title', style: { marginBottom: '20px' } }, h('h1', {}, 'Settings')), form];
}
route();
