// Runs the real app over the dummy logs and saves screenshots and a results table.
//   ./mvnw package && node evidence/capture.js <work-dir>
// Needs puppeteer-core (set PUPPETEER to its path if it isn't installed here) and Google Chrome.
// Kafka, PostgreSQL and MySQL screenshots are taken when KAFKA_BROKERS, KAFKA_BIN, PG_URL and MYSQL_URL are set.
const fs = require('fs'), path = require('path'), { spawn, execFileSync } = require('child_process');
const puppeteer = require(process.env.PUPPETEER || 'puppeteer-core');
const HERE = __dirname, ROOT = path.dirname(HERE), SHOTS = path.join(HERE, 'screenshots');
const WORK = path.resolve(process.argv[2] || fs.mkdtempSync(path.join(require('os').tmpdir(), 'wla-')));
const JAR = path.join(ROOT, 'target/watchman-la.jar');
const DASH = '{timestamp} - {thread} - {class} - {message}';
const sleep = ms => new Promise(r => setTimeout(r, ms));
const rows = [], problems = [];
let app, browser, page, base = 'http://localhost:7401';

async function start(port = 7401, extra = ['--data', 'data/w.db'], env = {}) {
  base = 'http://localhost:' + port;
  const child = spawn('java', ['-jar', JAR, '--port', String(port), ...extra], { cwd: WORK, env: { ...process.env, ...env } });
  let out = '';
  child.stdout.on('data', d => out += d); child.stderr.on('data', d => out += d);
  child.log = () => out;
  for (let i = 0; i < 100; i++) { try { await api('GET', '/settings'); return child; } catch (e) { await sleep(200); } }
  throw new Error('App did not start: ' + out);
}
const stop = child => new Promise(r => { child.on('exit', r); child.kill(); });
async function api(method, p, body) {
  const res = await fetch(base + '/api' + p, { method, headers: { 'Content-Type': 'application/json' }, body: body && JSON.stringify(body) });
  const data = await res.json();
  if (!res.ok) throw new Error(data.error);
  return data;
}
async function until(what, test) {
  for (let i = 0; i < 120; i++) { if (await test()) return; await sleep(250); }
  problems.push('Timed out waiting for ' + what);
}
async function open(hash) {
  await page.goto('about:blank');
  await page.goto(base + '/#' + hash);
  await sleep(700);
}
async function shot(name, full = true) { await page.screenshot({ path: path.join(SHOTS, name + '.png'), fullPage: full }); }
const click = text => page.evaluate(t => [...document.querySelectorAll('button,a.button')].find(x => x.textContent.trim() === t).click(), text);
const totals = async id => (await api('GET', '/watches/' + id)).totals;
const summary = t => t.matches !== undefined ? `${t.matches} matches` : `${t.completed} completed, ${t.incomplete} stopped, ${t.open} open`;
function record(id, title, expected, actual, shots) {
  const ok = expected === actual;
  if (!ok) problems.push(`${id}: expected "${expected}", got "${actual}"`);
  rows.push({ id, title, expected, actual, ok, shots });
  console.log(ok ? 'ok ' : 'XX ', id, actual);
}
async function newWatch(name, file, watch, format = DASH, includeExisting = true, extra = {}) {
  const s = await api('POST', '/sources', { name, path: file, format, ...extra });
  return (await api('POST', '/watches', { name, sourceId: s.id, includeExisting, definition: watch })).id;
}
const FLOW = { type: 'SEQUENCE', groupBy: 'thread', start: 'Received POST /orders', steps: ['Order validated', 'Payment charged'], end: 'Response sent', withinMs: 10000 };
const stamp = ms => { const d = new Date(ms - new Date().getTimezoneOffset() * 60000).toISOString(); return d.slice(0, 10) + ' ' + d.slice(11, 23).replace('.', ','); };
const liveLine = (thread, msg, ago = 0) => `${stamp(Date.now() - ago)} - ${thread} - c.a.OrderService - ${msg}\n`;
const liveCall = (thread, steps = 4) => ['Received POST /orders', 'Order validated', 'Payment charged', 'Response sent'].slice(0, steps).map((m, i) => liveLine(thread, m, 400 - i * 100)).join('');
const append = (f, text) => fs.appendFileSync(path.join(WORK, f), text);

