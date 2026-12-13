/* SCode editor shell. Talks to the Android layer through window.SCodeNative. */
(function () {
  'use strict';

  const N = window.SCodeNative;
  const $ = (id) => document.getElementById(id);
  const state = {
    root: '',
    info: {},
    tabs: [],
    activeId: null,
    expanded: new Set(),
    treeCache: {},
    settings: { port: 8080, fontSize: 14, autosave: true, serverMode: 'auto' },
    server: { running: false, port: 8080, mode: 'off', url: '' },
    linux: {},
    term: null,
    fit: null,
    termMode: 'host',
    termStarted: false,
    consoleOpen: false,
    panel: 'preview'
  };
  let cm = null;
  let autosaveTimer = null;
  const previewState = { url: '' };

  // ------------------------------------------------------------------ utils

  function api(method) {
    const args = Array.prototype.slice.call(arguments, 1);
    try {
      const raw = N[method].apply(N, args);
      if (typeof raw === 'string') return JSON.parse(raw);
      if (raw === undefined) return { ok: true };
      return raw;
    } catch (e) {
      console.error(method, e);
      return { ok: false, error: e.message };
    }
  }

  function toast(message, ms) {
    const node = $('toast');
    node.textContent = message;
    node.classList.add('show');
    clearTimeout(toast._t);
    toast._t = setTimeout(() => node.classList.remove('show'), ms || 1900);
  }

  function esc(text) {
    return String(text == null ? '' : text)
      .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;');
  }

  function b64encode(str) {
    const bytes = new TextEncoder().encode(str);
    let bin = '';
    for (let i = 0; i < bytes.length; i++) bin += String.fromCharCode(bytes[i]);
    return btoa(bin);
  }

  function b64decode(b64) {
    const bin = atob(b64);
    const out = new Uint8Array(bin.length);
    for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
    return out;
  }

  function baseName(path) {
    return String(path).split('/').filter(Boolean).pop() || '';
  }

  function dirName(rel) {
    const parts = String(rel).split('/');
    parts.pop();
    return parts.join('/');
  }

  function modeFor(rel) {
    const ext = (rel.split('.').pop() || '').toLowerCase();
    if (ext === 'php' || ext === 'phtml') return 'application/x-httpd-php';
    if (ext === 'html' || ext === 'htm') return 'htmlmixed';
    if (ext === 'js' || ext === 'mjs' || ext === 'jsx') return 'javascript';
    if (ext === 'css' || ext === 'scss' || ext === 'less') return 'css';
    if (ext === 'json') return 'application/json';
    if (ext === 'md' || ext === 'markdown') return 'markdown';
    if (ext === 'xml' || ext === 'svg') return 'xml';
    return null;
  }

  function langLabel(rel) {
    const ext = (String(rel).split('.').pop() || '').toLowerCase();
    const map = {
      php: 'PHP', html: 'HTML', htm: 'HTML', css: 'CSS', js: 'JavaScript',
      mjs: 'JavaScript', json: 'JSON', md: 'Markdown', xml: 'XML', svg: 'SVG',
      txt: 'Plain Text', sql: 'SQL'
    };
    return map[ext] || (ext ? ext.toUpperCase() : 'Plain');
  }

  // -------------------------------------------------------------- svg icons

  const ICON_PATHS = {
    folder: '<path d="M3 7a2 2 0 012-2h4l2 2h8a2 2 0 012 2v8a2 2 0 01-2 2H5a2 2 0 01-2-2z"/>',
    folderOpen: '<path d="M3 7a2 2 0 012-2h4l2 2h8a2 2 0 012 2v1H3z"/><path d="M3 10h18l-2 8H5z"/>',
    file: '<path d="M6 3h7l5 5v13H6z"/><path d="M13 3v5h5"/>',
    fileCode: '<path d="M6 3h7l5 5v13H6z"/><path d="M13 3v5h5"/><path d="M10 13l-2 2 2 2"/><path d="M14 13l2 2-2 2"/>',
    pencil: '<path d="M4 20h4l10-10-4-4L4 16z"/><path d="M14 6l4 4"/>',
    copy: '<rect x="9" y="9" width="11" height="11" rx="2"/><path d="M5 15V5a2 2 0 012-2h8"/>',
    terminal: '<rect x="3" y="4" width="18" height="16" rx="2"/><path d="M7 9l3 2.5L7 14"/><path d="M13 14h4"/>',
    trash: '<path d="M4 7h16"/><path d="M9 7V5h6v2"/><path d="M6 7l1 13h10l1-13"/><path d="M10 11v6M14 11v6"/>',
    save: '<path d="M5 3h11l3 3v15H5z"/><path d="M8 3v6h7V3"/><rect x="8" y="13" width="8" height="8"/>',
    saveAll: '<path d="M3 7h4"/><path d="M7 3h10l3 3v12H7z"/><path d="M10 3v5h6V3"/><path d="M3 11v8h11"/>',
    search: '<circle cx="11" cy="11" r="6"/><path d="M16 16l4 4"/>',
    stop: '<rect x="6" y="6" width="12" height="12" rx="2"/>',
    broom: '<path d="M4 20l6-6"/><path d="M9 13l7-7 4 4-7 7z"/><path d="M13 9l4 4"/>',
    refresh: '<path d="M20 11a8 8 0 10-2.3 6.3"/><path d="M20 5v6h-6"/>',
    settings: '<circle cx="12" cy="12" r="3"/><path d="M4 12h2M18 12h2M12 4v2M12 18v2M6.3 6.3l1.4 1.4M16.3 16.3l1.4 1.4M17.7 6.3l-1.4 1.4M7.7 16.3l-1.4 1.4"/>',
    info: '<circle cx="12" cy="12" r="8"/><path d="M12 11v5"/><circle cx="12" cy="8" r="1" fill="currentColor" stroke="none"/>',
    chevron: '<path d="M9 6l6 6-6 6"/>',
    play: '<path d="M8 5v14l11-7z" fill="currentColor" stroke="none"/>'
  };

  function ico(name, size) {
    const d = ICON_PATHS[name] || ICON_PATHS.file;
    const s = size || 18;
    return '<svg class="ic" viewBox="0 0 24 24" width="' + s + '" height="' + s
      + '" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round">'
      + d + '</svg>';
  }

  const BADGES = {
    php: ['PHP', '#a78bfa'], html: ['&lt;', '#fb923c'], htm: ['&lt;', '#fb923c'],
    css: ['CSS', '#38bdf8'], js: ['JS', '#facc15'], mjs: ['JS', '#facc15'],
    json: ['{}', '#fbbf24'], md: ['MD', '#94a3b8'], txt: ['TXT', '#64748b'],
    svg: ['SVG', '#34d399'], png: ['IMG', '#34d399'], jpg: ['IMG', '#34d399'],
    jpeg: ['IMG', '#34d399'], gif: ['IMG', '#34d399'], webp: ['IMG', '#34d399'],
    sql: ['SQL', '#f472b6']
  };

  function badge(entry) {
    if (entry.dir) return [ico('folder', 16), '#60a5fa'];
    const ext = (entry.name.split('.').pop() || '').toLowerCase();
    return BADGES[ext] || [(ext.slice(0, 3) || '·').toUpperCase(), '#64748b'];
  }

  // --------------------------------------------------------------- settings

  function loadSettings() {
    try {
      const saved = JSON.parse(localStorage.getItem('scode.settings') || '{}');
      Object.assign(state.settings, saved);
    } catch (e) { /* ignore */ }
  }

  function saveSettings() {
    localStorage.setItem('scode.settings', JSON.stringify(state.settings));
  }

  // ------------------------------------------------------------------ sheets

  function openSheet(id) {
    closeSheets();
    const sheet = $(id);
    if (!sheet) return;
    sheet.classList.add('open');
    $('scrim').classList.add('show');
  }

  function closeSheets() {
    ['menu-sheet', 'linux-sheet', 'settings-sheet', 'action-sheet'].forEach((id) => {
      const node = $(id);
      if (node) node.classList.remove('open');
    });
    $('scrim').classList.remove('show');
  }

  function prompt(title, defaultValue, placeholder) {
    return new Promise((resolve) => {
      $('dialog-title').textContent = title;
      const input = $('dialog-input');
      input.value = defaultValue || '';
      input.placeholder = placeholder || '';
      $('dialog').classList.add('show');
      setTimeout(() => input.focus(), 120);
      const done = (value) => {
        $('dialog').classList.remove('show');
        $('dialog-ok').onclick = null;
        $('dialog-cancel').onclick = null;
        input.onkeydown = null;
        resolve(value);
      };
      $('dialog-ok').onclick = () => done(input.value.trim() || null);
      $('dialog-cancel').onclick = () => done(null);
      input.onkeydown = (ev) => {
        if (ev.key === 'Enter') done(input.value.trim() || null);
        if (ev.key === 'Escape') done(null);
      };
    });
  }

  function confirmAction(title, message) {
    return prompt(title, '', message).then((v) => v !== null);
  }

  // ------------------------------------------------------------------ editor

  function initEditor() {
    cm = CodeMirror.fromTextArea($('code'), {
      mode: null,
      lineNumbers: true,
      lineWrapping: true,
      indentUnit: 2,
      tabSize: 2,
      indentWithTabs: false,
      autoCloseBrackets: true,
      matchBrackets: true,
      matchTags: { bothTags: true },
      styleActiveLine: true,
      autofocus: false,
      extraKeys: {
        'Ctrl-S': () => saveActive(),
        'Cmd-S': () => saveActive(),
        'Ctrl-F': 'find',
        'Cmd-F': 'find',
        'Ctrl-/': 'toggleComment',
        'Cmd-/': 'toggleComment',
        'Tab': (editor) => {
          if (editor.somethingSelected()) editor.indentSelection('add');
          else editor.replaceSelection('  ', 'end');
        }
      }
    });
    cm.setOption('theme', 'default');
    cm.on('change', () => {
      const tab = activeTab();
      if (!tab) return;
      tab.dirty = true;
      renderTabs();
      updateTitle();
      if (state.settings.autosave) {
        clearTimeout(autosaveTimer);
        autosaveTimer = setTimeout(() => saveTab(tab, true), 900);
      }
    });
    cm.on('cursorActivity', updateCursor);
    cm.on('swapDoc', () => setTimeout(() => { try { cm.refresh(); } catch (e) { } }, 0));
    updateFontSize();
  }

  function updateFontSize() {
    document.documentElement.style.setProperty('--editor-font', state.settings.fontSize + 'px');
    if (cm) setTimeout(() => { try { cm.refresh(); } catch (e) { } }, 30);
  }

  function activeTab() {
    return state.tabs.find((t) => t.id === state.activeId) || null;
  }

  function openFile(path) {
    const existing = state.tabs.find((t) => t.path === path);
    if (existing) {
      activateTab(existing);
      return;
    }
    const res = api('fsRead', path);
    if (!res.ok) {
      toast(res.error || '打开失败');
      return;
    }
    const rel = res.rel || baseName(path);
    const mode = modeFor(rel);
    const tab = {
      id: path,
      path: path,
      rel: rel,
      name: baseName(rel),
      mode: mode,
      dirty: false,
      doc: CodeMirror.Doc(res.content, mode)
    };
    state.tabs.push(tab);
    activateTab(tab);
    localStorage.setItem('scode.lastFile', path);
  }

  function activateTab(tab) {
    state.activeId = tab.id;
    cm.swapDoc(tab.doc);
    cm.setOption('mode', tab.mode);
    $('welcome').classList.add('hidden');
    renderTabs();
    updateTitle();
    updateStatusLang();
    updateCursor();
    setTimeout(() => { try { cm.refresh(); cm.focus(); } catch (e) { } }, 40);
  }

  function closeTab(tab) {
    if (tab.dirty && state.settings.autosave) saveTab(tab, true);
    const index = state.tabs.indexOf(tab);
    state.tabs.splice(index, 1);
    if (state.activeId === tab.id) {
      const next = state.tabs[index] || state.tabs[index - 1] || null;
      if (next) activateTab(next);
      else {
        state.activeId = null;
        $('welcome').classList.remove('hidden');
        renderTabs();
        updateTitle();
      }
    } else {
      renderTabs();
    }
  }

  function saveTab(tab, silent) {
    if (!tab) return;
    const editing = tab.id === state.activeId;
    const content = editing ? cm.getValue() : tab.doc.getValue();
    const res = api('fsWrite', tab.path, content);
    if (!res.ok) {
      toast('保存失败: ' + res.error);
      return;
    }
    tab.dirty = false;
    renderTabs();
    updateTitle();
    if (!silent) toast('已保存 ' + tab.name);
  }

  function saveActive() {
    const tab = activeTab();
    if (!tab) return;
    saveTab(tab, false);
  }

  function saveAll() {
    state.tabs.forEach((t) => saveTab(t, true));
    toast('全部已保存');
  }

  function renderTabs() {
    const host = $('tabbar');
    host.innerHTML = '';
    state.tabs.forEach((tab) => {
      const node = document.createElement('div');
      node.className = 'tab' + (tab.id === state.activeId ? ' active' : '');
      node.dataset.path = tab.path;
      node.innerHTML = '<span class="tname">' + esc(tab.name) + '</span>'
        + (tab.dirty ? '<span class="tdot"></span>' : '')
        + '<span class="tclose">×</span>';
      node.addEventListener('click', (ev) => {
        if (ev.target.classList.contains('tclose')) {
          ev.stopPropagation();
          closeTab(tab);
        } else {
          activateTab(tab);
        }
      });
      host.appendChild(node);
    });
  }

  function updateTitle() {
    const tab = activeTab();
    $('file-name').textContent = tab ? tab.rel : 'SCode';
    $('dirty-dot').classList.toggle('hidden', !(tab && tab.dirty));
  }

  function updateCursor() {
    if (!cm) return;
    const pos = cm.getCursor();
    $('status-pos').textContent = 'Ln ' + pos.line + ', Col ' + (pos.ch + 1);
  }

  function updateStatusLang() {
    const tab = activeTab();
    $('status-lang').textContent = tab ? langLabel(tab.rel) : 'Plain';
  }

  // -------------------------------------------------------------------- tree

  function loadDir(path) {
    const res = api('fsList', path);
    if (!res.ok) {
      toast(res.error || '目录读取失败');
      return [];
    }
    state.treeCache[path] = res.entries || [];
    return state.treeCache[path];
  }

  function renderTree() {
    const host = $('tree');
    host.innerHTML = '';
    const root = state.root;
    const entries = state.treeCache[root] || loadDir(root);
    host.appendChild(buildNodes(entries));
  }

  function buildNodes(entries) {
    const frag = document.createDocumentFragment();
    entries.forEach((entry) => {
      if (entry.hidden) return;
      const open = state.expanded.has(entry.path);
      const row = document.createElement('div');
      const info = badge(entry);
      row.className = 'tree-node' + (entry.dir ? ' dir' : '');
      row.dataset.path = entry.path;
      row.dataset.dir = entry.dir ? '1' : '0';
      row.dataset.rel = entry.rel || '';
      row.innerHTML = '<span class="chev' + (open ? ' open' : '') + '">'
        + (entry.dir ? ico('chevron', 12) : '') + '</span>'
        + '<span class="ico" style="color:' + info[1] + '">' + info[0] + '</span>'
        + '<span class="name">' + esc(entry.name) + '</span>'
        + '<span class="meta">' + esc(entry.dir ? '' : entry.sizeText) + '</span>'
        + '<span class="more">⋯</span>';
      frag.appendChild(row);
      if (entry.dir && open) {
        const children = state.treeCache[entry.path] || loadDir(entry.path);
        const box = document.createElement('div');
        box.className = 'tree-children';
        box.appendChild(buildNodes(children));
        frag.appendChild(box);
      }
    });
    return frag;
  }

  function toggleDir(entry) {
    if (state.expanded.has(entry.path)) state.expanded.delete(entry.path);
    else state.expanded.add(entry.path);
    renderTree();
  }

  function refreshTree() {
    state.treeCache = {};
    renderTree();
  }

  function openActionSheet(entry) {
    $('action-title').textContent = entry.name;
    const list = $('action-list');
    list.innerHTML = '';
    const actions = [];
    if (entry.dir) actions.push(['folderOpen', '展开/收起', () => toggleDir(entry)]);
    else actions.push(['fileCode', '打开', () => openFile(entry.path)]);
    actions.push(['pencil', '重命名', () => renameEntry(entry)]);
    actions.push(['copy', '复制路径', () => {
      navigator.clipboard && navigator.clipboard.writeText(entry.path);
      toast('路径已复制');
    }]);
    actions.push(['terminal', '在终端打开所在目录', () => {
      openPanel('terminal');
      startTerminal('host');
      setTimeout(() => api('termRun', 'cd "' + (entry.dir ? entry.path : dirName(entry.path)) + '"'), 600);
    }]);
    actions.push(['trash', '删除', () => deleteEntry(entry)]);
    actions.forEach((item) => {
      const btn = document.createElement('button');
      if (item[1] === '删除') btn.className = 'danger';
      btn.innerHTML = '<span class="si">' + ico(item[0], 18) + '</span><span>' + item[1] + '</span>';
      btn.onclick = () => { closeSheets(); item[2](); };
      list.appendChild(btn);
    });
    openSheet('action-sheet');
  }

  function renameEntry(entry) {
    prompt('重命名', entry.name).then((name) => {
      if (!name || name === entry.name) return;
      const parent = dirName(entry.rel);
      const target = [state.root, parent, name].filter(Boolean).join('/');
      const res = api('fsRename', entry.path, target);
      if (!res.ok) return toast(res.error);
      const tab = state.tabs.find((t) => t.path === entry.path);
      if (tab) {
        tab.path = res.path;
        tab.rel = res.rel;
        tab.name = baseName(res.rel);
        renderTabs();
        updateTitle();
      }
      refreshTree();
      toast('已重命名');
    });
  }

  function deleteEntry(entry) {
    confirmAction('删除', '确认删除 ' + entry.rel + ' ?').then((ok) => {
      if (!ok) return;
      const res = api('fsDelete', entry.path);
      if (!res.ok) return toast(res.error);
      state.tabs.filter((t) => t.path === entry.path || t.path.startsWith(entry.path + '/'))
        .forEach((t) => closeTab(t));
      refreshTree();
      toast('已删除');
    });
  }

  function createEntry(dir) {
    const tab = activeTab();
    const baseRel = tab ? dirName(tab.rel) : '';
    const suggestion = [baseRel, dir ? 'new-folder' : 'new-file.php'].filter(Boolean).join('/');
    prompt(dir ? '新建文件夹' : '新建文件', suggestion, '相对项目根目录的路径').then((rel) => {
      if (!rel) return;
      const path = state.root + '/' + rel.replace(/^\/+/, '');
      const res = api('fsCreate', path, !!dir);
      if (!res.ok) return toast(res.error);
      refreshTree();
      if (!dir) openFile(path);
      toast(dir ? '目录已创建' : '文件已创建');
    });
  }

  // ------------------------------------------------------------------- panel

  function openPanel(name) {
    $('panel').classList.remove('collapsed');
    switchPanel(name);
    setTimeout(() => { try { cm.refresh(); if (state.fit) state.fit.fit(); } catch (e) { } }, 80);
  }

  function closePanel() {
    $('panel').classList.add('collapsed');
    setTimeout(() => { try { cm.refresh(); } catch (e) { } }, 60);
  }

  function switchPanel(name) {
    state.panel = name;
    document.querySelectorAll('.ptab').forEach((btn) => {
      btn.classList.toggle('active', btn.dataset.panel === name);
    });
    document.querySelectorAll('.pane').forEach((pane) => {
      pane.classList.toggle('active', pane.id === 'pane-' + name);
    });
    if (name === 'terminal') startTerminal(state.termMode);
    setTimeout(() => {
      if (name === 'terminal' && state.fit) { try { state.fit.fit(); } catch (e) { } }
    }, 120);
  }

  // ---------------------------------------------------------------- terminal

  function ensureTerm() {
    if (state.term) return state.term;
    const term = new Terminal({
      fontFamily: 'ui-monospace, SFMono-Regular, Menlo, monospace',
      fontSize: 12.5,
      cursorBlink: true,
      scrollback: 4000,
      allowProposedApi: true,
      theme: {
        background: '#0a0e14', foreground: '#c9d6e6', cursor: '#4f9cf9',
        selectionBackground: '#1e3a5f',
        black: '#1b2432', red: '#f07178', green: '#c3e88d', yellow: '#ffcb6b',
        blue: '#82aaff', magenta: '#c792ea', cyan: '#89ddff', white: '#e6edf7',
        brightBlack: '#5a6b82', brightRed: '#ff8b92', brightGreen: '#d7f5a5',
        brightYellow: '#ffe6a3', brightBlue: '#a4c1ff', brightMagenta: '#e0b4ff',
        brightCyan: '#b2f0ff', brightWhite: '#ffffff'
      }
    });
    const fit = new FitAddon.FitAddon();
    term.loadAddon(fit);
    term.open($('xterm'));
    state.term = term;
    state.fit = fit;
    term.onData((data) => {
      if (window.SCodeNative) N.termWrite(b64encode(data));
    });
    term.onResize(({ cols, rows }) => {
      if (window.SCodeNative) N.termResize(cols, rows);
    });
    setTimeout(() => { try { fit.fit(); } catch (e) { } }, 80);
    return term;
  }

  function fitTerminal() {
    if (!state.fit) return;
    try { state.fit.fit(); } catch (e) { }
  }

  function startTerminal(mode) {
    ensureTerm();
    if (state.termStarted && state.termMode === mode) {
      fitTerminal();
      return;
    }
    if (mode === 'ubuntu' && !state.linux.installed) {
      toast('请先在「Linux 环境」中安装 Ubuntu');
      openSheet('linux-sheet');
      return;
    }
    const term = state.term;
    term.reset();
    term.write('\x1b[38;5;244m 正在启动 ' + (mode === 'ubuntu' ? 'Ubuntu 24.04' : 'Android shell') + '…\x1b[0m\r\n');
    state.termMode = mode;
    state.termStarted = true;
    const cols = term.cols || 80;
    const rows = term.rows || 24;
    N.termStart(mode, cols, rows);
    setTimeout(fitTerminal, 150);
    updateTermModeButton();
  }

  function updateTermModeButton() {
    const btn = $('term-mode');
    if (btn) btn.textContent = state.termMode === 'ubuntu' ? 'Ubuntu' : '主机';
  }

  function termSend(key) {
    ensureTerm();
    const map = {
      TAB: '\t', CTRL_C: '\x03', ESC: '\x1b', UP: '\x1b[A', DOWN: '\x1b[B',
      LEFT: '\x1b[D', RIGHT: '\x1b[C', ENTER: '\r'
    };
    if (map[key]) N.termWrite(b64encode(map[key]));
  }

  // ------------------------------------------------------------------ server

  function updateServerBadge() {
    const led = document.querySelector('#status-server .led');
    const label = document.querySelector('#status-server span');
    const on = state.server.running;
    led.classList.toggle('on', on);
    if (on) {
      const mode = state.server.mode === 'php-static' || state.server.mode === 'php-ubuntu'
        ? 'PHP' : (state.server.mode === 'static' ? '静态' : '预览');
      label.textContent = mode + ' :' + state.server.port;
    } else {
      label.textContent = '服务器未启动';
    }
  }

  function runProject() {
    const tab = activeTab();
    if (tab && tab.dirty) saveTab(tab, true);
    const entry = entryForRun(tab);
    const res = api('serverStart', state.root, state.settings.port, state.settings.serverMode);
    if (!res.ok) {
      toast(res.error || '启动失败');
      openPanel('console');
      return;
    }
    state.server = res;
    updateServerBadge();
    const url = 'http://127.0.0.1:' + res.port + '/' + encodeURI(entry) + '?t=' + Date.now();
    previewState.url = url;
    openPanel('preview');
    $('frame').src = url;
    $('preview-empty').classList.add('hidden');
    toast((res.mode === 'static' ? '静态服务器已启动' : 'PHP 服务器已启动') + ' :' + res.port);
    consoleLine('>>> 预览服务器 ' + res.mode + ' 端口 ' + res.port);
    consoleLine('>>> 本机: http://127.0.0.1:' + res.port + '/   局域网: http://' + (state.info.lanIp || '127.0.0.1') + ':' + res.port + '/');
  }

  function entryForRun(tab) {
    if (tab && /\.(php|html?)$/i.test(tab.rel) && fileExists(tab.rel)) return tab.rel;
    const candidates = ['index.php', 'index.html', 'index.htm'];
    for (let i = 0; i < candidates.length; i++) {
      if (fileExists(candidates[i])) return candidates[i];
    }
    return tab ? tab.rel : '';
  }

  function fileExists(rel) {
    const res = api('fsStat', state.root + '/' + rel);
    return !!(res && res.ok);
  }

  function reloadPreview() {
    if (!state.server.running) return runProject();
    const tab = activeTab();
    const entry = previewState.url ? null : entryForRun(tab);
    const url = entry !== null
      ? 'http://127.0.0.1:' + state.server.port + '/' + encodeURI(entry) + '?t=' + Date.now()
      : previewState.url.replace(/t=\d+/, 't=' + Date.now());
    previewState.url = url;
    $('frame').src = url;
    $('preview-empty').classList.add('hidden');
  }

  // ---------------------------------------------------------------- console

  function consoleLine(text) {
    const pre = $('console');
    const line = document.createElement('div');
    let cls = '';
    if (/^\[完成\]|^\[成功\]|完成|已启动|SCODE_OK/.test(text)) cls = 'ok';
    else if (/^\[失败\]|失败|error|Error|E: |无法启动/.test(text)) cls = 'err';
    else if (/^==>|^>>>|安装|\$ /.test(text)) cls = 'info';
    line.className = cls;
    line.textContent = text;
    pre.appendChild(line);
    pre.scrollTop = pre.scrollHeight;
    while (pre.childNodes.length > 1200) pre.removeChild(pre.firstChild);
  }

  function consoleClear(label) {
    $('console').innerHTML = '';
    if (label) consoleLine('>>> ' + label);
  }

  // ------------------------------------------------------------------ linux

  function refreshLinuxStatus() {
    const st = api('linuxStatus');
    state.linux = st;
    $('ls-installed').textContent = st.installed ? '已安装' : '未安装';
    $('ls-installed').style.color = st.installed ? 'var(--green)' : 'var(--amber)';
    $('ls-php').textContent = st.php ? '已安装' : '未安装';
    $('ls-db').textContent = st.db ? '已安装' : '未安装';
    $('ls-size').textContent = st.sizeText || '-';
    $('btn-linux-install').textContent = st.installed ? '重新安装 Ubuntu 环境' : '安装 Ubuntu 环境';
    return st;
  }

  function linuxInstall() {
    const st = refreshLinuxStatus();
    if (st.installed) {
      confirmAction('重新安装', '会清空 Ubuntu 内的所有数据，确认继续？').then((ok) => {
        if (!ok) return;
        doInstall();
      });
      return;
    }
    doInstall();
  }

  function doInstall() {
    $('linux-progress').classList.remove('hidden');
    $('linux-progress-bar').style.width = '2%';
    $('linux-progress-text').textContent = '正在准备…';
    N.linuxInstall();
    toast('开始解压 Ubuntu 文件系统');
  }

  // ------------------------------------------------------------------ events

  window.__scodeEvent = function (type, payload) {
    switch (type) {
      case 'term:data':
        if (state.term) state.term.write(b64decode(payload));
        break;
      case 'term:ready':
        state.termStarted = true;
        setTimeout(fitTerminal, 100);
        break;
      case 'term:exit':
        if (state.term) state.term.write('\r\n\x1b[38;5;244m[会话已结束，切换标签可重新启动]\x1b[0m\r\n');
        state.termStarted = false;
        break;
      case 'console':
        consoleLine(payload);
        break;
      case 'console:clear':
        consoleClear(payload);
        openPanel('console');
        break;
      case 'server': {
        try {
          const info = typeof payload === 'string' ? JSON.parse(payload) : payload;
          state.server = info;
          updateServerBadge();
        } catch (e) { }
        break;
      }
      case 'linux:progress': {
        const info = typeof payload === 'string' ? JSON.parse(payload) : payload;
        $('linux-progress').classList.remove('hidden');
        $('linux-progress-bar').style.width = Math.max(2, info.percent || 0) + '%';
        $('linux-progress-text').textContent = info.message || '';
        break;
      }
      case 'linux:log':
        consoleLine(payload);
        break;
      case 'linux:done': {
        const info = typeof payload === 'string' ? JSON.parse(payload) : payload;
        $('linux-progress-bar').style.width = info.ok ? '100%' : '2%';
        $('linux-progress-text').textContent = info.message || '';
        setTimeout(() => $('linux-progress').classList.add('hidden'), 1500);
        refreshLinuxStatus();
        toast(info.message || (info.ok ? '完成' : '失败'));
        break;
      }
      case 'linux:task':
        refreshLinuxStatus();
        break;
      case 'linux:diag': {
        const info = typeof payload === 'string' ? JSON.parse(payload) : payload;
        refreshLinuxStatus();
        openPanel('console');
        toast(info.exec ? 'Ubuntu 自检通过' : 'Ubuntu 自检失败，请看控制台输出', 3200);
        break;
      }
      default:
        break;
    }
  };

  window.scodeBack = function () {
    const dialogOpen = $('dialog').classList.contains('show');
    if (dialogOpen) {
      $('dialog-cancel').click();
      return true;
    }
    const sheet = document.querySelector('.sheet.open');
    if (sheet) {
      closeSheets();
      return true;
    }
    if ($('drawer').classList.contains('open')) {
      closeDrawer();
      return true;
    }
    if (!$('panel').classList.contains('collapsed')) {
      closePanel();
      return true;
    }
    return false;
  };

  // ------------------------------------------------------------------ drawer

  function openDrawer() {
    $('drawer').classList.add('open');
    $('scrim').classList.add('show');
    refreshTree();
  }

  function closeDrawer() {
    $('drawer').classList.remove('open');
    if (!document.querySelector('.sheet.open')) $('scrim').classList.remove('show');
  }

  // -------------------------------------------------------------------- menu

  function openMenu() {
    const list = $('menu-list');
    list.innerHTML = '';
    const items = [
      ['save', '保存', 'Ctrl+S', () => saveActive()],
      ['saveAll', '全部保存', '', () => saveAll()],
      ['search', '查找 / 替换', '', () => cm.execCommand('find')],
      ['stop', '停止预览服务器', '', () => {
        const res = api('serverStop');
        state.server = res;
        updateServerBadge();
        $('frame').src = 'about:blank';
        $('preview-empty').classList.remove('hidden');
        toast('服务器已停止');
      }],
      ['copy', '复制预览地址', '', () => {
        const url = previewState.url || ('http://127.0.0.1:' + state.server.port + '/');
        if (navigator.clipboard) navigator.clipboard.writeText(url);
        toast(url, 2600);
      }],
      ['broom', '关闭当前标签', '', () => { const t = activeTab(); if (t) closeTab(t); }],
      ['refresh', '刷新文件树', '', () => refreshTree()],
      ['terminal', 'Linux 环境', '', () => openSheet('linux-sheet')],
      ['settings', '设置', '', () => openSettings()],
      ['info', '关于 SCode', state.info.version || '', () => about()]
    ];
    items.forEach((item) => {
      const btn = document.createElement('button');
      btn.innerHTML = '<span class="si">' + ico(item[0], 18) + '</span><span>' + item[1] + '</span>'
        + (item[2] ? '<span class="sub">' + item[2] + '</span>' : '');
      btn.onclick = () => { closeSheets(); item[3](); };
      list.appendChild(btn);
    });
    openSheet('menu-sheet');
  }

  function about() {
    const info = state.info;
    toast('SCode ' + (info.version || '1.0.0') + ' · ' + (info.device || '') + ' · ' + (info.abi || '') + ' · Android ' + (info.android || ''), 3600);
  }

  function openSettings() {
    $('set-root').value = state.root;
    $('set-port').value = state.settings.port;
    $('set-font').value = state.settings.fontSize;
    $('set-font-val').textContent = state.settings.fontSize;
    $('set-autosave').checked = !!state.settings.autosave;
    $('set-mode').value = state.settings.serverMode || 'auto';
    openSheet('settings-sheet');
  }

  function applySettings() {
    const root = $('set-root').value.trim();
    const port = parseInt($('set-port').value, 10);
    const font = parseInt($('set-font').value, 10);
    state.settings.fontSize = font || 14;
    state.settings.port = (port > 1023 && port < 65536) ? port : 8080;
    state.settings.autosave = $('set-autosave').checked;
    state.settings.serverMode = $('set-mode').value;
    saveSettings();
    updateFontSize();
    if (root && root !== state.root) {
      const res = api('setRoot', root);
      if (res && res.ok) {
        state.root = res.root;
        $('root-path').textContent = state.root;
        state.tabs.slice().forEach((t) => closeTab(t));
        refreshTree();
        toast('项目目录已切换');
      } else {
        toast((res && res.error) || '目录不可用');
      }
    }
    closeSheets();
    toast('设置已保存');
  }

  // -------------------------------------------------------------------- boot

  function bindUi() {
    $('btn-drawer').onclick = openDrawer;
    $('drawer-close').onclick = closeDrawer;
    $('scrim').onclick = () => { closeSheets(); closeDrawer(); };
    $('btn-more').onclick = openMenu;
    $('btn-run').onclick = runProject;
    $('btn-panel').onclick = () => {
      if ($('panel').classList.contains('collapsed')) openPanel(state.panel);
      else closePanel();
    };
    $('btn-panel-close').onclick = closePanel;
    $('btn-reload').onclick = reloadPreview;
    $('welcome-open').onclick = openDrawer;
    $('welcome-linux').onclick = () => openSheet('linux-sheet');
    $('open-linux').onclick = () => { closeDrawer(); openSheet('linux-sheet'); setTimeout(refreshLinuxStatus, 80); };
    $('open-settings').onclick = () => { closeDrawer(); openSettings(); };
    $('root-path').onclick = () => { closeDrawer(); openSettings(); };
    $('btn-storage').onclick = () => { N.requestStorage(); toast('请在系统设置中允许访问所有文件'); };
    $('btn-settings-save').onclick = applySettings;
    $('set-font').oninput = (ev) => {
      $('set-font-val').textContent = ev.target.value;
      state.settings.fontSize = parseInt(ev.target.value, 10);
      updateFontSize();
    };
    $('btn-linux-install').onclick = linuxInstall;
    $('btn-linux-web').onclick = () => {
      if (!state.linux.installed) return toast('请先安装 Ubuntu 环境');
      N.linuxSetupWeb();
    };
    $('btn-linux-db-start').onclick = () => {
      if (!state.linux.installed) return toast('请先安装 Ubuntu 环境');
      N.linuxStartDb();
    };
    $('btn-linux-db-stop').onclick = () => { N.linuxStopDb(); };
    $('btn-linux-doctor').onclick = () => { closeSheets(); openPanel('console'); N.linuxDiagnose(); };
    $('btn-linux-term').onclick = () => {
      closeSheets();
      openPanel('terminal');
      startTerminal('ubuntu');
    };
    document.querySelectorAll('.ptab').forEach((btn) => {
      btn.onclick = () => switchPanel(btn.dataset.panel);
    });
    document.querySelectorAll('#term-toolbar button[data-key]').forEach((btn) => {
      btn.onclick = () => termSend(btn.dataset.key);
    });
    $('term-kbd').onclick = () => { if (state.term) state.term.focus(); };
    const modeBtn = $('term-mode');
    if (modeBtn) {
      modeBtn.onclick = () => {
        const next = state.termMode === 'ubuntu' ? 'host' : 'ubuntu';
        state.termStarted = false;
        startTerminal(next);
      };
    }
    $('tree').addEventListener('click', (ev) => {
      const row = ev.target.closest('.tree-node');
      if (!row) return;
      const entry = {
        path: row.dataset.path,
        rel: row.dataset.rel,
        dir: row.dataset.dir === '1',
        name: row.querySelector('.name').textContent
      };
      if (ev.target.classList.contains('more')) {
        ev.stopPropagation();
        openActionSheet(entry);
        return;
      }
      if (entry.dir) toggleDir(entry);
      else {
        openFile(entry.path);
        closeDrawer();
      }
    });
    document.querySelectorAll('.drawer-actions button').forEach((btn) => {
      btn.onclick = () => {
        const act = btn.dataset.act;
        if (act === 'new-file') createEntry(false);
        if (act === 'new-dir') createEntry(true);
        if (act === 'refresh') refreshTree();
      };
    });
    window.addEventListener('resize', () => {
      setTimeout(() => { try { cm.refresh(); } catch (e) { } fitTerminal(); }, 120);
    });
    window.addEventListener('orientationchange', () => setTimeout(fitTerminal, 350));
  }

  function boot() {
    loadSettings();
    const info = api('bootstrap');
    state.info = info || {};
    state.root = info.root || '';
    state.server = {
      running: !!info.serverRunning, port: info.serverPort || 8080,
      mode: info.serverRunning ? 'php-static' : 'off', url: ''
    };
    $('root-path').textContent = state.root;
    initEditor();
    bindUi();
    refreshLinuxStatus();

    const list = api('fsList', state.root);
    if (list.ok && (!list.entries || list.entries.length === 0)) {
      api('sampleProject');
    }
    state.treeCache[state.root] = (api('fsList', state.root) || {}).entries || [];
    renderTree();

    const last = localStorage.getItem('scode.lastFile');
    const target = last && last.indexOf(state.root) === 0 ? last
      : state.root + '/index.php';
    if (fileExists('index.php')) openFile(target);
    else if (last) openFile(last);

    updateServerBadge();
    updateTermModeButton();
    if (!window.SCodeNative) consoleLine('浏览器预览模式（未连接 Android 原生层）');
  }

  boot();
})();
