(function () {
  'use strict';

  var state = {
    page: 'home',
    accounts: [],
    autoApproveConfig: {},
    settings: { theme: 'dark-slate', viewMode: 'grid', collapsedHomeGroups: {} },
    runtimeSummaries: {},
    pendingCards: [],
    history: [],
    multiProfileSupported: false,
    searchHome: '',
    searchHist: '',
    filterHist: 'all'
  };

  var PLATFORM_META = {
    muse: { label: 'Muse AI', short: 'M', url: 'https://muse.ai', color: '#06b6d4' },
    simulator: { label: 'Simulator', short: 'SM', url: 'file:///android_asset/simulator.html', color: '#14b8a6' },
    chatgpt: { label: 'ChatGPT', short: 'G', url: 'https://chatgpt.com', color: '#10b981' },
    claude: { label: 'Claude', short: 'C', url: 'https://claude.ai', color: '#f59e0b' },
    gemini: { label: 'Gemini', short: 'Gm', url: 'https://gemini.google.com', color: '#8b5cf6' },
    custom: { label: 'Custom', short: 'AI', url: 'https://muse.ai', color: '#64748b' }
  };

  function bridge() {
    return window.AndroidHub || null;
  }

  function call(method, args) {
    var b = bridge();
    if (!b || typeof b[method] !== 'function') return null;
    try {
      return b[method].apply(b, args || []);
    } catch (_e) {
      return null;
    }
  }

  function esc(s) {
    return String(s || '').replace(/[&<>"']/g, function (c) {
      return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c];
    });
  }

  function toast(msg, kind) {
    var wrap = document.getElementById('toasts');
    var el = document.createElement('div');
    el.className = 'toast ' + (kind || '');
    el.textContent = msg;
    wrap.appendChild(el);
    setTimeout(function () { el.remove(); }, 2800);
  }

  function csvToArr(s) {
    return String(s || '').split(',').map(function (x) { return x.trim(); }).filter(Boolean);
  }

  function manualPendingCount() {
    return state.pendingCards.filter(function (c) {
      return c.status === 'manual' || c.status === 'blocked_safety' || c.status === 'blocked_filter' || c.status === 'failed';
    }).length;
  }

  function sortedAccounts(list) {
    return list.slice().sort(function (a, b) {
      if (Boolean(a.pinned) !== Boolean(b.pinned)) return a.pinned ? -1 : 1;
      return String(b.lastActivityAt || '').localeCompare(String(a.lastActivityAt || ''));
    });
  }

  function groupAccounts(list) {
    var order = ['muse', 'simulator', 'chatgpt', 'claude', 'gemini', 'custom'];
    var map = {};
    sortedAccounts(list).forEach(function (a) {
      var k = a.platform || 'custom';
      if (!map[k]) map[k] = [];
      map[k].push(a);
    });
    return Object.keys(map).sort(function (a, b) {
      var ia = order.indexOf(a), ib = order.indexOf(b);
      return (ia === -1 ? 99 : ia) - (ib === -1 ? 99 : ib);
    }).map(function (k) { return [k, map[k]]; });
  }

  function applyTheme() {
    var theme = (state.settings && state.settings.theme) || 'dark-slate';
    document.documentElement.setAttribute('data-theme', theme);
    document.querySelectorAll('.theme-btn').forEach(function (b) {
      b.classList.toggle('active', b.dataset.theme === theme);
    });
  }

  function renderTopAndNav() {
    var paused = Boolean(state.autoApproveConfig.globalPaused);
    var dot = document.getElementById('topPauseDot');
    dot.className = 'dot' + (paused ? ' paused' : '');
    document.getElementById('topPauseLabel').textContent = paused ? 'Dijeda' : 'Aktif';
    var autoCount = state.accounts.filter(function (a) { return a.autoApprove; }).length;
    document.getElementById('topbarSub').textContent = paused ? 'Auto-Approve dijeda' : (autoCount + ' akun Auto-Tinjau');

    var pCount = manualPendingCount();
    var badge = document.getElementById('navPendingBadge');
    badge.textContent = String(pCount);
    badge.style.display = pCount > 0 ? 'inline-block' : 'none';
  }

  function renderHome() {
    document.getElementById('stAccounts').textContent = String(state.accounts.length);
    document.getElementById('stAuto').textContent = String(state.accounts.filter(function (a) { return a.autoApprove; }).length);
    document.getElementById('stPending').textContent = String(manualPendingCount());
    document.getElementById('stPosted').textContent = String(state.history.filter(function (h) { return h.status === 'auto_approved'; }).length);

    var mode = (state.settings && state.settings.viewMode) || 'grid';
    document.querySelectorAll('.seg-btn[data-mode]').forEach(function (b) {
      b.classList.toggle('active', b.dataset.mode === mode);
    });

    var q = state.searchHome.trim().toLowerCase();
    var filtered = state.accounts.filter(function (a) {
      return !q || a.name.toLowerCase().indexOf(q) !== -1 || (a.url || '').toLowerCase().indexOf(q) !== -1;
    });

    var wrap = document.getElementById('homeGroups');
    if (filtered.length === 0) {
      wrap.innerHTML = '<div class="empty"><strong>Belum ada akun</strong><p class="muted">Tambahkan akun Muse AI atau coba Simulator untuk menguji Auto-Tinjau 2 langkah.</p></div>';
      return;
    }

    var collapsed = (state.settings && state.settings.collapsedHomeGroups) || {};
    wrap.innerHTML = '';

    groupAccounts(filtered).forEach(function (entry) {
      var plat = entry[0], list = entry[1];
      var meta = PLATFORM_META[plat] || PLATFORM_META.custom;
      var isCol = Boolean(collapsed[plat]);

      var grp = document.createElement('div');
      grp.className = 'group';
      var head = document.createElement('button');
      head.className = 'group-head';
      head.innerHTML = '<span>' + (isCol ? '▸ ' : '▾ ') + esc(meta.label) + '</span><span class="chip">' + list.length + '</span>';
      head.onclick = function () {
        var patch = {};
        patch[plat] = !isCol;
        call('updateSettings', [JSON.stringify({ collapsedHomeGroups: patch })]);
      };

      var body = document.createElement('div');
      body.className = 'group-body' + (isCol ? ' collapsed' : '');
      var grid = document.createElement('div');
      grid.className = 'acc-wrap mode-' + mode;

      list.forEach(function (acc) {
        var sum = state.runtimeSummaries[acc.id] || {};
        var init = acc.emoji || meta.short;
        var card = document.createElement('div');
        card.className = 'acc-card';
        card.innerHTML =
          '<div class="acc-top">' +
          '<div class="avatar" style="background:' + esc(acc.color || meta.color) + '">' + esc(init) + '</div>' +
          '<div style="min-width:0;flex:1;">' +
          '<div class="acc-name">' + (acc.pinned ? '★ ' : '') + esc(acc.name) + '</div>' +
          '<div class="acc-url">' + esc(acc.url) + '</div>' +
          '</div></div>' +
          '<div class="acc-meta-row">' +
          '<span class="chip ' + (sum.awake ? 'ok' : '') + '">' + (sum.awake ? 'Aktif' : 'Tidur') + '</span>' +
          '<span class="chip ' + (acc.autoApprove ? 'accent' : '') + '">' + (acc.autoApprove ? 'Auto ON' : 'Manual') + '</span>' +
          '</div>' +
          '<div class="acc-btns">' +
          '<button class="btn primary sm" data-a="open">' + (sum.awake ? 'Buka' : 'Bangun') + '</button>' +
          '<button class="btn secondary sm btn-sec-act" data-a="edit">Edit</button>' +
          '<button class="btn danger sm btn-sec-act" data-a="del">Hapus</button>' +
          '</div>';

        card.querySelector('[data-a="open"]').onclick = function () { call('openAccount', [acc.id]); };
        card.querySelector('[data-a="edit"]').onclick = function () { openAccModal(acc); };
        card.querySelector('[data-a="del"]').onclick = function () {
          if (confirm('Hapus akun "' + acc.name + '"?')) {
            call('deleteAccount', [acc.id]);
            toast('Akun dihapus', 'ok');
          }
        };
        grid.appendChild(card);
      });

      body.appendChild(grid);
      grp.appendChild(head);
      grp.appendChild(body);
      wrap.appendChild(grp);
    });
  }

  function renderAuto() {
    var cfg = state.autoApproveConfig || {};
    var paused = Boolean(cfg.globalPaused);
    document.getElementById('pauseBanner').classList.toggle('paused', paused);
    document.getElementById('bannerTitle').textContent = paused ? 'Auto-Approve Dijeda' : 'Auto-Approve Berjalan';
    document.getElementById('btnBannerPause').textContent = paused ? 'Lanjutkan' : 'Jeda';

    var listEl = document.getElementById('autoAccList');
    if (state.accounts.length === 0) {
      listEl.innerHTML = '<div class="muted">Belum ada akun terdaftar.</div>';
    } else {
      listEl.innerHTML = '';
      sortedAccounts(state.accounts).forEach(function (acc) {
        var row = document.createElement('div');
        row.className = 'toggle-row';
        row.innerHTML =
          '<div class="toggle-row-head"><div class="avatar" style="width:26px;height:26px;font-size:11px;background:' + esc(acc.color) + '">' + esc(acc.emoji || 'M') + '</div><span>' + esc(acc.name) + '</span></div>' +
          '<div class="toggle-row-opts">' +
          '<label><input type="checkbox" data-k="auto" ' + (acc.autoApprove ? 'checked' : '') + ' /> Auto-Approve</label>' +
          '<label><input type="checkbox" data-k="rev" ' + (acc.autoReviewStep !== false ? 'checked' : '') + ' /> Auto-Tinjau</label>' +
          '</div>';
        row.querySelector('[data-k="auto"]').onchange = function (e) {
          call('updateAccount', [acc.id, JSON.stringify({ autoApprove: e.target.checked })]);
        };
        row.querySelector('[data-k="rev"]').onchange = function (e) {
          call('updateAccount', [acc.id, JSON.stringify({ autoReviewStep: e.target.checked })]);
        };
        listEl.appendChild(row);
      });
    }

    document.getElementById('cfgPreferred').value = cfg.preferredButton || 'allow_once';
    document.getElementById('cfgFilter').value = cfg.filterMode || 'all_except_deny';
    document.getElementById('cfgDelay').value = cfg.clickDelayMs != null ? cfg.clickDelayMs : 600;
    document.getElementById('cfgScan').value = cfg.scanIntervalMs != null ? cfg.scanIntervalMs : 1500;
    document.getElementById('cfgAutoReview').checked = cfg.autoReviewStep !== false;
    document.getElementById('cfgDeny').value = (cfg.denyKeywords || []).join(', ');
    document.getElementById('cfgAllow').value = (cfg.allowKeywords || []).join(', ');
    document.getElementById('cfgReviewLbl').value = (cfg.reviewButtonLabels || []).join(', ');
    document.getElementById('cfgOnceLbl').value = (cfg.allowOnceLabels || []).join(', ');
    document.getElementById('cfgAlwaysLbl').value = (cfg.alwaysAllowLabels || []).join(', ');
    document.getElementById('cfgGenericLbl').value = (cfg.allowGenericLabels || []).join(', ');

    var sel = document.getElementById('inspectSelect');
    var prev = sel.value;
    sel.innerHTML = '';
    state.accounts.forEach(function (a) {
      var o = document.createElement('option');
      o.value = a.id;
      var awake = (state.runtimeSummaries[a.id] || {}).awake;
      o.textContent = (awake ? '● ' : '○ ') + a.name;
      sel.appendChild(o);
    });
    if (prev && state.accounts.some(function (a) { return a.id === prev; })) sel.value = prev;
  }

  function renderDecisions() {
    var wrap = document.getElementById('decisionsList');
    if (state.pendingCards.length === 0) {
      wrap.innerHTML = '<div class="empty"><strong>Semua beres!</strong><p class="muted">Tidak ada kartu menunggu keputusan.</p></div>';
      return;
    }
    wrap.innerHTML = '';
    state.pendingCards.forEach(function (c) {
      var cls = c.status === 'blocked_safety' ? 'safety' : (c.status === 'manual' ? 'manual' : '');
      var el = document.createElement('div');
      el.className = 'dec-card ' + cls;
      el.innerHTML =
        '<div style="display:flex;justify-content:space-between;margin-bottom:5px;">' +
        '<span class="chip">' + esc(c.accountName) + '</span>' +
        '<span class="chip ' + (c.status === 'blocked_safety' ? 'danger' : 'warn') + '">' + esc(c.status) + '</span></div>' +
        '<strong>' + esc(c.title) + '</strong>' +
        '<p class="muted" style="margin:4px 0 9px;">' + esc((c.decision && c.decision.reason) || c.snippet || '') + '</p>' +
        '<div class="acc-btns">' +
        '<button class="btn ok sm" data-a="ok">Izinkan</button>' +
        '<button class="btn danger sm" data-a="no">Tolak</button>' +
        '<button class="btn secondary sm" data-a="open">Buka</button>' +
        '</div>';
      el.querySelector('[data-a="ok"]').onclick = function () { call('approveCard', [c.accountId, c.cardKey]); };
      el.querySelector('[data-a="no"]').onclick = function () { call('denyCard', [c.accountId, c.cardKey]); };
      el.querySelector('[data-a="open"]').onclick = function () { call('openAccount', [c.accountId]); };
      wrap.appendChild(el);
    });
  }

  function renderHistory() {
    var q = state.searchHist.trim().toLowerCase();
    var st = state.filterHist;
    var items = state.history.filter(function (h) {
      if (st !== 'all' && h.status !== st) return false;
      if (!q) return true;
      return (h.accountName || '').toLowerCase().indexOf(q) !== -1 ||
        (h.cardTitle || '').toLowerCase().indexOf(q) !== -1;
    });
    var wrap = document.getElementById('historyList');
    if (items.length === 0) {
      wrap.innerHTML = '<div class="empty">Belum ada riwayat.</div>';
      return;
    }
    wrap.innerHTML = '';
    items.forEach(function (h) {
      var cls = h.status === 'auto_approved' ? 'ok' : (h.status === 'denied' || h.status === 'failed' ? 'bad' : '');
      var el = document.createElement('div');
      el.className = 'hist-card ' + cls;
      el.innerHTML =
        '<div style="display:flex;justify-content:space-between;"><strong>' + esc(h.accountName) + '</strong><span class="chip">' + esc(h.status) + '</span></div>' +
        '<div style="margin-top:3px;font-weight:600;">' + esc(h.cardTitle) + '</div>' +
        '<div class="muted">' + esc(h.reason || h.actionLabel || '') + ' • ' + new Date(h.timestamp).toLocaleString('id-ID') + '</div>';
      wrap.appendChild(el);
    });
  }

  function renderSettings() {
    var s = state.settings || {};
    document.getElementById('setBgService').checked = s.backgroundServiceEnabled !== false;
    document.getElementById('setNotif').checked = s.desktopNotifications !== false;
    document.getElementById('multiProfileInfo').textContent = state.multiProfileSupported
      ? '✅ Multi-Profile WebView didukung penuh (setiap akun terisolasi).'
      : '⚠️ WebView HP ini belum mendukung Multi-Profile (perbarui Android System WebView di Play Store untuk isolasi penuh).';
  }

  function renderAll() {
    applyTheme();
    renderTopAndNav();
    if (state.page === 'home') renderHome();
    if (state.page === 'auto') renderAuto();
    if (state.page === 'decisions') renderDecisions();
    if (state.page === 'history') renderHistory();
    if (state.page === 'settings') renderSettings();
  }

  function switchPage(page) {
    state.page = page;
    document.querySelectorAll('.page').forEach(function (p) { p.classList.toggle('active', p.id === 'page-' + page); });
    document.querySelectorAll('.bnav-item').forEach(function (b) { b.classList.toggle('active', b.dataset.page === page); });
    renderAll();
  }

  function openAccModal(acc) {
    var isEdit = Boolean(acc);
    document.getElementById('accModalTitle').textContent = isEdit ? 'Edit Akun' : 'Tambah Akun';
    document.getElementById('fId').value = isEdit ? acc.id : '';
    document.getElementById('fPlatform').value = isEdit ? acc.platform : 'muse';
    document.getElementById('fName').value = isEdit ? acc.name : '';
    document.getElementById('fUrl').value = isEdit ? acc.url : 'https://muse.ai';
    document.getElementById('fColor').value = isEdit ? acc.color : '#06b6d4';
    document.getElementById('fEmoji').value = isEdit ? (acc.emoji || '') : '';
    document.getElementById('fAuto').checked = isEdit ? Boolean(acc.autoApprove) : true;
    document.getElementById('fReview').checked = isEdit ? acc.autoReviewStep !== false : true;
    document.getElementById('accModal').classList.remove('hidden');
  }

  function closeAccModal() {
    document.getElementById('accModal').classList.add('hidden');
  }

  function addLabel(field, label) {
    var cur = (state.autoApproveConfig && state.autoApproveConfig[field]) || [];
    if (cur.some(function (x) { return x.toLowerCase() === label.toLowerCase(); })) {
      toast('Label sudah ada', '');
      return;
    }
    var patch = {};
    patch[field] = cur.concat([label]);
    call('updateAutoApproveConfig', [JSON.stringify(patch)]);
    toast('Label "' + label + '" ditambahkan!', 'ok');
  }

  window.__museDashboardSync = function (payloadJson) {
    try {
      var data = typeof payloadJson === 'string' ? JSON.parse(payloadJson) : payloadJson;
      state.accounts = data.accounts || [];
      state.autoApproveConfig = data.autoApproveConfig || {};
      state.settings = data.settings || state.settings;
      state.runtimeSummaries = data.runtimeSummaries || {};
      state.pendingCards = data.pendingCards || [];
      state.history = data.history || [];
      if (typeof data.multiProfileSupported === 'boolean') {
        state.multiProfileSupported = data.multiProfileSupported;
      }
      renderAll();
    } catch (_e) {}
  };

  window.__museDashboardNavigate = function (page) {
    switchPage(page || 'home');
  };

  window.__museInspectResult = function (json) {
    var out = document.getElementById('inspectOut');
    var data;
    try { data = typeof json === 'string' ? JSON.parse(json) : json; } catch (_e) { return; }
    if (data.error) {
      out.innerHTML = '<span class="chip danger">' + esc(data.error) + '</span>';
      return;
    }
    var vp = data.viewport ? (data.viewport.w + '×' + data.viewport.h) : '?';
    var cardsHtml = (data.detectedCards || []).map(function (c) {
      return '<div style="margin-top:6px;"><strong>' + esc(c.title) + '</strong> (' + c.buttons.length + ' tombol)</div>';
    }).join('');
    var rej = data.rejectedCandidates || [];
    var rejHtml = rej.length > 0
      ? '<div style="margin-top:8px;"><strong>Kandidat Ditolak (' + rej.length + '):</strong>' +
        rej.map(function (r) {
          return '<div class="muted">• "' + esc(r.text) + '" [' + esc(r.role) + '] → ' + esc(r.reason) + '</div>';
        }).join('') + '</div>'
      : '';

    out.innerHTML =
      '<div style="display:flex;justify-content:space-between;align-items:center;gap:6px;margin-bottom:6px;">' +
      '<span class="chip">Viewport: ' + esc(vp) + ' • Roots: ' + esc(data.totalRoots || 1) + '</span>' +
      '<button class="btn secondary sm" id="btnCopyInsp">Salin Debug JSON</button></div>' +
      '<div><strong>URL:</strong> ' + esc(data.url) + '</div>' +
      '<div><strong>Kartu Terdeteksi:</strong> ' + (data.detectedCards || []).length + cardsHtml + '</div>' +
      rejHtml +
      '<div style="margin-top:8px;"><strong>Tombol Terlihat (' + (data.visibleButtons || []).length + '):</strong></div>' +
      '<div class="pill-list" id="inspList"></div>';

    var copyBtn = document.getElementById('btnCopyInsp');
    if (copyBtn) {
      copyBtn.onclick = function () {
        var text = JSON.stringify(data, null, 2);
        if (navigator.clipboard && navigator.clipboard.writeText) {
          navigator.clipboard.writeText(text).then(function () {
            toast('Debug JSON disalin!', 'ok');
          }).catch(function () {
            prompt('Salin Debug JSON:', text);
          });
        } else {
          prompt('Salin Debug JSON:', text);
        }
      };
    }

    var list = document.getElementById('inspList');
    (data.visibleButtons || []).forEach(function (b) {
      var pill = document.createElement('span');
      pill.className = 'insp-pill';
      pill.innerHTML = '<span>' + esc(b.text) + '</span><small>(' + esc(b.role) + ')</small>';
      if (b.role === 'other') {
        var rBtn = document.createElement('button');
        rBtn.textContent = '+Tinjau';
        rBtn.onclick = function () { addLabel('reviewButtonLabels', b.text); };
        var aBtn = document.createElement('button');
        aBtn.textContent = '+Izinkan';
        aBtn.onclick = function () { addLabel('allowGenericLabels', b.text); };
        pill.appendChild(rBtn);
        pill.appendChild(aBtn);
      }
      list.appendChild(pill);
    });
  };

  window.__museToast = function (msg, kind) { toast(msg, kind); };

  function bind() {
    document.querySelectorAll('.bnav-item').forEach(function (b) {
      b.onclick = function () { switchPage(b.dataset.page); };
    });
    document.getElementById('topPauseBtn').onclick = function () {
      call('updateAutoApproveConfig', [JSON.stringify({ globalPaused: !state.autoApproveConfig.globalPaused })]);
    };
    document.getElementById('btnBannerPause').onclick = function () {
      call('updateAutoApproveConfig', [JSON.stringify({ globalPaused: !state.autoApproveConfig.globalPaused })]);
    };
    document.getElementById('btnAddAcc').onclick = function () { openAccModal(null); };
    document.getElementById('btnSim').onclick = function () { call('addSimulatorAccount', []); };
    document.getElementById('btnRefreshAll').onclick = function () {
      call('refreshAllAccounts', []);
      toast('Menyegarkan semua akun...', '');
    };
    document.querySelectorAll('.seg-btn[data-mode]').forEach(function (b) {
      b.onclick = function () { call('updateSettings', [JSON.stringify({ viewMode: b.dataset.mode })]); };
    });
    document.getElementById('homeSearch').oninput = function (e) { state.searchHome = e.target.value; renderHome(); };
    document.getElementById('histSearch').oninput = function (e) { state.searchHist = e.target.value; renderHistory(); };
    document.getElementById('histFilter').onchange = function (e) { state.filterHist = e.target.value; renderHistory(); };
    document.getElementById('btnClearHist').onclick = function () {
      if (state.history.length > 0 && confirm('Hapus semua ' + state.history.length + ' riwayat?')) {
        call('clearHistory', []);
      }
    };

    document.getElementById('btnBulkOn').onclick = function () {
      if (confirm('Nyalakan Auto-Approve untuk semua akun Muse?')) call('bulkSetAutoApprove', ['muse_like', true]);
    };
    document.getElementById('btnBulkOff').onclick = function () {
      call('bulkSetAutoApprove', ['', false]);
    };
    document.getElementById('btnSaveCfg').onclick = function () {
      call('updateAutoApproveConfig', [JSON.stringify({
        preferredButton: document.getElementById('cfgPreferred').value,
        filterMode: document.getElementById('cfgFilter').value,
        clickDelayMs: Number(document.getElementById('cfgDelay').value) || 600,
        scanIntervalMs: Number(document.getElementById('cfgScan').value) || 1500,
        autoReviewStep: document.getElementById('cfgAutoReview').checked,
        denyKeywords: csvToArr(document.getElementById('cfgDeny').value),
        allowKeywords: csvToArr(document.getElementById('cfgAllow').value),
        reviewButtonLabels: csvToArr(document.getElementById('cfgReviewLbl').value),
        allowOnceLabels: csvToArr(document.getElementById('cfgOnceLbl').value),
        alwaysAllowLabels: csvToArr(document.getElementById('cfgAlwaysLbl').value),
        allowGenericLabels: csvToArr(document.getElementById('cfgGenericLbl').value)
      })]);
      toast('Pengaturan disimpan!', 'ok');
    };
    document.getElementById('btnInspect').onclick = function () {
      var id = document.getElementById('inspectSelect').value;
      if (!id) return;
      document.getElementById('inspectOut').textContent = 'Memindai...';
      call('inspectDom', [id]);
    };

    document.querySelectorAll('.theme-btn').forEach(function (b) {
      b.onclick = function () { call('updateSettings', [JSON.stringify({ theme: b.dataset.theme })]); };
    });
    document.getElementById('setBgService').onchange = function (e) {
      call('updateSettings', [JSON.stringify({ backgroundServiceEnabled: e.target.checked })]);
    };
    document.getElementById('setNotif').onchange = function (e) {
      call('updateSettings', [JSON.stringify({ desktopNotifications: e.target.checked })]);
    };
    document.getElementById('btnBatteryOpt').onclick = function () { call('requestBatteryOptimization', []); };
    document.getElementById('btnExport').onclick = function () { call('exportConfig', []); };
    document.getElementById('btnImport').onclick = function () { call('importConfig', []); };

    document.getElementById('fPlatform').onchange = function (e) {
      var meta = PLATFORM_META[e.target.value];
      if (meta && !document.getElementById('fId').value) {
        document.getElementById('fUrl').value = meta.url;
        document.getElementById('fColor').value = meta.color;
      }
    };
    document.getElementById('accModalClose').onclick = closeAccModal;
    document.getElementById('accCancel').onclick = closeAccModal;
    document.getElementById('accForm').onsubmit = function (e) {
      e.preventDefault();
      var id = document.getElementById('fId').value;
      var payload = {
        platform: document.getElementById('fPlatform').value,
        name: document.getElementById('fName').value.trim(),
        url: document.getElementById('fUrl').value.trim(),
        color: document.getElementById('fColor').value,
        emoji: document.getElementById('fEmoji').value.trim(),
        autoApprove: document.getElementById('fAuto').checked,
        autoReviewStep: document.getElementById('fReview').checked
      };
      if (id) {
        call('updateAccount', [id, JSON.stringify(payload)]);
        toast('Akun diperbarui', 'ok');
      } else {
        call('addAccount', [JSON.stringify(payload)]);
        toast('Akun ditambahkan', 'ok');
      }
      closeAccModal();
    };
  }

  bind();
  var initial = call('getStateJson', []);
  if (initial) window.__museDashboardSync(initial);
})();
