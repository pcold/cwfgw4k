#!/usr/bin/env node
import { spawn } from 'node:child_process';
import { mkdirSync, writeFileSync, rmSync } from 'node:fs';
import { setTimeout as delay } from 'node:timers/promises';

const featureName = process.argv[2] || 'rules';
const base = process.env.VERIFY_BASE_URL || 'http://127.0.0.1:8080';
const evidenceRoot = process.env.VERIFY_EVIDENCE_DIR || '/tmp/cwfgw4k-verify/evidence';
const stateDir = '/tmp/cwfgw4k-verify';
const chromeBin = process.env.CHROME || 'google-chrome';
const debugPort = 9333;

const features = {
  rules: {
    click: 'Rules',
    h2: 'Season Rules',
    h3: ['The Draft', 'Weekly Payouts', 'Zero-Sum Scoring'],
  },
  scoreboard: {
    click: 'Scoreboard',
    h2: 'Scoreboard',
    h3: [],
  },
  standings: {
    click: 'Standings',
    h2: 'Team Standings',
    h3: [],
  },
  rosters: {
    click: 'Rosters',
    h2: 'Team Rosters',
    h3: [],
  },
  bets: {
    click: 'Bets',
    h2: 'Late Row Bets',
    h3: [],
  },
};

const feature = features[featureName];
if (!feature) {
  console.error(`Unknown feature ${featureName}. Known: ${Object.keys(features).join(', ')}`);
  process.exit(2);
}

const outDir = `${evidenceRoot}/${featureName}`;
mkdirSync(outDir, { recursive: true });
const profile = `${stateDir}/chrome-profile`;
rmSync(profile, { recursive: true, force: true });

const chrome = spawn(
  chromeBin,
  [
    '--headless=new',
    '--no-sandbox',
    '--disable-dev-shm-usage',
    '--disable-gpu',
    `--remote-debugging-port=${debugPort}`,
    `--user-data-dir=${profile}`,
    '--window-size=1280,900',
    'about:blank',
  ],
  { stdio: 'ignore' },
);
writeFileSync(`${stateDir}/chrome.pid`, String(chrome.pid));

let ws;
function die(message) {
  console.error(message);
  try {
    ws && ws.close();
  } catch {
    // already closed
  }
  chrome.kill();
  process.exit(1);
}

async function connect() {
  let last = '';
  for (let i = 0; i < 40; i += 1) {
    try {
      const list = await fetch(`http://127.0.0.1:${debugPort}/json/list`).then((r) => r.json());
      const page = list.find((target) => target.type === 'page' && target.webSocketDebuggerUrl);
      if (page) return page.webSocketDebuggerUrl;
      last = JSON.stringify(list);
    } catch (err) {
      last = String(err);
    }
    await delay(250);
  }
  die(`Chrome did not open a page target. Last note: ${last}`);
}

const socketUrl = await connect();
ws = new WebSocket(socketUrl);
await new Promise((resolve, reject) => {
  ws.addEventListener('open', resolve);
  ws.addEventListener('error', reject);
});

let seq = 0;
const pending = new Map();
ws.addEventListener('message', (event) => {
  const msg = JSON.parse(event.data);
  if (!msg.id || !pending.has(msg.id)) return;
  const { resolve, reject } = pending.get(msg.id);
  pending.delete(msg.id);
  if (msg.error) reject(new Error(JSON.stringify(msg.error)));
  else resolve(msg.result);
});

function send(method, params = {}) {
  const id = ++seq;
  return new Promise((resolve, reject) => {
    pending.set(id, { resolve, reject });
    ws.send(JSON.stringify({ id, method, params }));
  });
}

async function pageText() {
  const result = await send('Runtime.evaluate', {
    expression: 'document.body ? document.body.innerText : ""',
    returnByValue: true,
  });
  return result.result.value || '';
}

async function headings() {
  const result = await send('Runtime.evaluate', {
    expression: `(() => ({
      h2: [...document.querySelectorAll('h2')].map((node) => node.textContent.trim()),
      h3: [...document.querySelectorAll('h3')].map((node) => node.textContent.trim()),
      href: location.href,
    }))()`,
    returnByValue: true,
  });
  return result.result.value;
}

async function waitFor(label, predicate) {
  const started = Date.now();
  let last = '';
  while (Date.now() - started < 45000) {
    last = await pageText();
    const heads = await headings();
    if (predicate(last, heads)) return { text: last, heads };
    await delay(300);
  }
  writeFileSync(`${outDir}/failed.txt`, last);
  die(`Timed out waiting for ${label}. Page text saved at ${outDir}/failed.txt`);
}

try {
  await send('Page.enable');
  await send('Runtime.enable');
  await send('Page.navigate', { url: `${base}/` });
  const before = await waitFor('the scoreboard', (_text, heads) => heads.h2.includes('Scoreboard'));
  writeFileSync(`${outDir}/before.txt`, before.text);

  const click = await send('Runtime.evaluate', {
    expression: `(() => {
      const nav = document.querySelector('nav[aria-label="Main"]');
      if (!nav) return 'no-main-nav';
      const link = [...nav.querySelectorAll('a')].find((node) => node.textContent.trim() === ${JSON.stringify(feature.click)});
      if (!link) return 'no-link';
      link.click();
      return 'clicked';
    })()`,
    returnByValue: true,
  });
  if (click.result.value !== 'clicked') {
    die(
      `Could not click ${feature.click} in the Main nav (${click.result.value}). ` +
        'Use a 1280px window. Below lg, Rules, Rosters, and Bets sit in the More sheet.',
    );
  }

  const after = await waitFor(feature.h2, (_text, heads) => {
    if (!heads.h2.includes(feature.h2)) return false;
    return feature.h3.every((title) => heads.h3.some((heading) => heading.startsWith(title)));
  });
  writeFileSync(`${outDir}/page.txt`, after.text);
  writeFileSync(
    `${outDir}/headings.json`,
    JSON.stringify({ href: after.heads.href, h2: after.heads.h2, h3: after.heads.h3 }, null, 2),
  );

  const shot = await send('Page.captureScreenshot', { format: 'png' });
  writeFileSync(`${outDir}/page.png`, Buffer.from(shot.data, 'base64'));

  const health = await fetch(`${base}/api/v1/health`).then((r) => r.text());
  writeFileSync(`${outDir}/health.txt`, health);

  console.log(`feature ${featureName}`);
  console.log(`clicked ${feature.click}`);
  console.log(`url ${after.heads.href}`);
  console.log(`h2 ${after.heads.h2.join(', ')}`);
  console.log(`proof ${outDir}/page.txt`);
  console.log(`screenshot ${outDir}/page.png`);
} catch (err) {
  die(err instanceof Error ? err.stack || err.message : String(err));
} finally {
  try {
    ws.close();
  } catch {
    // closed
  }
  chrome.kill();
}
