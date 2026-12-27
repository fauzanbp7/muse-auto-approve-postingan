(function () {
  'use strict';

  var ACCOUNT_ID = window.__MUSE_ACCOUNT_ID__ || '';
  if (window.__museHubInjected) {
    if (window.__museHubScanNow) window.__museHubScanNow();
    return;
  }
  window.__museHubInjected = true;

  var DEFAULT_CONFIG = {
    globalPaused: false,
    autoApprove: false,
    autoReviewStep: true,
    scanIntervalMs: 1500,
    reviewButtonLabels: ['tinjau', 'tinjau & setujui', 'tinjau postingan', 'tinjau tindakan', 'review', 'review & approve', 'review action', 'review post', 'periksa'],
    allowOnceLabels: ['izinkan sekali', 'allow once', 'setujui sekali', 'approve once'],
    alwaysAllowLabels: ['selalu izinkan', 'izinkan selalu', 'always allow', 'always approve'],
    allowGenericLabels: ['izinkan', 'allow', 'setujui', 'approve', 'accept', 'terima', 'konfirmasi', 'confirm', 'konfirmasi & posting', 'posting sekarang', 'posting', 'publikasikan', 'publish', 'post now', 'ya, izinkan', 'yes, allow', 'lanjutkan & posting', 'continue', 'proceed', 'run', 'lanjut', 'skip', 'lewati'],
    denyButtonLabels: ['tolak', 'deny', 'reject', 'decline', 'batalkan', 'batal', 'cancel', 'jangan izinkan', "don't allow"]
  };

  var APPROVAL_CONTEXT_PHRASES = [
    'izin', 'persetujuan', 'tinjau', 'konfirmasi', 'posting', 'publikasikan',
    'permission', 'approval', 'wants to', 'needs your approval', 'review before',
    'let muse', 'allow muse', 'ready to post', 'siap diposting',
    'membutuhkan persetujuan', 'meminta izin', 'perlu ditinjau',
    'action required', 'butuh persetujuan', 'minta izin', 'request',
    'allow this', 'approve action'
  ];

  var config = Object.assign({}, DEFAULT_CONFIG);
  var liveCardElements = new Map();
  var scanTimer = null;
  var debounceTimer = null;
  var observer = null;
  var lastSignature = '';

  function normalizeText(str) {
    if (typeof str !== 'string') return '';
    return str.toLowerCase().replace(/\u2019/g, "'").replace(/\s+/g, ' ').trim();
  }

  function getLabelList(arr, fallback) {
    var src = Array.isArray(arr) ? arr : fallback;
    return src.map(normalizeText).filter(Boolean);
  }

  function matchesExactOrBoundary(norm, list) {
    if (!norm) return false;
    for (var i = 0; i < list.length; i++) {
      if (norm === list[i]) return true;
    }
    for (var j = 0; j < list.length; j++) {
      var l = list[j];
      if (l.length >= 4 && (norm.indexOf(l + ' ') === 0 || norm.slice(-(l.length + 1)) === ' ' + l)) {
        return true;
      }
    }
    return false;
  }

  function classifyButtonText(text) {
    var norm = normalizeText(text);
    if (!norm) return 'other';

    var allowOnce = getLabelList(config.allowOnceLabels, DEFAULT_CONFIG.allowOnceLabels);
    var alwaysAllow = getLabelList(config.alwaysAllowLabels, DEFAULT_CONFIG.alwaysAllowLabels);
    var deny = getLabelList(config.denyButtonLabels, DEFAULT_CONFIG.denyButtonLabels);
    var review = getLabelList(config.reviewButtonLabels, DEFAULT_CONFIG.reviewButtonLabels);
    var allowGeneric = getLabelList(config.allowGenericLabels, DEFAULT_CONFIG.allowGenericLabels);

    if (matchesExactOrBoundary(norm, allowOnce)) return 'allow_once';
    if (matchesExactOrBoundary(norm, alwaysAllow)) return 'always_allow';
    if (matchesExactOrBoundary(norm, deny)) return 'deny';
    if (matchesExactOrBoundary(norm, review)) return 'review';
    if (matchesExactOrBoundary(norm, allowGeneric)) return 'allow_generic';

    var i;
    for (i = 0; i < allowOnce.length; i++) if (allowOnce[i].length >= 6 && norm.indexOf(allowOnce[i]) !== -1) return 'allow_once';
    for (i = 0; i < alwaysAllow.length; i++) if (alwaysAllow[i].length >= 6 && norm.indexOf(alwaysAllow[i]) !== -1) return 'always_allow';
    for (i = 0; i < deny.length; i++) if (deny[i].length >= 5 && norm.indexOf(deny[i]) !== -1) return 'deny';
    for (i = 0; i < review.length; i++) if (review[i].length >= 6 && norm.indexOf(review[i]) !== -1) return 'review';
    for (i = 0; i < allowGeneric.length; i++) if (allowGeneric[i].length >= 6 && norm.indexOf(allowGeneric[i]) !== -1) return 'allow_generic';

    return 'other';
  }

  function hasApprovalContext(cardText, buttons, isDialog) {
    if (!buttons || buttons.length === 0) return false;
    var hasAction = false;
    var hasDeny = false;
    var hasExplicitAllow = false;

    for (var i = 0; i < buttons.length; i++) {
      var r = buttons[i].role;
      if (r === 'review' || r === 'allow_once' || r === 'always_allow' || r === 'allow_generic') hasAction = true;
      if (r === 'deny') hasDeny = true;
      if (r === 'allow_once' || r === 'always_allow') hasExplicitAllow = true;
    }

    if (!hasAction) return false;
    if (hasDeny || hasExplicitAllow) return true;

    var norm = normalizeText(cardText);
    for (var j = 0; j < APPROVAL_CONTEXT_PHRASES.length; j++) {
      if (norm.indexOf(APPROVAL_CONTEXT_PHRASES[j]) !== -1) return true;
    }
    return Boolean(isDialog && hasAction);
  }

  function hashString(str) {
    var hash = 5381;
    for (var i = 0; i < str.length; i++) {
      hash = ((hash << 5) + hash + str.charCodeAt(i)) >>> 0;
    }
    return hash.toString(16).padStart(8, '0');
  }

  function computeFingerprint(card) {
    var title = normalizeText(card.title);
    var snippet = normalizeText(card.snippet).slice(0, 180);
    var btns = card.buttons
      .map(function (b) { return b.role + ':' + normalizeText(b.text); })
      .sort()
      .join('|');
    return 'fp_' + hashString(title + '||' + snippet + '||' + btns);
  }

  function getView(el) {
    return (el && el.ownerDocument && el.ownerDocument.defaultView) || window;
  }

  function isContainerHidden(el) {
    if (!el || !el.isConnected) return true;
    var view = getView(el);
    var style = view.getComputedStyle(el);
    return style.display === 'none' || style.visibility === 'hidden' || Number(style.opacity) === 0;
  }

  function isVisible(el) {
    if (!el || !el.isConnected) return false;
    var view = getView(el);
    var style = view.getComputedStyle(el);
    if (style.display === 'none' || style.visibility === 'hidden' || Number(style.opacity) === 0) return false;
    // Elements with display: contents always report 0x0 rect even when children are visible
    if (style.display === 'contents') return true;
    // If viewport collapsed to 0x0 (e.g. background), rely on computed visibility styles
    if ((view.innerWidth || 0) === 0 && (view.innerHeight || 0) === 0) return true;
    var rect = el.getBoundingClientRect();
    return rect.width > 0 && rect.height > 0;
  }

  function isDisabled(el) {
    return !el || el.disabled || (el.getAttribute && el.getAttribute('aria-disabled') === 'true');
  }

  function getButtonLabel(btn) {
    var inner = (btn.innerText || btn.textContent || '').replace(/\s+/g, ' ').trim();
    if (inner) return inner.slice(0, 80);
    var aria = btn.getAttribute && btn.getAttribute('aria-label');
    if (aria) return aria.trim().slice(0, 80);
    if (typeof btn.value === 'string' && btn.value.trim()) return btn.value.trim().slice(0, 80);
    return '';
  }

  function isExcluded(btn) {
    if (isDisabled(btn) || !isVisible(btn)) return true;
    // Do NOT exclude <aside> because Muse drawers/side panels may live inside <aside>
    if (btn.closest && btn.closest('nav, [role="navigation"]')) return true;
    // Filter [tabindex="0"] pseudo-buttons to compact leaf elements without nested buttons
    if (btn.matches && btn.matches('[tabindex="0"]') && !btn.matches('button, [role="button"], input, a[role="button"]')) {
      var tabLbl = getButtonLabel(btn);
      if (!tabLbl || tabLbl.length > 48) return true;
      if (btn.querySelector && btn.querySelector('button, [role="button"], input[type="button"], input[type="submit"], a[role="button"]')) {
        return true;
      }
    }
    var form = btn.closest ? btn.closest('form') : null;
    if (form && form.querySelector && form.querySelector('textarea, [contenteditable="true"]')) {
      var lbl = normalizeText(getButtonLabel(btn));
      if ((lbl === 'kirim' || lbl === 'send' || lbl === 'submit') && !(btn.closest && btn.closest('[role="dialog"], [data-muse-approval]'))) {
        return true;
      }
    }
    return false;
  }

  function collectRoots() {
    var roots = [document];
    var visited = new Set([document]);
    var stack = [document.documentElement];
    while (stack.length > 0 && roots.length < 40) {
      var node = stack.pop();
      if (!node || !node.querySelectorAll) continue;
      var els = node.querySelectorAll('*');
      for (var i = 0; i < els.length; i++) {
        var el = els[i];
        if (el.shadowRoot && !visited.has(el.shadowRoot)) {
          visited.add(el.shadowRoot);
          roots.push(el.shadowRoot);
          stack.push(el.shadowRoot);
        }
        if (el.tagName === 'IFRAME') {
          try {
            var doc = el.contentDocument;
            if (doc && doc.documentElement && !visited.has(doc)) {
              visited.add(doc);
              roots.push(doc);
              stack.push(doc.documentElement);
            }
          } catch (_crossOrigin) {}
        }
      }
    }
    return roots;
  }

  var CLICKABLE_SELECTOR = 'button, [role="button"], input[type="button"], input[type="submit"], a[role="button"], [tabindex="0"]';

  function hasSiblingDeny(containerEl) {
    var nodes = containerEl.querySelectorAll ? containerEl.querySelectorAll(CLICKABLE_SELECTOR) : [];
    for (var i = 0; i < nodes.length; i++) {
      if (isExcluded(nodes[i])) continue;
      if (classifyButtonText(getButtonLabel(nodes[i])) === 'deny') return true;
    }
    return false;
  }

  function containerHasAction(containerEl) {
    var nodes = containerEl.querySelectorAll ? containerEl.querySelectorAll(CLICKABLE_SELECTOR) : [];
    for (var i = 0; i < nodes.length; i++) {
      if (isExcluded(nodes[i])) continue;
      var r = classifyButtonText(getButtonLabel(nodes[i]));
      if (r === 'review' || r === 'allow_once' || r === 'always_allow' || r === 'allow_generic') return true;
    }
    return false;
  }

  function findContainer(btnEl) {
    var explicit = btnEl.closest ? btnEl.closest('[data-muse-approval], [data-approval-card], [role="dialog"], [role="alertdialog"], [aria-modal="true"]') : null;
    if (explicit) return { el: explicit, isDialog: true };

    var doc = btnEl.ownerDocument || document;
    var bodyEl = doc.body;
    var htmlEl = doc.documentElement;
    var btnText = getButtonLabel(btnEl);

    var curr = btnEl.parentElement;
    var best = null;
    var bestWithContext = null;
    var depth = 0;

    while (curr && depth < 14 && curr !== bodyEl && curr !== htmlEl) {
      // Never climb up into the chat composer container
      if (curr.querySelector && curr.querySelector('textarea, [contenteditable="true"]')) break;

      var text = (curr.innerText || curr.textContent || '').trim();
      var len = text.length;
      var count = curr.querySelectorAll ? curr.querySelectorAll(CLICKABLE_SELECTOR).length : 0;
      if (len > 12000 || count > 12) break;

      var hasAction = containerHasAction(curr);
      var hasDeny = hasAction && hasSiblingDeny(curr);
      if (hasDeny) {
        // Lowest ancestor containing BOTH action + deny button is almost always the exact card
        return { el: curr, isDialog: false };
      }

      if (hasAction) {
        var norm = normalizeText(text);
        var hasPhrase = false;
        for (var p = 0; p < APPROVAL_CONTEXT_PHRASES.length; p++) {
          if (norm.indexOf(APPROVAL_CONTEXT_PHRASES[p]) !== -1) {
            hasPhrase = true;
            break;
          }
        }
        if (hasPhrase && len > btnText.length + 10 && !bestWithContext) {
          bestWithContext = curr;
        }
      }

      if (
        len > btnText.length + 10 &&
        (count >= 2 || (curr.matches && curr.matches('article, section, [class*="card" i], [class*="approval" i], [class*="permission" i], [class*="review" i], [class*="modal" i]')))
      ) {
        best = curr;
      }
      curr = curr.parentElement;
      depth++;
    }

    var fallback = btnEl.parentElement && !isContainerHidden(btnEl.parentElement) ? btnEl.parentElement : btnEl;
    return { el: bestWithContext || best || fallback, isDialog: false };
  }

  function scanCards() {
    var roots = collectRoots();
    var allButtons = [];
    var rejectedCandidates = [];
    var seen = new Set();

    for (var r = 0; r < roots.length; r++) {
      var nodes = roots[r].querySelectorAll ? roots[r].querySelectorAll(CLICKABLE_SELECTOR) : [];
      for (var i = 0; i < nodes.length; i++) {
        var el = nodes[i];
        if (seen.has(el)) continue;
        seen.add(el);
        if (isExcluded(el)) continue;
        var text = getButtonLabel(el);
        if (!text || text.length > 64) continue;
        allButtons.push({ el: el, text: text, role: classifyButtonText(text) });
      }
    }

    var containerMap = new Map();
    for (var b = 0; b < allButtons.length; b++) {
      var btnInfo = allButtons[b];
      var role = btnInfo.role;
      if (role === 'review' || role === 'allow_once' || role === 'always_allow' || role === 'allow_generic') {
        var found = findContainer(btnInfo.el);
        if (!found.el) {
          rejectedCandidates.push({ text: btnInfo.text, role: role, reason: 'no_container' });
        } else if (!containerMap.has(found.el)) {
          containerMap.set(found.el, found);
        }
      }
    }

    var containers = Array.from(containerMap.keys());
    var filtered = containers.filter(function (c) {
      return !containers.some(function (o) { return o !== c && c.contains(o); });
    });

    liveCardElements.clear();
    var cards = [];
    var fpCounts = new Map();

    for (var cIdx = 0; cIdx < filtered.length; cIdx++) {
      var containerEl = filtered[cIdx];
      var info = containerMap.get(containerEl);
      if (isContainerHidden(containerEl)) {
        var cView = getView(containerEl);
        var cStyle = cView.getComputedStyle(containerEl);
        var cRect = containerEl.getBoundingClientRect ? containerEl.getBoundingClientRect() : { width: 0, height: 0 };
        rejectedCandidates.push({
          text: (containerEl.innerText || '').slice(0, 60),
          role: 'container',
          reason: 'container_hidden',
          tag: containerEl.tagName,
          display: cStyle.display,
          rect: Math.round(cRect.width) + 'x' + Math.round(cRect.height)
        });
        continue;
      }

      var rawBtns = Array.from(containerEl.querySelectorAll ? containerEl.querySelectorAll(CLICKABLE_SELECTOR) : []);
      if (containerEl.matches && containerEl.matches(CLICKABLE_SELECTOR) && rawBtns.indexOf(containerEl) === -1) {
        rawBtns.unshift(containerEl);
      }
      rawBtns = rawBtns.filter(function (btn) {
        return !isExcluded(btn);
      });
      var btns = [];
      for (var k = 0; k < rawBtns.length; k++) {
        var label = getButtonLabel(rawBtns[k]);
        var btnRole = classifyButtonText(label);
        if (label && btnRole !== 'other') {
          btns.push({ el: rawBtns[k], text: label, role: btnRole });
        }
      }
      if (btns.length === 0) {
        rejectedCandidates.push({ text: (containerEl.innerText || '').slice(0, 60), role: 'container', reason: 'no_matching_buttons' });
        continue;
      }

      var heading = containerEl.querySelector('h1, h2, h3, h4, strong, [class*="title" i]');
      var fullText = (containerEl.innerText || containerEl.textContent || '').replace(/\s+/g, ' ').trim();
      var title = heading ? (heading.innerText || heading.textContent || '').replace(/\s+/g, ' ').trim().slice(0, 140) : fullText.slice(0, 90);
      var snippet = fullText.slice(0, 260);
      var rawText = fullText.slice(0, 800);

      var explicitMarker = containerEl.matches && containerEl.matches('[data-muse-approval], [data-approval-card]');
      var buttonMeta = btns.map(function (x) { return { text: x.text, role: x.role }; });
      if (!explicitMarker && !hasApprovalContext(rawText, buttonMeta, info.isDialog)) {
        rejectedCandidates.push({
          text: title.slice(0, 60),
          role: buttonMeta.map(function (x) { return x.role; }).join(','),
          reason: 'failed_context_check'
        });
        continue;
      }

      var baseCard = { title: title || 'Permintaan Persetujuan', snippet: snippet, rawText: rawText, buttons: buttonMeta, isDialog: info.isDialog };
      var explicitId = (containerEl.getAttribute && (containerEl.getAttribute('data-card-id') || containerEl.id)) || '';
      var fp = computeFingerprint(baseCard);
      var count = (fpCounts.get(fp) || 0) + 1;
      fpCounts.set(fp, count);
      var cardKey = explicitId ? ('id_' + explicitId) : (fp + '_' + count);

      liveCardElements.set(cardKey, {
        containerEl: containerEl,
        buttonEls: btns.map(function (x) { return x.el; }),
        buttonTexts: btns.map(function (x) { return x.text; })
      });

      cards.push(Object.assign({ cardKey: cardKey }, baseCard));
    }

    return {
      cards: cards,
      allButtons: allButtons,
      totalRoots: roots.length,
      rejectedCandidates: rejectedCandidates
    };
  }

  function emitSnapshot(force) {
    if (!document.body) return;
    var res = scanCards();
    var sig = JSON.stringify(res.cards.map(function (c) {
      return [c.cardKey, c.title, c.buttons.map(function (b) { return b.role + ':' + b.text; })];
    }));
    if (!force && sig === lastSignature) return;
    lastSignature = sig;

    if (window.MuseWebBridge && window.MuseWebBridge.onSnapshot) {
      window.MuseWebBridge.onSnapshot(ACCOUNT_ID, JSON.stringify({
        url: window.location.href,
        title: document.title,
        cards: res.cards
      }));
    }
  }

  function scheduleScan() {
    if (debounceTimer) clearTimeout(debounceTimer);
    debounceTimer = setTimeout(function () {
      debounceTimer = null;
      emitSnapshot(false);
    }, 250);
  }

  function restartInterval() {
    if (scanTimer) clearInterval(scanTimer);
    var interval = Math.max(500, Number(config.scanIntervalMs) || 1500);
    scanTimer = setInterval(function () { emitSnapshot(false); }, interval);
  }

  function dispatchClick(el, attempt) {
    try {
      if (el.scrollIntoView) el.scrollIntoView({ block: 'center', inline: 'center' });
      if (el.focus) el.focus();
      var view = getView(el);
      var isNativeButton = el.tagName === 'BUTTON' || el.tagName === 'INPUT';
      if (!isNativeButton || attempt >= 2) {
        var rect = el.getBoundingClientRect();
        var x = Math.round(rect.left + rect.width / 2);
        var y = Math.round(rect.top + rect.height / 2);
        var opts = { bubbles: true, cancelable: true, view: view, clientX: x, clientY: y };
        el.dispatchEvent(new PointerEvent('pointerdown', opts));
        el.dispatchEvent(new MouseEvent('mousedown', opts));
        el.dispatchEvent(new PointerEvent('pointerup', opts));
        el.dispatchEvent(new MouseEvent('mouseup', opts));
        el.click();
      } else {
        el.click();
      }
      return { ok: true };
    } catch (err) {
      return { ok: false, error: String(err && err.message || err) };
    }
  }

  window.__museHubUpdateConfig = function (cfgJson) {
    try {
      var parsed = typeof cfgJson === 'string' ? JSON.parse(cfgJson) : cfgJson;
      config = Object.assign({}, DEFAULT_CONFIG, parsed);
      restartInterval();
      emitSnapshot(true);
    } catch (_e) {}
  };

  window.__museHubScanNow = function () {
    emitSnapshot(true);
  };

  window.__museHubClick = function (cmdJson) {
    var cmd;
    try { cmd = typeof cmdJson === 'string' ? JSON.parse(cmdJson) : cmdJson; } catch (_e) { return; }
    if (!cmd || !cmd.requestId) return;

    var entry = liveCardElements.get(cmd.cardKey);
    if (!entry || !entry.containerEl.isConnected) {
      scanCards();
      entry = liveCardElements.get(cmd.cardKey);
    }

    if (!entry) {
      if (window.MuseWebBridge) {
        window.MuseWebBridge.onClickResult(ACCOUNT_ID, JSON.stringify({
          requestId: cmd.requestId,
          ok: false,
          error: 'Elemen kartu tidak ditemukan di DOM'
        }));
      }
      return;
    }

    var targetEl = entry.buttonEls[cmd.buttonIndex];
    if ((!targetEl || !targetEl.isConnected) && cmd.buttonText) {
      var norm = normalizeText(cmd.buttonText);
      var idx = entry.buttonTexts.findIndex(function (t) { return normalizeText(t) === norm; });
      if (idx !== -1) targetEl = entry.buttonEls[idx];
    }

    if (!targetEl || !targetEl.isConnected || isDisabled(targetEl)) {
      if (window.MuseWebBridge) {
        window.MuseWebBridge.onClickResult(ACCOUNT_ID, JSON.stringify({
          requestId: cmd.requestId,
          ok: false,
          error: 'Tombol target tidak lagi tersedia atau nonaktif'
        }));
      }
      return;
    }

    var res = dispatchClick(targetEl, cmd.attempt || 1);
    if (window.MuseWebBridge) {
      window.MuseWebBridge.onClickResult(ACCOUNT_ID, JSON.stringify(Object.assign({ requestId: cmd.requestId }, res)));
    }
    setTimeout(function () { emitSnapshot(true); }, 250);
    setTimeout(function () { emitSnapshot(true); }, 750);
    setTimeout(function () { emitSnapshot(true); }, 1500);
  };

  window.__museHubInspect = function (requestId) {
    var res = scanCards();
    if (window.MuseWebBridge && window.MuseWebBridge.onInspectResult) {
      window.MuseWebBridge.onInspectResult(ACCOUNT_ID, JSON.stringify({
        requestId: requestId || '',
        url: window.location.href,
        title: document.title,
        viewport: { w: window.innerWidth || 0, h: window.innerHeight || 0 },
        totalRoots: res.totalRoots,
        autoApproveActive: Boolean(config.autoApprove && !config.globalPaused),
        detectedCards: res.cards,
        rejectedCandidates: res.rejectedCandidates.slice(0, 20),
        visibleButtons: res.allButtons.slice(0, 80).map(function (b) { return { text: b.text, role: b.role }; })
      }));
    }
  };

  // Expose helper for automated local verification in Node
  window.__museHubTestApi = {
    normalizeText: normalizeText,
    classifyButtonText: classifyButtonText,
    hasApprovalContext: hasApprovalContext,
    computeFingerprint: computeFingerprint,
    scanCards: scanCards
  };

  function boot() {
    if (!document.body) {
      window.addEventListener('DOMContentLoaded', boot, { once: true });
      return;
    }
    observer = new MutationObserver(scheduleScan);
    observer.observe(document.body, {
      childList: true,
      subtree: true,
      attributes: true,
      attributeFilter: ['class', 'style', 'aria-hidden', 'disabled', 'open']
    });
    restartInterval();
    emitSnapshot(true);
  }

  boot();
})();