async function scenarios() {
  const list = JSON.parse(fs.readFileSync(path.join(HERE, 'scenarios.json')));
  for (const s of list) {
    const id = await newWatch(`${s.id} ${s.title}`, s.path, s.watch, s.format);
    s.watchId = id;
  }
  await until('all scenarios to be read', async () => (await api('GET', '/overview')).watches.every(w => w.counters));
  await sleep(3000);
  for (const s of list) {
    const e = s.expect, t = await totals(s.watchId), name = s.id.toLowerCase();
    const expected = e.matches !== undefined ? `${e.matches} matches` : `${e.completed} completed, ${e.incomplete} stopped, 0 open`;
    await open('/watch/' + s.watchId);
    if (s.watch.type === 'SEQUENCE') await page.select('select[aria-label=Outcome]', '').then(() => sleep(400));
    await shot(name);
    const shots = [name];
    if (e.incomplete) {
      const [bad] = await api('GET', `/watches/${s.watchId}/flows?status=INCOMPLETE`);
      await open('/flow/' + bad.id);
      await shot(name + '-failed-call');
      shots.push(name + '-failed-call');
    }
    record(s.id, s.title, expected, summary(t), shots);
  }
  await open('/'); await shot('all-scenarios-overview');
  await page.emulateMediaFeatures([{ name: 'prefers-color-scheme', value: 'dark' }]);
  await shot('ui-dark-mode', false);
  await page.emulateMediaFeatures([]);
  await page.setViewport({ width: 390, height: 844 });
  await open('/watch/' + list[1].watchId); await shot('ui-phone', false);
  await page.setViewport({ width: 1100, height: 800 });
  return list;
}

async function forms() {
  await open('/source/new');
  await page.type('#name', 'form-demo'); await page.type('#path', 'logs/s01-all-complete.log');
  await sleep(1500); await shot('ui-source-preview');
  await open('/source/new');
  await click('Add source'); await sleep(500); await shot('ui-source-error');
  await open('/watch/new');
  await page.type('#name', 'Tried before saving'); await page.select('#source', String((await api('GET', '/sources')).find(s => s.name.startsWith('S02')).id));
  await page.type('#start', 'Received POST /orders'); await page.type('#step0', 'Order validated'); await page.type('#end', 'Response sent');
  await click('Try on existing logs'); await sleep(1500); await shot('ui-try-before-saving');
  record('U01', 'Try a watch on existing logs without saving', 'not saved', (await api('GET', '/overview')).watches.some(w => w.name === 'Tried before saving') ? 'saved' : 'not saved', ['ui-try-before-saving']);
  await click('Create watch'); await sleep(300);
  await open('/watch/new'); await click('Create watch'); await sleep(500); await shot('ui-watch-error');
  await open('/settings'); await shot('ui-settings', false);
  const s01 = (await api('GET', '/overview')).watches.find(w => w.name.startsWith('S02'));
  await open('/watch/' + s01.id);
  await page.type('input[type=search]', '202'); await sleep(1000); await shot('ui-search');
  await open('/sources'); await shot('ui-sources');
}

