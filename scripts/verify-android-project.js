'use strict';

const fs = require('fs');
const path = require('path');
const vm = require('vm');
const assert = require('assert');

const ROOT = path.resolve(__dirname, '..');
const checks = [];

function record(name, fn) {
  try {
    fn();
    checks.push({ name, ok: true });
    console.log(`PASS — ${name}`);
  } catch (err) {
    checks.push({ name, ok: false, error: err.message });
    console.log(`FAIL — ${name}: ${err.message}`);
  }
}

function read(relPath) {
  return fs.readFileSync(path.join(ROOT, relPath), 'utf8');
}

function exists(relPath) {
  return fs.existsSync(path.join(ROOT, relPath));
}

function listFiles(dir, ext) {
  const full = path.join(ROOT, dir);
  if (!fs.existsSync(full)) return [];
  const results = [];
  for (const entry of fs.readdirSync(full, { withFileTypes: true })) {
    const rel = path.join(dir, entry.name);
    if (entry.isDirectory()) results.push(...listFiles(rel, ext));
    else if (!ext || entry.name.endsWith(ext)) results.push(rel);
  }
  return results;
}

// 1. JS syntax checks
for (const jsFile of [
  'app/src/main/assets/muse-inject.js',
  'app/src/main/assets/dashboard/app.js'
]) {
  record(`JS syntax valid: ${jsFile}`, () => {
    const code = read(jsFile);
    new vm.Script(code, { filename: jsFile });
  });
}

// Inline script syntax in simulator.html
record('JS syntax valid: simulator.html inline script', () => {
  const html = read('app/src/main/assets/simulator.html');
  const m = html.match(/<script>([\s\S]*?)<\/script>/);
  assert.ok(m, 'Missing inline <script> tag');
  new vm.Script(m[1], { filename: 'simulator.html' });
});

// 2. Functional test of muse-inject.js classifier/context/fingerprint in sandbox
record('Functional test: muse-inject.js classifier & context logic', () => {
  const code = read('app/src/main/assets/muse-inject.js');
  const sandbox = {
    window: {
      __MUSE_ACCOUNT_ID__: 'test_acc',
      location: { href: 'https://muse.ai' },
      addEventListener: () => {}
    },
    document: { body: null, title: 'Muse', documentElement: null },
    MutationObserver: function () { this.observe = () => {}; },
    setTimeout,
    clearTimeout,
    setInterval: () => 1,
    clearInterval: () => {},
    console
  };
  vm.runInNewContext(code, sandbox, { filename: 'muse-inject.js' });
  const api = sandbox.window.__museHubTestApi;
  assert.ok(api, '__museHubTestApi missing');
  assert.strictEqual(api.classifyButtonText('Tinjau'), 'review');
  assert.strictEqual(api.classifyButtonText('Review & Approve'), 'review');
  assert.strictEqual(api.classifyButtonText('Izinkan sekali'), 'allow_once');
  assert.strictEqual(api.classifyButtonText('Always allow'), 'always_allow');
  assert.strictEqual(api.classifyButtonText('Tolak'), 'deny');
  assert.strictEqual(
    api.hasApprovalContext('Navigasi profil', [{ text: 'Lanjutkan', role: 'allow_generic' }], false),
    false
  );
  assert.strictEqual(
    api.hasApprovalContext('Draft posting', [{ text: 'Tinjau', role: 'review' }, { text: 'Tolak', role: 'deny' }], false),
    true
  );
  const fp1 = api.computeFingerprint({ title: 'Posting', snippet: 'Threads', buttons: [{ role: 'deny', text: 'Tolak' }, { role: 'review', text: 'Tinjau' }] });
  const fp2 = api.computeFingerprint({ title: ' posting ', snippet: 'threads', buttons: [{ role: 'review', text: 'Tinjau' }, { role: 'deny', text: 'Tolak' }] });
  assert.strictEqual(fp1, fp2);
  assert.strictEqual(api.classifyButtonText('Accept'), 'allow_generic');
  assert.strictEqual(api.classifyButtonText('Proceed'), 'allow_generic');
  assert.strictEqual(api.classifyButtonText('Terima'), 'allow_generic');
});

