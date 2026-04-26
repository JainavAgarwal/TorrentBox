package com.torrentbox.personal.server

/**
 * Browser UI served at /.
 *
 * A single-page file browser with sidebar listing exposed folders, a grid of
 * items, breadcrumbs, multi-select, and an upload zone. All API calls target
 * the /api/folders route family plus /api/files and /api/upload.
 */
object WebUI {

    /**
     * Standalone TOTP entry page served at /unlock. Has its own self-contained
     * CSS — does not depend on /app.css. The receiver enters a 6-digit code
     * from their Google Authenticator / Authy / Microsoft Authenticator app;
     * they may also paste a one-time recovery code in the secondary field.
     *
     * The `prefillPin` arg is accepted for backwards compatibility with the
     * old call site but is now ignored — TOTP codes rotate every 30 seconds
     * so auto-fill would hand out stale codes.
     */
    @Suppress("UNUSED_PARAMETER")
    fun unlockHtml(version: String, prefillPin: String = ""): String {
        val v = if (version.isBlank()) "" else " · v$version"
        return """
<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8"/>
<meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover"/>
<meta name="theme-color" content="#0b1220"/>
<title>Unlock · TorrentBox</title>
<style>
  :root {
    --bg: #0b1220;
    --panel: #121a2d;
    --panel-2: #1a2340;
    --border: #253056;
    --text: #e9edf5;
    --muted: #8b95b2;
    --accent: #7c9cff;
    --accent-strong: #5c7cf0;
    --red: #f87171;
    font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, Inter, sans-serif;
  }
  * { box-sizing: border-box; }
  html, body { margin:0; padding:0; background:var(--bg); color:var(--text); min-height:100vh; }
  body { display:flex; flex-direction:column; min-height:100vh; }
  .wrap { flex:1; display:flex; align-items:center; justify-content:center; padding:24px; }
  .card {
    width: 100%; max-width: 400px;
    background: var(--panel); border: 1px solid var(--border);
    border-radius: 20px; padding: 28px 24px 24px;
    box-shadow: 0 20px 60px rgba(0,0,0,.5);
    text-align: center;
  }
  .logo {
    display: inline-flex; align-items: center; justify-content: center;
    width: 56px; height: 56px; border-radius: 18px;
    background: linear-gradient(135deg, var(--accent), var(--accent-strong));
    font-size: 30px; margin-bottom: 12px;
    box-shadow: 0 12px 30px rgba(124,156,255,.35);
  }
  h1 { margin: 0 0 6px; font-size: 22px; font-weight: 700; }
  p.hint { margin: 0 0 18px; color: var(--muted); font-size: 13.5px; line-height: 1.5; }
  .pin-boxes { display: flex; gap: 8px; justify-content: center; margin: 14px 0; }
  .pin-boxes input {
    width: 44px; height: 56px;
    background: var(--panel-2); border: 1px solid var(--border);
    border-radius: 10px;
    color: var(--text); font-size: 24px; font-weight: 600;
    text-align: center; outline: none;
    transition: border-color .12s;
  }
  .pin-boxes input:focus { border-color: var(--accent); }
  .pin-boxes input.filled { border-color: var(--accent); }
  .remember {
    display: flex; align-items: center; justify-content: center;
    gap: 8px; margin: 14px 0 18px; font-size: 13.5px; color: var(--text);
    cursor: pointer;
  }
  .remember input { width: 18px; height: 18px; accent-color: var(--accent); cursor: pointer; }
  button.submit {
    width: 100%; padding: 12px;
    background: linear-gradient(135deg, var(--accent), var(--accent-strong));
    color: #fff; border: 0; border-radius: 12px;
    font-size: 15px; font-weight: 600; cursor: pointer;
  }
  button.submit:disabled { opacity: .5; cursor: not-allowed; }
  .error {
    margin-top: 12px; color: var(--red); font-size: 13px; min-height: 18px;
  }
  .recovery-toggle {
    display: block; margin-top: 14px; color: var(--muted);
    font-size: 12.5px; text-decoration: underline;
    background: none; border: 0; cursor: pointer; width: 100%;
  }
  .recovery-panel {
    display: none; margin-top: 14px; text-align: left;
  }
  .recovery-panel input {
    width: 100%; padding: 11px 12px;
    background: var(--panel-2); border: 1px solid var(--border);
    border-radius: 10px; color: var(--text);
    font-size: 14px; font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
    letter-spacing: 1.5px; outline: none;
  }
  .recovery-panel input:focus { border-color: var(--accent); }
  footer { text-align: center; padding: 16px; color: var(--muted); font-size: 11.5px; }
  .badge {
    display: inline-block; margin-bottom: 6px;
    padding: 3px 10px; border-radius: 99px;
    background: rgba(124,156,255,.12); color: var(--accent);
    font-size: 11px; font-weight: 700; letter-spacing: 1.3px;
  }
</style>
</head>
<body>
<div class="wrap">
  <div class="card">
    <div class="logo">🔐</div>
    <div class="badge">TWO-FACTOR AUTH</div>
    <h1>Enter code</h1>
    <p class="hint">Open <b>Google Authenticator</b> (or Authy / Microsoft Authenticator / 1Password) and type the 6-digit code for TorrentBox.</p>

    <form id="form" onsubmit="return submitCode(event)">
      <div class="pin-boxes" id="pinBoxes">
        <input type="tel" inputmode="numeric" pattern="[0-9]" maxlength="1" autocomplete="one-time-code" autofocus/>
        <input type="tel" inputmode="numeric" pattern="[0-9]" maxlength="1"/>
        <input type="tel" inputmode="numeric" pattern="[0-9]" maxlength="1"/>
        <input type="tel" inputmode="numeric" pattern="[0-9]" maxlength="1"/>
        <input type="tel" inputmode="numeric" pattern="[0-9]" maxlength="1"/>
        <input type="tel" inputmode="numeric" pattern="[0-9]" maxlength="1"/>
      </div>

      <label class="remember">
        <input type="checkbox" id="remember"/>
        <span>Remember this device for 30 days</span>
      </label>

      <button type="submit" class="submit" id="submitBtn">Unlock</button>
      <div class="error" id="err"></div>

      <button type="button" class="recovery-toggle" id="recoveryToggle">Lost your phone? Use a recovery code →</button>
      <div class="recovery-panel" id="recoveryPanel">
        <input type="text" id="recoveryCode" placeholder="e.g. XK3PQ29RMV" maxlength="16" autocomplete="off" autocapitalize="characters"/>
        <div style="margin-top:10px;">
          <button type="button" class="submit" id="recoveryBtn" style="padding:10px;font-size:14px;">Use recovery code</button>
        </div>
      </div>
    </form>
  </div>
</div>
<footer>TorrentBox$v · session valid for 24 hours</footer>

<script>
(function() {
  const inputs = Array.from(document.querySelectorAll('#pinBoxes input'));
  const err = document.getElementById('err');
  const btn = document.getElementById('submitBtn');
  const remember = document.getElementById('remember');
  const recToggle = document.getElementById('recoveryToggle');
  const recPanel = document.getElementById('recoveryPanel');
  const recInput = document.getElementById('recoveryCode');
  const recBtn = document.getElementById('recoveryBtn');

  function readCode() {
    return inputs.map(i => i.value).join('');
  }

  function wire() {
    inputs.forEach((input, i) => {
      input.addEventListener('input', () => {
        input.value = input.value.replace(/\D/g, '').slice(0, 1);
        if (input.value) {
          input.classList.add('filled');
          if (i < inputs.length - 1) inputs[i + 1].focus();
          if (i === inputs.length - 1 && readCode().length === 6) {
            setTimeout(tryUnlock, 60);
          }
        } else {
          input.classList.remove('filled');
        }
      });
      input.addEventListener('keydown', (e) => {
        if (e.key === 'Backspace' && !input.value && i > 0) {
          inputs[i - 1].focus();
        }
      });
      input.addEventListener('paste', (e) => {
        const pasted = (e.clipboardData || window.clipboardData).getData('text');
        const digits = pasted.replace(/\D/g, '').slice(0, 6);
        if (digits.length > 0) {
          e.preventDefault();
          for (let j = 0; j < digits.length; j++) {
            if (i + j < inputs.length) inputs[i + j].value = digits[j];
          }
          inputs.forEach(inp => inp.value ? inp.classList.add('filled') : inp.classList.remove('filled'));
          if (readCode().length === 6) tryUnlock();
        }
      });
    });
    recToggle.addEventListener('click', () => {
      const showing = recPanel.style.display === 'block';
      recPanel.style.display = showing ? 'none' : 'block';
      if (!showing) setTimeout(() => recInput.focus(), 50);
    });
    recBtn.addEventListener('click', () => tryUnlockWith(recInput.value.trim()));
  }

  async function tryUnlock() {
    const code = readCode();
    if (code.length !== 6) return;
    await tryUnlockWith(code);
  }

  async function tryUnlockWith(code) {
    if (!code) return;
    btn.disabled = true; recBtn.disabled = true; err.textContent = '';
    try {
      const res = await fetch('/api/unlock', {
        method: 'POST',
        headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
        body: 'pin=' + encodeURIComponent(code) + '&remember=' + (remember.checked ? '1' : '0')
      });
      const data = await res.json().catch(() => ({}));
      if (res.ok && data.ok) {
        window.location.href = '/';
      } else if (data.error === 'rate_limited') {
        err.textContent = 'Too many attempts. Try again in 5 minutes.';
      } else if (data.error === 'bad_code') {
        err.textContent = 'Wrong code' + (data.remaining != null ? ' · ' + data.remaining + ' attempts left' : '');
        inputs.forEach(inp => { inp.value = ''; inp.classList.remove('filled'); });
        inputs[0].focus();
      } else if (data.error === 'not_enrolled') {
        err.textContent = '2FA is not set up on this TorrentBox yet.';
      } else {
        err.textContent = 'Unlock failed. Try again.';
      }
    } catch (e) {
      err.textContent = 'Connection error';
    } finally {
      btn.disabled = false; recBtn.disabled = false;
    }
  }

  window.submitCode = function(ev) {
    ev.preventDefault();
    tryUnlock();
    return false;
  };

  wire();
})();
</script>
</body>
</html>
""".trimIndent()
    }