async function runtime() {
  // Lines written while the app is watching.
  fs.writeFileSync(path.join(WORK, 'logs/live.log'), liveCall('exec-1'));
  let id = await newWatch('R01 Live logging', 'logs/live.log', FLOW);
  await until('first call', async () => (await totals(id)).completed === 1);
  await open('/watch/' + id); await shot('r01-before', false);
  append('logs/live.log', liveCall('exec-2') + liveCall('exec-3', 2));
  await until('call in progress', async () => (await totals(id)).open === 1);
  await open('/watch/' + id); await shot('r01-in-progress', false);
  await until('time limit', async () => (await totals(id)).incomplete === 1);
  await open('/watch/' + id); await shot('r01-timed-out', false);
  record('R01', 'New lines are picked up; a silent call times out', '2 completed, 1 stopped, 0 open', summary(await totals(id)), ['r01-before', 'r01-in-progress', 'r01-timed-out']);

  // Rotation in the middle of a call.
  fs.writeFileSync(path.join(WORK, 'logs/rotate.log'), liveLine('exec-1', 'Received POST /orders'));
  id = await newWatch('R02 Log rotation', 'logs/rotate.log', FLOW);
  await until('start of call', async () => (await totals(id)).open === 1);
  append('logs/rotate.log', liveLine('exec-1', 'Order validated'));
  fs.renameSync(path.join(WORK, 'logs/rotate.log'), path.join(WORK, 'logs/rotate.log.1'));
  fs.writeFileSync(path.join(WORK, 'logs/rotate.log'), liveLine('exec-1', 'Payment charged') + liveLine('exec-1', 'Response sent'));
  await until('rotated call', async () => (await totals(id)).completed === 1);
  await open('/flow/' + (await api('GET', `/watches/${id}/flows`))[0].id); await shot('r02-rotation');
  record('R02', 'A call split by log rotation', '1 completed, 0 stopped, 0 open', summary(await totals(id)), ['r02-rotation']);

  // Stop the app part way through a call.
  fs.writeFileSync(path.join(WORK, 'logs/restart.log'), liveLine('exec-1', 'Received POST /orders') + liveLine('exec-1', 'Order validated'));
  id = await newWatch('R03 Restart', 'logs/restart.log', { ...FLOW, withinMs: 120000 });
  await until('open call', async () => (await totals(id)).open === 1);
  await sleep(1500);
  await open('/watch/' + id); await shot('r03-before-restart', false);
  await stop(app);
  append('logs/restart.log', liveLine('exec-1', 'Payment charged') + liveLine('exec-1', 'Response sent'));
  app = await start();
  await until('call after restart', async () => (await totals(id)).completed === 1);
  await open('/watch/' + id); await shot('r03-after-restart', false);
  record('R03', 'An unfinished call survives an app restart', '1 completed, 0 stopped, 0 open', summary(await totals(id)), ['r03-before-restart', 'r03-after-restart']);

  // Only new lines, pause and resume, then read again from the start.
  fs.writeFileSync(path.join(WORK, 'logs/control.log'), liveCall('exec-1'));
  id = await newWatch('R04 New lines only', 'logs/control.log', FLOW, DASH, false);
  await sleep(2000);
  const skipped = summary(await totals(id));
  record('R04', '"Include logs already there" turned off', '0 completed, 0 stopped, 0 open', skipped, []);
  await api('PUT', `/watches/${id}/enabled`, { enabled: false });
  append('logs/control.log', liveCall('exec-2'));
  await sleep(2000);
  await open('/watch/' + id); await shot('r05-paused', false);
  record('R05', 'A paused watch reads nothing', '0 completed, 0 stopped, 0 open', summary(await totals(id)), ['r05-paused']);
  await api('PUT', `/watches/${id}/enabled`, { enabled: true });
  await until('resume', async () => (await totals(id)).completed === 1);
  record('R06', 'Resuming carries on from the same place', '1 completed, 0 stopped, 0 open', summary(await totals(id)), []);
  await api('POST', `/watches/${id}/replay`, {});
  await until('replay', async () => (await totals(id)).completed === 2);
  await open('/watch/' + id); await shot('r07-read-again', false);
  record('R07', 'Read again from start', '2 completed, 0 stopped, 0 open', summary(await totals(id)), ['r07-read-again']);
}

const kafkaTool = (tool, args, input) => execFileSync(path.join(process.env.KAFKA_BIN, tool), ['--bootstrap-server', process.env.KAFKA_BROKERS, ...args], { input, stdio: ['pipe', 'pipe', 'ignore'] });
async function kafka() {
  const topic = 'evidence-orders-' + Date.now();
  kafkaTool('kafka-topics.sh', ['--create', '--topic', topic, '--partitions', '3']);
  // Two servers share the thread name exec-1; the key spreads records over partitions; server b's second call dies.
  const records = [];
  const msgs = ['Received POST /orders', 'Order validated', 'Payment charged', 'Response sent'];
  for (let call = 0; call < 2; call++) for (const [n, m] of msgs.entries()) for (const server of ['server-a', 'server-b']) {
    if (server === 'server-b' && call === 1 && n > 1) continue;
    records.push(`instance:${server}\tkey-${n}\t2026-12-30 10:0${call}:0${n},000 - exec-1 - c.a.OrderService - ${m}`);
  }
  fs.writeFileSync(path.join(WORK, 'logs/kafka-records.txt'), records.join('\n') + '\n');
  fs.copyFileSync(path.join(WORK, 'logs/kafka-records.txt'), path.join(HERE, 'logs/kafka-records.txt'));
  kafkaTool('kafka-console-producer.sh', ['--topic', topic, '--property', 'parse.headers=true', '--property', 'parse.key=true'], records.join('\n') + '\n');
  const extra = { type: 'KAFKA', brokers: process.env.KAFKA_BROKERS };
  await open('/source/new');
  await page.click('[value=KAFKA]'); await page.type('#name', 'preview'); await page.type('#brokers', process.env.KAFKA_BROKERS); await page.type('#topic', topic);
  await sleep(4000); await shot('k01-kafka-source');
  const id = await newWatch('K01 Kafka topic', topic, FLOW, DASH, true, extra);
  await until('kafka flows', async () => { const t = await totals(id); return t.completed + t.incomplete === 4; });
  await open('/watch/' + id); await page.select('select[aria-label=Outcome]', ''); await sleep(500); await shot('k01-kafka-results');
  record('K01', 'Kafka: 3 partitions, two servers with the same thread name', '3 completed, 1 stopped, 0 open', summary(await totals(id)), ['k01-kafka-source', 'k01-kafka-results']);
  await open('/source/new');
  await page.click('[value=KAFKA]'); await page.type('#brokers', process.env.KAFKA_BROKERS); await page.type('#topic', 'no-such-topic');
  await sleep(4000); await shot('k02-missing-topic', false);
  await open('/source/new');
  await page.click('[value=KAFKA]'); await page.type('#brokers', 'localhost:1'); await page.type('#topic', 'orders');
  await sleep(8000); await shot('k03-server-down', false);
}