// 2b. Deep-nested Meta React DOM simulation test (10 divs + <div role="button">Allow</div> + Deny + 2500-char text)
record('Functional test: deep-nested Meta React DOM detection', () => {
  const code = read('app/src/main/assets/muse-inject.js');
  function makeEl(tag, opts = {}) {
    const el = {
      tagName: tag.toUpperCase(),
      isConnected: true,
      disabled: false,
      innerText: opts.text || '',
      textContent: opts.text || '',
      role: opts.role || null,
      children: [],
      parentElement: null,
      attributes: opts.attrs || {},
      getAttribute(k) { return this.attributes[k] || null; },
      matches(sel) {
        if (sel.includes('[role="button"]') && this.attributes.role === 'button') return true;
        if (sel.includes('button') && this.tagName === 'BUTTON') return true;
        return false;
      },
      closest() { return null; },
      contains(other) {
        let p = other;
        while (p) { if (p === this) return true; p = p.parentElement; }
        return false;
      },
      getBoundingClientRect() { return { width: 100, height: 32 }; },
      querySelector() { return null; },
      querySelectorAll(sel) {
        const out = [];
        const walk = (n) => {
          for (const c of n.children) {
            if (sel === '*' || c.matches(sel)) out.push(c);
            walk(c);
          }
        };
        walk(this);
        return out;
      }
    };
    return el;
  }

  const longDraft = 'Draft artikel Threads panjang. '.repeat(90); // ~2600 chars
  const body = makeEl('body');
  const docEl = makeEl('html');
  docEl.children.push(body);
  body.parentElement = docEl;

  // Card root containing both Allow and Deny inside deep React wrappers
  const cardRoot = makeEl('div', { text: longDraft + ' Allow Deny' });
  body.children.push(cardRoot);
  cardRoot.parentElement = body;

  let allowParent = cardRoot;
  let denyParent = cardRoot;
  for (let i = 0; i < 8; i += 1) {
    const aWrap = makeEl('div', { text: 'Allow' });
    aWrap.parentElement = allowParent;
    allowParent.children.push(aWrap);
    allowParent = aWrap;

    const dWrap = makeEl('div', { text: 'Deny' });
    dWrap.parentElement = denyParent;
    denyParent.children.push(dWrap);
    denyParent = dWrap;
  }
  const allowBtn = makeEl('div', { text: 'Allow', attrs: { role: 'button' } });
  allowBtn.parentElement = allowParent;
  allowParent.children.push(allowBtn);

  const denyBtn = makeEl('div', { text: 'Deny', attrs: { role: 'button' } });
  denyBtn.parentElement = denyParent;
  denyParent.children.push(denyBtn);

  const sandbox = {
    window: {
      __MUSE_ACCOUNT_ID__: 'meta_test',
      innerWidth: 400,
      innerHeight: 800,
      location: { href: 'https://muse.ai' },
      addEventListener: () => {},
      getComputedStyle: () => ({ display: 'block', visibility: 'visible', opacity: '1' })
    },
    document: {
      body,
      documentElement: docEl,
      title: 'Muse',
      querySelectorAll: (sel) => docEl.querySelectorAll(sel)
    },
    MutationObserver: function () { this.observe = () => {}; },
    setTimeout,
    clearTimeout,
    setInterval: () => 1,
    clearInterval: () => {},
    console
  };
  vm.runInNewContext(code, sandbox, { filename: 'muse-inject.js' });
  const res = sandbox.window.__museHubTestApi.scanCards();
  assert.strictEqual(res.cards.length, 1, `Expected 1 card, got ${res.cards.length} (rejected: ${JSON.stringify(res.rejectedCandidates)})`);
  assert.ok(res.cards[0].buttons.some((b) => b.role === 'allow_generic' && b.text === 'Allow'));
  assert.ok(res.cards[0].buttons.some((b) => b.role === 'deny' && b.text === 'Deny'));
});