    /**
     * Shown when a peer hits /unlock but the owner hasn't set up Google
     * Authenticator yet. Directs them to open the phone app.
     */
    fun notEnrolledHtml(version: String): String {
        val v = if (version.isBlank()) "" else " · v$version"
        return """
<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8"/>
<meta name="viewport" content="width=device-width,initial-scale=1"/>
<meta name="theme-color" content="#0b1220"/>
<title>Not set up · TorrentBox</title>
<style>
  body { margin:0; padding:24px; background:#0b1220; color:#e9edf5;
         font-family:-apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,sans-serif;
         min-height:100vh; display:flex; flex-direction:column; align-items:center; justify-content:center; }
  .card { max-width: 420px; background:#121a2d; border:1px solid #253056;
          border-radius:20px; padding:28px 24px; text-align:center;
          box-shadow:0 20px 60px rgba(0,0,0,.5); }
  .logo { display:inline-flex; align-items:center; justify-content:center;
          width:56px; height:56px; border-radius:18px;
          background:linear-gradient(135deg,#7c9cff,#5c7cf0);
          font-size:30px; margin-bottom:12px; }
  h1 { margin:0 0 8px; font-size:22px; }
  p { color:#8b95b2; font-size:14px; line-height:1.55; margin:0 0 14px; }
  footer { color:#8b95b2; font-size:11.5px; margin-top:18px; }
</style>
</head>
<body>
  <div class="card">
    <div class="logo">⚡</div>
    <h1>TorrentBox is not set up yet</h1>
    <p>The owner needs to enable <b>Two-factor authentication</b> in the TorrentBox app on their phone before anyone can sign in from a browser.</p>
    <p>Ask them to open <b>TorrentBox → Settings → Two-factor authentication</b> and complete the one-time setup.</p>
  </div>
  <footer>TorrentBox$v</footer>
</body>
</html>
""".trimIndent()
    }