async function server(code, label, url, env) {
  await stop(app);
  app = await start(7402, ['--db-url', url], env);
  const existing = await api('GET', '/overview');
  if (existing.watches.length) { problems.push(label + ' evidence database is not empty; skipped'); return; }
  const list = JSON.parse(fs.readFileSync(path.join(HERE, 'scenarios.json'))).slice(0, 12);
  const ids = [];
  for (const s of list) ids.push(await newWatch(`${s.id} ${s.title}`, s.path, s.watch, s.format));
  await until(label, async () => (await api('GET', '/overview')).watches.every(w => w.counters));
  await sleep(3000);
  const results = [];
  for (const [i, s] of list.entries()) {
    const t = await totals(ids[i]), e = s.expect;
    results.push(e.matches !== undefined ? t.matches === e.matches : t.completed === e.completed && t.incomplete === e.incomplete);
  }
  await open('/'); await shot(code.toLowerCase() + '-' + label.toLowerCase() + '-overview');
  record(code, `Scenarios S01-S12 stored in ${label}`, '12 of 12 as expected', `${results.filter(Boolean).length} of 12 as expected`, [`${code.toLowerCase()}-${label.toLowerCase()}-overview`]);
  fs.writeFileSync(path.join(HERE, 'results', label.toLowerCase() + '-app.log'), app.log().split('\n').filter(l => /^(watchmanLA|Data:)/.test(l)).join('\n') + '\n');
  // A second copy on the same database must refuse to start.
  let refusal = '';
  try { execFileSync('java', ['-jar', JAR, '--port', '7403', '--db-url', url], { env: { ...process.env, ...env }, stdio: 'pipe', timeout: 20000 }); }
  catch (e) { refusal = String(e.stderr).trim().split('\n').pop(); }
  record(code + 'b', `A second app on the same ${label} database`, "Can't open the database: Another watchmanLA is already using this database", refusal, []);
}

(async () => {
  fs.mkdirSync(path.join(WORK, 'logs'), { recursive: true });
  for (const f of fs.readdirSync(path.join(HERE, 'logs'))) fs.copyFileSync(path.join(HERE, 'logs', f), path.join(WORK, 'logs', f));
  browser = await puppeteer.launch({ executablePath: process.env.CHROME || '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome', headless: true });
  page = await browser.newPage();
  await page.setViewport({ width: 1100, height: 800 });
  page.on('pageerror', e => problems.push('Page error: ' + e.message));
  try {
    app = await start();
    await open('/'); await shot('ui-first-run', false);
    await scenarios();
    await forms();
    await runtime();
    if (process.env.KAFKA_BROKERS) await kafka();
    if (process.env.PG_URL) await server('D01', 'PostgreSQL', process.env.PG_URL, { WATCHMAN_DB_USER: process.env.PG_USER || '', WATCHMAN_DB_PASSWORD: process.env.PG_PASSWORD || '' });
    if (process.env.MYSQL_URL) await server('D02', 'MySQL', process.env.MYSQL_URL, { WATCHMAN_DB_USER: process.env.MYSQL_USER || '', WATCHMAN_DB_PASSWORD: process.env.MYSQL_PASSWORD || '' });
  } finally {
    if (app) app.kill();
    await browser.close();
    fs.writeFileSync(path.join(HERE, 'results/app-run.json'), JSON.stringify({ rows, problems }, null, 2) + '\n');
  }
  console.log(rows.filter(r => r.ok).length + '/' + rows.length + ' as expected');
  problems.forEach(p => console.log('PROBLEM', p));
  process.exit(problems.length ? 1 : 0);
})();