// 2c. Regression test for exact https://muse.ai/ Debug JSON:
// standalone "Tinjau" button inside display:contents / 0x0 wrapper next to chat composer ("Kirim pesan" + textarea)
record('Functional test: muse.ai display:contents wrapper with standalone Tinjau', () => {
  const code = read('app/src/main/assets/muse-inject.js');
  function makeEl(tag, opts = {}) {
    return {
      tagName: tag.toUpperCase(),
      isConnected: true,
      disabled: false,
      innerText: opts.text || '',
      textContent: opts.text || '',
      display: opts.display || 'block',
      rect: opts.rect || { width: 100, height: 36 },
      children: [],
      parentElement: null,
      ownerDocument: null,
      attributes: opts.attrs || {},
      getAttribute(k) { return this.attributes[k] || null; },
      matches(sel) {
        if (sel.includes('[role="button"]') && this.attributes.role === 'button') return true;
        if (sel.includes('button') && this.tagName === 'BUTTON') return true;
        if (sel.includes('textarea') && this.tagName === 'TEXTAREA') return true;
        return false;
      },
      closest() { return null; },
      contains(other) {
        let p = other;
        while (p) { if (p === this) return true; p = p.parentElement; }
        return false;
      },
      getBoundingClientRect() { return this.rect; },
      querySelector(sel) {
        return this.querySelectorAll(sel)[0] || null;
      },
      querySelectorAll(sel) {
        const out = [];
        const walk = (n) => {
          for (const c of n.children) {
            if (sel === '*' || sel.split(',').some((part) => c.matches(part.trim()))) out.push(c);
            walk(c);
          }
        };
        walk(this);
        return out;
      }
    };
  }

  const doc = {};
  const html = makeEl('html');
  const body = makeEl('body');
  const composerRow = makeEl('div', { text: 'Tinjau Kirim pesan' });
  const contentsWrap = makeEl('div', { text: 'Tinjau', display: 'contents', rect: { width: 0, height: 0 } });
  const tinjauBtn = makeEl('button', { text: 'Tinjau', rect: { width: 88, height: 36 } });
  const textarea = makeEl('textarea', { text: '' });
  const sendBtn = makeEl('button', { text: 'Kirim pesan' });

  doc.documentElement = html;
  doc.body = body;
  doc.title = '(1) Obrolan — Muse';
  doc.querySelectorAll = (sel) => html.querySelectorAll(sel);

  const win = {
    __MUSE_ACCOUNT_ID__: 'muse_live',
    innerWidth: 431,
    innerHeight: 878,
    location: { href: 'https://muse.ai/' },
    addEventListener: () => {},
    getComputedStyle: (el) => ({ display: el.display || 'block', visibility: 'visible', opacity: '1' })
  };
  doc.defaultView = win;

  for (const el of [html, body, composerRow, contentsWrap, tinjauBtn, textarea, sendBtn]) {
    el.ownerDocument = doc;
  }
  html.children.push(body); body.parentElement = html;
  body.children.push(composerRow); composerRow.parentElement = body;
  composerRow.children.push(contentsWrap, textarea, sendBtn);
  contentsWrap.parentElement = composerRow;
  textarea.parentElement = composerRow;
  sendBtn.parentElement = composerRow;
  contentsWrap.children.push(tinjauBtn); tinjauBtn.parentElement = contentsWrap;

  const sandbox = {
    window: win,
    document: doc,
    MutationObserver: function () { this.observe = () => {}; },
    setTimeout,
    clearTimeout,
    setInterval: () => 1,
    clearInterval: () => {},
    console
  };
  vm.runInNewContext(code, sandbox, { filename: 'muse-inject.js' });
  const res = sandbox.window.__museHubTestApi.scanCards();
  assert.strictEqual(res.rejectedCandidates.length, 0, `Expected 0 rejected, got ${JSON.stringify(res.rejectedCandidates)}`);
  assert.strictEqual(res.cards.length, 1, `Expected 1 card, got ${res.cards.length}`);
  assert.ok(res.cards[0].buttons.some((b) => b.role === 'review' && b.text === 'Tinjau'));
});