    fun indexHtml(version: String = ""): String {
        val v = if (version.isBlank()) "" else "?v=$version"
        val versionSuffix = if (version.isBlank()) "" else " · v$version"
        return """
<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8"/>
<meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover"/>
<meta name="theme-color" content="#0b1220"/>
<title>TorrentBox · Wireless File Transfer</title>
<link rel="stylesheet" href="/app.css$v"/>
</head>
<body>
<header class="top">
  <button class="menu-btn" id="menuBtn" aria-label="Menu">☰</button>
  <div class="brand"><span class="logo">⚡</span><span>TorrentBox</span></div>
  <div id="status" class="status">Connected</div>
</header>

<div class="layout">
  <aside id="sidebar" class="sidebar">
    <div class="section-title">Folders</div>
    <ul id="folderList" class="folder-list"></ul>
    <div class="section-title" style="margin-top:18px">Quick actions</div>
    <ul class="folder-list">
      <li class="folder-item" data-action="shared"><span class="emoji">⭐</span><span class="name">Pinned files</span></li>
      <li class="folder-item" data-action="upload"><span class="emoji">⬆</span><span class="name">Send to phone</span></li>
    </ul>
  </aside>

  <main class="content">
    <div class="crumbs" id="crumbs"></div>
    <div class="toolbar" id="toolbar">
      <button id="btnDownloadAll" class="btn-primary" hidden>⬇ Download all files</button>
      <button id="btnZipFolder" class="btn-ghost" hidden>⬇ Download folder as ZIP</button>
      <div class="selected-count" id="selCount" hidden>0 selected</div>
      <button id="btnDownloadSel" class="btn-primary" hidden>⬇ Download selected</button>
      <button id="btnClearSel" class="btn-ghost" hidden>Clear</button>
    </div>

    <div id="toast" class="toast" hidden></div>

    <div id="view" class="view"></div>
  </main>
</div>

<footer><span class="muted">TorrentBox$versionSuffix · same Wi-Fi · no account needed</span></footer>

<script src="/app.js$v"></script>
</body>
</html>
""".trimIndent()
    }

