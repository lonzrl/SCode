// Offline mock used only when the page is opened outside the Android shell
// (handy for previewing the UI in a desktop browser). The real app talks to
// SCodeNative.
(function () {
  if (window.SCodeNative) return;

  const store = {
    'index.php': `<?php
$title = 'Hello, SCode';
?>
<!DOCTYPE html>
<html lang="zh-CN">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width,initial-scale=1">
  <title><?= $title ?></title>
  <link rel="stylesheet" href="assets/style.css">
</head>
<body>
  <main class="card">
    <div class="logo">&lt;/&gt;</div>
    <h1><?= $title ?></h1>
    <p class="sub">SCode 内置 PHP 服务器实时渲染</p>
    <ul class="info">
      <li><span>PHP 版本</span><b><?= PHP_VERSION ?></b></li>
      <li><span>当前时间</span><b><?= date('Y-m-d H:i:s') ?></b></li>
    </ul>
  </main>
</body>
</html>
`,
    'assets/style.css': `body{background:#0b0f16;color:#e6edf7;font-family:sans-serif}
.card{max-width:420px;margin:60px auto;padding:28px;border-radius:20px;background:#141b26}
.logo{width:56px;height:56px;border-radius:16px;background:linear-gradient(135deg,#4f9cf9,#22d3ee);
display:grid;place-items:center;color:#04121f;font-weight:800}
h1{margin:18px 0 6px}.sub{color:#8ba0bd;font-size:14px}
.info{list-style:none;padding:0}.info li{display:flex;justify-content:space-between;padding:10px 0;border-bottom:1px dashed #233043}
`,
    'assets/app.js': `console.log('hello from SCode');\n`
  };

  window.SCodeNative = {
    bootstrap() {
      return JSON.stringify({
        ok: true, root: '/mock/project', home: '/mock', version: '1.0.0-mock',
        device: 'Desktop Browser', android: 'mock', abi: 'arm64-v8a',
        linux: { installed: false, php: false, db: false, staticPhp: false, sizeText: '0 B' },
        storageManager: true, serverPort: 8080, lanIp: '127.0.0.1'
      });
    },
    fsList(path) {
      const rel = String(path || '').replace('/mock/project', '').replace(/^\/+/, '');
      const prefix = rel ? rel.replace(/\/$/, '') + '/' : '';
      const entries = [];
      const seen = new Set();
      Object.keys(store).forEach((p) => {
        if (!p.startsWith(prefix)) return;
        const rest = p.slice(prefix.length);
        const name = rest.split('/')[0];
        if (seen.has(name)) return;
        seen.add(name);
        const isDir = rest.includes('/');
        entries.push({
          name, path: '/mock/project/' + prefix + name,
          rel: prefix + name, dir: isDir,
          size: isDir ? 0 : store[p].length,
          sizeText: isDir ? '' : store[p].length + ' B', hidden: false
        });
      });
      return JSON.stringify({ ok: true, path, root: '/mock/project', entries });
    },
    fsRead(path) {
      const rel = String(path).replace('/mock/project/', '');
      if (!(rel in store)) return JSON.stringify({ ok: false, error: '文件不存在' });
      return JSON.stringify({ ok: true, path, rel, content: store[rel], size: store[rel].length });
    },
    fsWrite(path, content) {
      const rel = String(path).replace('/mock/project/', '');
      store[rel] = content;
      return JSON.stringify({ ok: true, path, rel, size: content.length });
    },
    fsCreate(path) {
      const rel = String(path).replace('/mock/project/', '');
      if (rel in store) return JSON.stringify({ ok: false, error: '已存在' });
      store[rel] = '';
      return JSON.stringify({ ok: true, path, rel });
    },
    fsMkdir() { return JSON.stringify({ ok: true }); },
    fsDelete(path) {
      const rel = String(path).replace('/mock/project/', '');
      Object.keys(store).forEach((k) => { if (k === rel || k.startsWith(rel + '/')) delete store[k]; });
      return JSON.stringify({ ok: true });
    },
    fsRename(a, b) {
      const from = String(a).replace('/mock/project/', '');
      const to = String(b).replace('/mock/project/', '');
      store[to] = store[from]; delete store[from];
      return JSON.stringify({ ok: true });
    },
    fsStat(path) {
      const rel = String(path).replace('/mock/project/', '');
      const isDir = Object.keys(store).some((k) => k.startsWith(rel + '/'));
      if (!(rel in store) && !isDir) return JSON.stringify({ ok: false, error: '不存在' });
      return JSON.stringify({
        ok: true, path, rel, dir: isDir,
        size: isDir ? 0 : store[rel].length, sizeText: isDir ? '' : store[rel].length + ' B'
      });
    },
    serverStart() {
      return JSON.stringify({ ok: true, running: true, port: 8080, mode: 'mock', url: 'http://127.0.0.1:8080/' });
    },
    serverStop() { return JSON.stringify({ ok: true, running: false, port: 8080, mode: 'off' }); },
    serverStatus() { return this.serverStop(); },
    serverLog() { return JSON.stringify({ ok: true, log: 'mock preview server' }); },
    linuxStatus() { return JSON.stringify({ installed: false, php: false, db: false, staticPhp: false, sizeText: '0 B' }); },
    linuxInstall() { },
    linuxSetupWeb() { },
    linuxStartDb() { },
    linuxStopDb() { },
    termStart() { },
    termWrite() { },
    termRun() { },
    termResize() { },
    termStop() { },
    termRunning() { return false; },
    termMode() { return 'host'; },
    keepScreenOn() { },
    log(m) { console.log('[native]', m); },
    setRoot() { return this.bootstrap(); },
    requestStorage() { return JSON.stringify({ ok: true }); },
    sampleProject() { return JSON.stringify({ ok: true, index: '/mock/project/index.php' }); }
  };
  console.info('SCode running in browser mock mode');
})();