// 2d. Regression test for exact Indonesian Muse bottom-sheet screenshot (Izinkan / Tolak + Tindakan Buat reel + long Keterangan)
record('Functional test: muse.ai Indonesian Reel modal (Izinkan / Tolak)', () => {
  const code = read('app/src/main/assets/muse-inject.js');
  function makeEl(tag, opts = {}) {
    return {
      tagName: tag.toUpperCase(),
      isConnected: true,
      disabled: false,
      innerText: opts.text || '',
      textContent: opts.text || '',
      display: opts.display || 'block',
      rect: opts.rect || { width: 380, height: 48 },
      children: [],
      parentElement: null,
      ownerDocument: null,
      attributes: opts.attrs || {},
      getAttribute(k) { return this.attributes[k] || null; },
      matches(sel) {
        if (sel.includes('[role="button"]') && this.attributes.role === 'button') return true;
        if (sel.includes('button') && this.tagName === 'BUTTON') return true;
        return false;
      },
      closest() { return null; },
      contains(other) {
        let p = other;
        while (p) { if (p === this) return true; p = p.parentElement; }
        return false;
      },
      getBoundingClientRect() { return this.rect; },
      querySelector(sel) { return this.querySelectorAll(sel)[0] || null; },
      querySelectorAll(sel) {
        const out = [];
        const walk = (n) => {
          for (const c of n.children) {
            if (sel === '*' || sel.split(',').some((part) => c.matches(part.trim()))) out.push(c);
            walk(c);
          }
        };
        walk(this);
        return out;
      }
    };
  }

  const caption = 'Contoh Postingan Reel Promo Produk! '.repeat(150); // ~5400 chars
  const fullText = 'Izinkan Muse untuk buat, jadwalkan, terbitkan, dan hapus postingan dan edit draf di Halaman Facebook Anda? ' +
    'Tindakan Buat reel ID Halaman Facebook 100000000000000 Privasi Publik Keterangan ' + caption + ' Izinkan Tolak';

  const doc = {};
  const html = makeEl('html');
  const body = makeEl('body');
  const sheet = makeEl('div', { text: fullText, rect: { width: 431, height: 700 } });
  const btnWrap = makeEl('div', { text: 'Izinkan Tolak' });
  const izinkanBtn = makeEl('div', { text: 'Izinkan', attrs: { role: 'button' } });
  const tolakBtn = makeEl('div', { text: 'Tolak', attrs: { role: 'button' } });

  doc.documentElement = html;
  doc.body = body;
  doc.title = '(1) Obrolan — Muse';
  doc.querySelectorAll = (sel) => html.querySelectorAll(sel);

  const win = {
    __MUSE_ACCOUNT_ID__: 'muse_reel',
    innerWidth: 431,
    innerHeight: 878,
    location: { href: 'https://muse.ai/' },
    addEventListener: () => {},
    getComputedStyle: (el) => ({ display: el.display || 'block', visibility: 'visible', opacity: '1' })
  };
  doc.defaultView = win;

  for (const el of [html, body, sheet, btnWrap, izinkanBtn, tolakBtn]) el.ownerDocument = doc;
  html.children.push(body); body.parentElement = html;
  body.children.push(sheet); sheet.parentElement = body;
  sheet.children.push(btnWrap); btnWrap.parentElement = sheet;
  btnWrap.children.push(izinkanBtn, tolakBtn);
  izinkanBtn.parentElement = btnWrap;
  tolakBtn.parentElement = btnWrap;

  const sandbox = {
    window: win,
    document: doc,
    MutationObserver: function () { this.observe = () => {}; },
    setTimeout,
    clearTimeout,
    setInterval: () => 1,
    clearInterval: () => {},
    console
  };
  vm.runInNewContext(code, sandbox, { filename: 'muse-inject.js' });
  const res = sandbox.window.__museHubTestApi.scanCards();
  assert.strictEqual(res.rejectedCandidates.length, 0);
  assert.strictEqual(res.cards.length, 1);
  assert.ok(res.cards[0].buttons.some((b) => b.role === 'allow_generic' && b.text === 'Izinkan'));
  assert.ok(res.cards[0].buttons.some((b) => b.role === 'deny' && b.text === 'Tolak'));
});

// 3. XML files well-formed & resource references resolve
const xmlFiles = listFiles('app/src/main', '.xml');
record(`All Android XML files found (${xmlFiles.length}) and well-formed`, () => {
  assert.ok(xmlFiles.length >= 9, `Expected >=9 XML files, got ${xmlFiles.length}`);
  for (const file of xmlFiles) {
    const xml = read(file);
    assert.ok(xml.trim().startsWith('<?xml'), `${file} missing XML header`);
    // Quick balanced tag check (ignoring self-closing, comments, declarations)
    const stripped = xml
      .replace(/<\?[\s\S]*?\?>/g, '')
      .replace(/<!--[\s\S]*?-->/g, '')
      .replace(/<[^>]*\/>/g, '');
    const opens = [...stripped.matchAll(/<([a-zA-Z0-9._-]+)(\s|>)/g)].map((m) => m[1]);
    const closes = [...stripped.matchAll(/<\/([a-zA-Z0-9._-]+)>/g)].map((m) => m[1]);
    assert.strictEqual(opens.length, closes.length, `${file} tag mismatch: ${opens.length} open vs ${closes.length} close`);
  }
});