    fun cssContent(): String = """
:root {
  --bg: #0b1220;
  --panel: #121a2d;
  --panel-2: #1a2340;
  --border: #253056;
  --text: #e9edf5;
  --muted: #8b95b2;
  --accent: #7c9cff;
  --accent-strong: #5c7cf0;
  --green: #34d399;
  --red: #f87171;
  --radius: 14px;
  font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, Inter, "Helvetica Neue", Arial, sans-serif;
}
* { box-sizing: border-box; }
html, body { margin:0; padding:0; background:var(--bg); color:var(--text); min-height:100vh; }
body { display:flex; flex-direction:column; }

.top {
  display:flex; align-items:center; gap:12px;
  padding:14px 18px; border-bottom:1px solid var(--border);
  position:sticky; top:0; background:rgba(11,18,32,.9); backdrop-filter: blur(10px); z-index:10;
}
.menu-btn {
  display:none; background:transparent; border:0; color:var(--text); font-size:22px; cursor:pointer;
}
.brand { display:flex; gap:10px; align-items:center; font-weight:700; font-size:18px; letter-spacing:.3px; }
.logo {
  display:inline-flex; justify-content:center; align-items:center;
  width:30px; height:30px; border-radius:9px;
  background: linear-gradient(135deg, var(--accent), var(--accent-strong));
  box-shadow:0 6px 20px rgba(124,156,255,.35);
}
.status { margin-left:auto; font-size:13px; color:var(--green); }
.status.err { color:var(--red); }

.layout { display:flex; flex:1; min-height:0; }
.sidebar {
  width:260px; flex-shrink:0; padding:16px;
  border-right:1px solid var(--border);
  overflow-y:auto;
}
.section-title {
  font-size:11px; text-transform:uppercase; letter-spacing:1.5px;
  color:var(--muted); margin-bottom:8px;
}
.folder-list { list-style:none; padding:0; margin:0; display:flex; flex-direction:column; gap:4px; }
.folder-item {
  display:flex; align-items:center; gap:10px;
  padding:10px 12px; border-radius:10px; cursor:pointer;
  transition: background .12s;
  font-size:14px;
}
.folder-item:hover { background:var(--panel); }
.folder-item.active { background:var(--panel-2); }
.folder-item .emoji { font-size:18px; }
.folder-item .name { flex:1; white-space:nowrap; overflow:hidden; text-overflow:ellipsis; }

.content {
  flex:1; padding:18px 20px; overflow-y:auto; min-width:0;
}
.crumbs { font-size:13px; color:var(--muted); margin-bottom:10px; }
.crumbs a { color:var(--accent); cursor:pointer; text-decoration:none; }
.crumbs a:hover { text-decoration:underline; }

.toolbar {
  display:flex; align-items:center; gap:10px;
  margin-bottom:12px; min-height:32px;
}
.selected-count { font-size:13px; color:var(--text); }
.btn-primary {
  background: linear-gradient(135deg, var(--accent), var(--accent-strong));
  color:#fff; border:0; padding:8px 14px; font-size:13px; font-weight:600;
  border-radius:10px; cursor:pointer;
}
.btn-ghost {
  background:transparent; color:var(--muted); border:1px solid var(--border);
  padding:7px 12px; font-size:13px; border-radius:10px; cursor:pointer;
}
.btn-ghost:hover { color:var(--text); }

.view { display:grid; gap:12px; }

/* grid mode for images/videos, list mode for docs */
.grid {
  grid-template-columns: repeat(auto-fill, minmax(150px, 1fr));
}
.grid .item {
  background:var(--panel); border:1px solid var(--border); border-radius:12px;
  overflow:hidden; cursor:pointer; transition:transform .1s, border-color .1s;
  display:flex; flex-direction:column;
}
.grid .item.selected { border-color:var(--accent); outline:2px solid rgba(124,156,255,.35); }
.grid .item .thumb {
  width:100%; aspect-ratio: 1/1; background:var(--panel-2);
  display:flex; align-items:center; justify-content:center;
  font-size:40px; color:var(--muted); overflow:hidden;
}
.grid .item .thumb img, .grid .item .thumb video { width:100%; height:100%; object-fit:cover; }
.grid .item .meta { padding:8px 10px; display:flex; flex-direction:column; gap:2px; }
.grid .item .name { font-size:12px; font-weight:500; white-space:nowrap; overflow:hidden; text-overflow:ellipsis; }
.grid .item .size { font-size:11px; color:var(--muted); }
.grid .item .check {
  position:absolute; top:6px; right:6px; width:22px; height:22px;
  border-radius:50%; background:rgba(0,0,0,.5); color:#fff;
  display:flex; align-items:center; justify-content:center; font-size:13px;
  opacity:0; transition:opacity .1s;
}
.grid .item { position:relative; }
.grid .item.selected .check { opacity:1; background:var(--accent); }
.grid .item:hover .check { opacity:.8; }

.list { grid-template-columns: 1fr; }
.list .item {
  display:flex; align-items:center; gap:12px;
  background:var(--panel); border:1px solid var(--border);
  border-radius:12px; padding:10px 14px; cursor:pointer;
}
.list .item.selected { border-color:var(--accent); }
.list .item .icon { font-size:22px; }
.list .item .info { flex:1; min-width:0; }
.list .item .name { font-size:14px; font-weight:500; white-space:nowrap; overflow:hidden; text-overflow:ellipsis; }
.list .item .sub { font-size:12px; color:var(--muted); }
.list .item .dl {
  background: linear-gradient(135deg, var(--accent), var(--accent-strong));
  color:#fff; text-decoration:none; padding:6px 12px; border-radius:8px; font-size:12px; font-weight:600;
}

/* upload / quick actions panel */
.card {
  background:var(--panel); border:1px solid var(--border); border-radius:14px; padding:20px;
}
.card h2 { margin:0 0 6px; font-size:17px; font-weight:650; }
.card .muted { color:var(--muted); font-size:13.5px; margin:0; }
.drop {
  margin-top:14px;
  display:flex; justify-content:center;
  border:2px dashed var(--border); border-radius:14px;
  padding:34px 20px; cursor:pointer;
}
.drop.hover { border-color:var(--accent); background:rgba(124,156,255,.06); }
.drop-inner { text-align:center; }
.drop-icon { font-size:38px; margin-bottom:6px; }
.drop-text { font-size:15px; font-weight:600; }

.upload-list { list-style:none; padding:0; margin:14px 0 0; display:flex; flex-direction:column; gap:8px; }
.upload-list .item {
  display:flex; align-items:center; gap:12px;
  padding:10px 14px; background:var(--panel-2); border:1px solid var(--border);
  border-radius:12px;
}
.upload-list .item .name { flex:1; font-weight:550; font-size:14px; word-break:break-all; }
.upload-list .item .bar { flex:1; height:6px; background:var(--bg); border-radius:4px; overflow:hidden; }
.upload-list .item .bar > div {
  height:100%; background: linear-gradient(90deg, var(--accent), var(--green));
  width:0; transition:width .2s;
}
.upload-list .item.err .name { color:var(--red); }
.upload-list .item.done .name::after { content:" ✓"; color:var(--green); }

.empty {
  padding:40px 20px; text-align:center; color:var(--muted); font-size:14px;
}

/* Floating toast for transient feedback ("Started 20 downloads") */
.toast {
  position:fixed; left:50%; bottom:32px;
  transform: translateX(-50%);
  background: rgba(18, 26, 45, 0.96);
  color: var(--text);
  padding: 10px 18px;
  border-radius: 10px;
  border: 1px solid var(--border);
  box-shadow: 0 10px 30px rgba(0,0,0,.45);
  font-size: 13.5px;
  z-index: 50;
  transition: opacity .25s, transform .25s;
}
.toast.hide { opacity:0; transform: translate(-50%, 12px); pointer-events:none; }

footer { text-align:center; padding:20px 16px 28px; color:var(--muted); font-size:12px; }

/* Responsive */
@media (max-width: 760px) {
  .menu-btn { display:block; }
  .sidebar {
    position:fixed; left:0; top:60px; bottom:0; width:80%; max-width:280px;
    transform: translateX(-100%); transition: transform .18s;
    background:var(--bg); z-index:9;
  }
  .sidebar.open { transform: translateX(0); box-shadow:4px 0 24px rgba(0,0,0,.5); }
  .content { padding:14px; }
  .grid { grid-template-columns: repeat(auto-fill, minmax(110px, 1fr)); }
}
""".trimIndent()