record('Manifest & resource cross-references resolve', () => {
  const manifest = read('app/src/main/AndroidManifest.xml');
  assert.ok(manifest.includes('FOREGROUND_SERVICE_DATA_SYNC'), 'Missing FOREGROUND_SERVICE_DATA_SYNC permission');
  assert.ok(manifest.includes('foregroundServiceType="dataSync"'), 'Missing foregroundServiceType="dataSync"');
  assert.ok(manifest.includes('android:exported="true"'), 'MainActivity missing android:exported="true"');
  assert.ok(manifest.includes('POST_NOTIFICATIONS'), 'Missing POST_NOTIFICATIONS permission');

  const strings = read('app/src/main/res/values/strings.xml');
  const colors = read('app/src/main/res/values/colors.xml');
  const layout = read('app/src/main/res/layout/activity_main.xml');

  for (const m of layout.matchAll(/@string\/([a-zA-Z0-9_]+)/g)) {
    assert.ok(strings.includes(`name="${m[1]}"`), `Missing @string/${m[1]}`);
  }
  for (const m of layout.matchAll(/@color\/([a-zA-Z0-9_]+)/g)) {
    assert.ok(colors.includes(`name="${m[1]}"`), `Missing @color/${m[1]}`);
  }
  assert.ok(exists('app/src/main/res/drawable/ic_launcher_background.xml'));
  assert.ok(exists('app/src/main/res/drawable/ic_launcher_foreground.xml'));
  assert.ok(exists('app/src/main/res/drawable/ic_notif_muse.xml'));
  assert.ok(exists('app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml'));
  assert.ok(exists('app/src/main/res/mipmap-anydpi-v26/ic_launcher_round.xml'));
});

// 4. Kotlin structural sanity checks
const ktFiles = listFiles('app/src', '.kt');
record(`Kotlin files structural check (${ktFiles.length} files)`, () => {
  assert.ok(ktFiles.length >= 9, `Expected >=9 Kotlin files, got ${ktFiles.length}`);
  for (const file of ktFiles) {
    const src = read(file);
    assert.ok(src.startsWith('package com.musehub.app'), `${file} wrong package declaration`);
    // Single-pass strip of comments & string literals (handles "http://" properly)
    let cleaned = '';
    for (let i = 0; i < src.length; i += 1) {
      const ch = src[i];
      const next = src[i + 1];
      if (ch === '/' && next === '/') {
        while (i < src.length && src[i] !== '\n') i += 1;
        cleaned += '\n';
      } else if (ch === '/' && next === '*') {
        i += 2;
        while (i < src.length && !(src[i] === '*' && src[i + 1] === '/')) i += 1;
        i += 1;
      } else if (ch === '"') {
        i += 1;
        while (i < src.length && src[i] !== '"') {
          if (src[i] === '\\') i += 1;
          i += 1;
        }
      } else if (ch === "'") {
        i += 1;
        while (i < src.length && src[i] !== "'") {
          if (src[i] === '\\') i += 1;
          i += 1;
        }
      } else {
        cleaned += ch;
      }
    }
    const openBraces = (cleaned.match(/\{/g) || []).length;
    const closeBraces = (cleaned.match(/\}/g) || []).length;
    assert.strictEqual(openBraces, closeBraces, `${file} unbalanced braces: {=${openBraces} }=${closeBraces}`);
    const openParens = (cleaned.match(/\(/g) || []).length;
    const closeParens = (cleaned.match(/\)/g) || []).length;
    assert.strictEqual(openParens, closeParens, `${file} unbalanced parens: (=${openParens} )=${closeParens}`);
  }
});

// 5. GitHub Actions workflow & Gradle sanity checks
record('GitHub Actions workflow & Gradle config valid', () => {
  const wf = read('.github/workflows/build-apk.yml');
  assert.ok(wf.includes('gradle/actions/setup-gradle@v4'), 'Missing setup-gradle@v4');
  assert.ok(wf.includes('gradle testDebugUnitTest assembleDebug'), 'Missing gradle build command');
  assert.ok(!wf.includes('./gradlew'), 'Should invoke gradle directly since gradle-wrapper.jar is omitted');
  assert.ok(exists('settings.gradle.kts'));
  assert.ok(exists('build.gradle.kts'));
  assert.ok(exists('app/build.gradle.kts'));
  assert.ok(exists('app/proguard-rules.pro'));
  const appGradle = read('app/build.gradle.kts');
  assert.ok(appGradle.includes('androidx.webkit:webkit:'), 'Missing androidx.webkit dependency');
});

const failed = checks.filter((c) => !c.ok);
console.log(`\nSummary: ${checks.length - failed.length}/${checks.length} checks passed`);
process.exit(failed.length > 0 ? 1 : 0);