    fun jsContent(): String = """
(function () {
  const fmt = (b) => {
    if (b == null || b < 0) return '';
    const u = ['B','KB','MB','GB','TB']; let i=0, n=b;
    while (n >= 1024 && i < u.length - 1) { n /= 1024; i++; }
    return n.toFixed(n < 10 && i > 0 ? 1 : 0) + ' ' + u[i];
  };

  const statusEl = document.getElementById('status');
  const folderListEl = document.getElementById('folderList');
  const viewEl = document.getElementById('view');
  const crumbsEl = document.getElementById('crumbs');
  const selCountEl = document.getElementById('selCount');
  const btnDl = document.getElementById('btnDownloadSel');
  const btnClear = document.getElementById('btnClearSel');
  const btnZip = document.getElementById('btnZipFolder');
  const btnDlAll = document.getElementById('btnDownloadAll');
  const toastEl = document.getElementById('toast');
  const sidebarEl = document.getElementById('sidebar');
  const menuBtn = document.getElementById('menuBtn');

  // Keep track of the last rendered entries so the "Download all" button can
  // act on them without needing to re-fetch the listing from the server.
  let lastEntries = [];
  let lastFolderId = null;
  let lastSubPath = '';

  let toastTimer = null;
  function toast(message) {
    if (!toastEl) return;
    toastEl.textContent = message;
    toastEl.hidden = false;
    toastEl.classList.remove('hide');
    if (toastTimer) clearTimeout(toastTimer);
    toastTimer = setTimeout(() => {
      toastEl.classList.add('hide');
      setTimeout(() => { toastEl.hidden = true; }, 300);
    }, 2500);
  }

  function triggerDownload(folderId, subPath, entry) {
    const url = '/api/folders/' + encodeURIComponent(folderId) + '/file?entry=' + encodeURIComponent(entry.id) +
                (subPath ? '&path=' + encodeURIComponent(subPath) : '') +
                '&name=' + encodeURIComponent(entry.name) +
                '&mime=' + encodeURIComponent(entry.mime || '');
    const a = document.createElement('a');
    a.href = url;
    a.download = entry.name;
    document.body.appendChild(a);
    a.click();
    a.remove();
  }

  menuBtn.addEventListener('click', () => sidebarEl.classList.toggle('open'));

  let folders = [];
  let current = null; // {folderId, subPath} or {action}
  let selected = new Map();

  async function init() {
    await loadFolders();
    // default: first folder if any, else upload screen
    if (folders.length > 0) openFolder(folders[0].id, '');
    else showUpload();
  }

  async function loadFolders() {
    try {
      const r = await fetch('/api/folders', { cache:'no-store' });
      const d = await r.json();
      folders = d.folders || [];
      statusEl.textContent = 'Connected';
      statusEl.classList.remove('err');
      renderSidebar();
    } catch (e) {
      statusEl.textContent = 'Offline';
      statusEl.classList.add('err');
    }
  }

  function renderSidebar() {
    folderListEl.innerHTML = '';
    if (folders.length === 0) {
      const li = document.createElement('li');
      li.className = 'empty';
      li.textContent = 'No folders shared yet.';
      folderListEl.appendChild(li);
      return;
    }
    for (const f of folders) {
      const li = document.createElement('li');
      li.className = 'folder-item';
      if (current && current.folderId === f.id && !current.subPath) li.classList.add('active');
      li.innerHTML = '<span class="emoji"></span><span class="name"></span>';
      li.querySelector('.emoji').textContent = f.emoji || '📁';
      li.querySelector('.name').textContent = f.name;
      li.addEventListener('click', () => {
        openFolder(f.id, '');
        sidebarEl.classList.remove('open');
      });
      folderListEl.appendChild(li);
    }
    // Sidebar actions
    document.querySelectorAll('[data-action]').forEach(el => {
      el.addEventListener('click', () => {
        const action = el.getAttribute('data-action');
        if (action === 'upload') showUpload();
        if (action === 'shared') showPinned();
        sidebarEl.classList.remove('open');
      });
    });
  }

  function setCrumbs(folderName, subPath, folderId) {
    crumbsEl.innerHTML = '';
    if (!folderName) return;
    const root = document.createElement('a');
    root.textContent = folderName;
    root.addEventListener('click', () => openFolder(folderId, ''));
    crumbsEl.appendChild(root);
    if (subPath) {
      const parts = subPath.split('/').filter(Boolean);
      let acc = '';
      for (const p of parts) {
        crumbsEl.append(' / ');
        acc = acc ? acc + '/' + p : p;
        const a = document.createElement('a');
        a.textContent = p;
        const target = acc;
        a.addEventListener('click', () => openFolder(folderId, target));
        crumbsEl.appendChild(a);
      }
    }
  }

  async function openFolder(folderId, subPath) {
    current = { folderId, subPath };
    selected.clear();
    updateToolbar();
    renderSidebar();
    viewEl.innerHTML = '<div class="empty">Loading…</div>';
    try {
      const r = await fetch('/api/folders/' + encodeURIComponent(folderId) + '/list' +
                            (subPath ? '?path=' + encodeURIComponent(subPath) : ''), { cache:'no-store' });
      const d = await r.json();
      setCrumbs(d.folderName, subPath, folderId);
      renderEntries(folderId, subPath, d.entries || []);
    } catch (e) {
      viewEl.innerHTML = '<div class="empty">Failed to load.</div>';
    }
  }

  function renderEntries(folderId, subPath, entries) {
    viewEl.className = 'view';
    viewEl.innerHTML = '';
    lastEntries = entries;
    lastFolderId = folderId;
    lastSubPath = subPath;
    updateToolbar();
    if (entries.length === 0) {
      viewEl.innerHTML = '<div class="empty">This folder is empty.</div>';
      return;
    }

    // Decide layout: prefer grid when there's a meaningful number of image
    // or video items so thumbnails are worth the layout; otherwise list.
    const visualCount = entries.filter(e =>
      !e.isDir && (
        (e.mime || '').startsWith('image/') ||
        (e.mime || '').startsWith('video/')
      )
    ).length;
    const useGrid = visualCount >= 4 ||
                    (visualCount >= 2 && entries.length <= 10);
    viewEl.classList.add(useGrid ? 'grid' : 'list');

    for (const e of entries) {
      const item = document.createElement('div');
      item.className = 'item';
      if (useGrid) {
        const thumb = document.createElement('div'); thumb.className = 'thumb';
        if (!e.isDir && e.thumb) {
          const img = document.createElement('img');
          img.loading = 'lazy';
          img.decoding = 'async';
          img.alt = e.name;
          // Hit the lightweight /thumb endpoint — server generates a 256 px
          // JPEG and caches aggressively. If no thumb is available we fall
          // back to the mime-appropriate emoji.
          img.src = '/api/folders/' + encodeURIComponent(folderId) + '/thumb?entry=' + encodeURIComponent(e.id) +
                    (subPath ? '&path=' + encodeURIComponent(subPath) : '');
          img.onerror = () => {
            img.remove();
            thumb.textContent = fileEmoji(e.mime);
          };
          thumb.appendChild(img);
        } else {
          thumb.textContent = e.isDir ? '📁' : fileEmoji(e.mime);
        }
        const meta = document.createElement('div'); meta.className = 'meta';
        const nameEl = document.createElement('div'); nameEl.className = 'name'; nameEl.textContent = e.name;
        const sizeEl = document.createElement('div'); sizeEl.className = 'size';
        sizeEl.textContent = e.isDir ? 'Folder' : fmt(e.size);
        meta.appendChild(nameEl); meta.appendChild(sizeEl);
        const check = document.createElement('div'); check.className = 'check'; check.textContent = '✓';
        item.appendChild(thumb); item.appendChild(meta); item.appendChild(check);
      } else {
        const icon = document.createElement('div'); icon.className = 'icon';
        icon.textContent = e.isDir ? '📁' : fileEmoji(e.mime);
        const info = document.createElement('div'); info.className = 'info';
        const nameEl = document.createElement('div'); nameEl.className = 'name'; nameEl.textContent = e.name;
        const subEl = document.createElement('div'); subEl.className = 'sub';
        subEl.textContent = e.isDir ? 'Folder' : (fmt(e.size) + ' · ' + (e.mime || 'file'));
        info.appendChild(nameEl); info.appendChild(subEl);
        item.appendChild(icon); item.appendChild(info);
        if (!e.isDir) {
          const a = document.createElement('a');
          a.className = 'dl';
          a.textContent = 'Download';
          a.href = '/api/folders/' + encodeURIComponent(folderId) + '/file?entry=' + encodeURIComponent(e.id) +
                   (subPath ? '&path=' + encodeURIComponent(subPath) : '') +
                   '&name=' + encodeURIComponent(e.name) +
                   '&mime=' + encodeURIComponent(e.mime || '');
          a.setAttribute('download', e.name);
          a.addEventListener('click', (ev) => ev.stopPropagation());
          item.appendChild(a);
        }
      }

      item.addEventListener('click', (ev) => {
        if (e.isDir) {
          const next = subPath ? subPath + '/' + e.name : e.name;
          openFolder(folderId, next);
        } else {
          // Shift/Ctrl/Cmd click for multi-select, plain click opens download.
          if (ev.ctrlKey || ev.metaKey || ev.shiftKey || selected.size > 0) {
            toggleSelect(item, folderId, subPath, e);
          } else {
            // Trigger a download.
            const url = '/api/folders/' + encodeURIComponent(folderId) + '/file?entry=' + encodeURIComponent(e.id) +
                        (subPath ? '&path=' + encodeURIComponent(subPath) : '') +
                        '&name=' + encodeURIComponent(e.name) +
                        '&mime=' + encodeURIComponent(e.mime || '');
            const a = document.createElement('a');
            a.href = url; a.download = e.name; document.body.appendChild(a); a.click(); a.remove();
          }
        }
      });
      item.addEventListener('contextmenu', (ev) => {
        ev.preventDefault();
        if (!e.isDir) toggleSelect(item, folderId, subPath, e);
      });

      viewEl.appendChild(item);
    }
  }

  function toggleSelect(node, folderId, subPath, entry) {
    const key = folderId + '|' + subPath + '|' + entry.id;
    if (selected.has(key)) {
      selected.delete(key);
      node.classList.remove('selected');
    } else {
      selected.set(key, { folderId, subPath, entry });
      node.classList.add('selected');
    }
    updateToolbar();
  }

  function updateToolbar() {
    const n = selected.size;
    selCountEl.hidden = (n === 0);
    btnDl.hidden = (n === 0);
    btnClear.hidden = (n === 0);
    selCountEl.textContent = n + ' selected';
    // Show folder-level buttons whenever we're viewing a folder listing
    // (not the upload / pinned screens). "Download all" also requires at
    // least one non-directory entry in the current folder.
    const inFolder = !!(current && current.folderId);
    const nonDirCount = lastEntries.filter(e => !e.isDir).length;
    btnZip.hidden = !inFolder;
    btnDlAll.hidden = !(inFolder && nonDirCount > 0);
  }

  btnDlAll.addEventListener('click', () => {
    if (!current || !current.folderId) return;
    // Only files at the current level — NEVER recurse into subfolders.
    const files = lastEntries.filter(e => !e.isDir);
    if (files.length === 0) {
      alert('No files to download at this level. (Subfolders are skipped — open them individually.)');
      return;
    }
    if (files.length > 20) {
      const ok = confirm('Start ' + files.length + ' simultaneous downloads?\n\n' +
                         'Your browser may ask for permission the first time.');
      if (!ok) return;
    }
    files.forEach((entry, i) => {
      // Stagger by 150 ms so browsers don't coalesce/drop rapid <a> clicks.
      setTimeout(() => triggerDownload(lastFolderId, lastSubPath, entry), i * 150);
    });
    toast('Started ' + files.length + ' download' + (files.length === 1 ? '' : 's'));
  });

  btnZip.addEventListener('click', () => {
    if (!current || !current.folderId) return;
    const ok = confirm('Download this entire folder as a ZIP?\nLarge folders may take a while and use a lot of data.');
    if (!ok) return;
    const url = '/api/folders/' + encodeURIComponent(current.folderId) + '/zip' +
                (current.subPath ? '?path=' + encodeURIComponent(current.subPath) : '');
    // Navigate at top level so the browser handles the streaming download.
    window.location.href = url;
  });

  btnDl.addEventListener('click', () => {
    // Fire separate tab downloads (simple, avoids zipping server-side for now).
    let i = 0;
    for (const { folderId, subPath, entry } of selected.values()) {
      setTimeout(() => triggerDownload(folderId, subPath, entry), i * 150);
      i++;
    }
    toast('Started ' + selected.size + ' download' + (selected.size === 1 ? '' : 's'));
  });
  btnClear.addEventListener('click', () => {
    selected.clear();
    document.querySelectorAll('.item.selected').forEach(n => n.classList.remove('selected'));
    updateToolbar();
  });

  function showUpload() {
    current = { action: 'upload' };
    selected.clear();
    lastEntries = []; lastFolderId = null; lastSubPath = '';
    renderSidebar();
    updateToolbar();
    crumbsEl.textContent = '';
    viewEl.className = 'view';
    viewEl.innerHTML = '';
    const card = document.createElement('div'); card.className = 'card';
    card.innerHTML = '<h2>📤 Send to phone</h2>' +
      '<p class="muted">Drop files below or tap to pick. They upload directly to the phone.</p>' +
      '<label id="drop" class="drop" for="fileInput">' +
        '<input type="file" id="fileInput" multiple hidden/>' +
        '<div class="drop-inner">' +
          '<div class="drop-icon">⬆</div>' +
          '<div class="drop-text">Drop files here</div>' +
          '<div class="muted">or click to choose</div>' +
        '</div>' +
      '</label>' +
      '<ul id="uploadList" class="upload-list"></ul>';
    viewEl.appendChild(card);

    const drop = card.querySelector('#drop');
    const fi = card.querySelector('#fileInput');
    fi.addEventListener('change', () => { handleFiles(fi.files); fi.value = ''; });
    ['dragenter','dragover'].forEach(t => drop.addEventListener(t, (e) => { e.preventDefault(); drop.classList.add('hover'); }));
    ['dragleave','drop'].forEach(t => drop.addEventListener(t, (e) => { e.preventDefault(); drop.classList.remove('hover'); }));
    drop.addEventListener('drop', (e) => {
      const files = e.dataTransfer && e.dataTransfer.files;
      if (files && files.length) handleFiles(files);
    });
  }

  async function showPinned() {
    current = { action: 'shared' };
    selected.clear();
    lastEntries = []; lastFolderId = null; lastSubPath = '';
    renderSidebar();
    updateToolbar();
    crumbsEl.textContent = '';
    viewEl.className = 'view list';
    viewEl.innerHTML = '<div class="empty">Loading…</div>';
    try {
      const r = await fetch('/api/files', { cache:'no-store' });
      const d = await r.json();
      const files = d.files || [];
      viewEl.innerHTML = '';
      if (!files.length) {
        viewEl.innerHTML = '<div class="empty">No pinned files. Use the + button in the app.</div>';
        return;
      }
      for (const f of files) {
        const item = document.createElement('div'); item.className = 'item';
        const icon = document.createElement('div'); icon.className = 'icon'; icon.textContent = fileEmoji(f.mime);
        const info = document.createElement('div'); info.className = 'info';
        const n = document.createElement('div'); n.className = 'name'; n.textContent = f.name;
        const s = document.createElement('div'); s.className = 'sub';
        s.textContent = fmt(f.size) + ' · ' + (f.mime || 'file');
        info.appendChild(n); info.appendChild(s);
        const a = document.createElement('a'); a.className = 'dl'; a.textContent = 'Download';
        a.href = '/api/files/' + encodeURIComponent(f.id); a.setAttribute('download', f.name);
        item.appendChild(icon); item.appendChild(info); item.appendChild(a);
        viewEl.appendChild(item);
      }
    } catch (e) {
      viewEl.innerHTML = '<div class="empty">Failed to load.</div>';
    }
  }

  function addUploadRow(name, total) {
    const ul = document.getElementById('uploadList');
    if (!ul) return null;
    const li = document.createElement('li'); li.className = 'item';
    li.innerHTML = '<div class="name"></div><div class="bar"><div></div></div><div class="size"></div>';
    li.querySelector('.name').textContent = name;
    li.querySelector('.size').textContent = total ? fmt(total) : '';
    ul.prepend(li);
    return li;
  }

  function uploadFile(file) {
    const row = addUploadRow(file.name, file.size);
    if (!row) return;
    const bar = row.querySelector('.bar > div');
    const sizeEl = row.querySelector('.size');
    const xhr = new XMLHttpRequest();
    xhr.open('POST', '/api/upload', true);
    xhr.upload.onprogress = (e) => {
      if (e.lengthComputable) {
        bar.style.width = ((e.loaded / e.total) * 100).toFixed(1) + '%';
        sizeEl.textContent = fmt(e.loaded) + ' / ' + fmt(e.total);
      }
    };
    xhr.onload = () => {
      if (xhr.status >= 200 && xhr.status < 300) {
        bar.style.width = '100%'; row.classList.add('done'); sizeEl.textContent = fmt(file.size);
      } else {
        row.classList.add('err'); sizeEl.textContent = 'failed';
      }
    };
    xhr.onerror = () => { row.classList.add('err'); sizeEl.textContent = 'failed'; };
    const form = new FormData(); form.append('file', file, file.name);
    xhr.send(form);
  }
  function handleFiles(files) { for (const f of files) uploadFile(f); }

  function fileEmoji(mime) {
    mime = mime || '';
    if (mime.startsWith('image/')) return '🖼';
    if (mime.startsWith('video/')) return '🎬';
    if (mime.startsWith('audio/')) return '🎵';
    if (mime.startsWith('text/')) return '📝';
    if (mime === 'application/pdf') return '📕';
    if (/zip|compressed|archive/.test(mime)) return '🗜';
    if (/word|document/.test(mime)) return '📄';
    if (/sheet|excel/.test(mime)) return '📊';
    if (/presentation|powerpoint/.test(mime)) return '📽';
    if (/apk|android/.test(mime)) return '📦';
    // Unknown → generic document, not folder (avoids confusion with real dirs).
    return '📄';
  }

  init();
  setInterval(() => { loadFolders(); }, 5000);
})();
""".trimIndent()
}
