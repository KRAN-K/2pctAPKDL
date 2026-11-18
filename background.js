importScripts("sources.js");

// Native helper (installed by xapk-converter\install.bat) that merges split APKs.
const HOST = "com.twopct.apk";
const DIRECT = getSource("apkpure-direct");
const BUNDLE_RE = /\.(xapk|apkm|apks)$/i;
const APK_RE = /\.apk$/i;
const DEFAULTS = { autoConvert: true, deleteXapk: true };
const getSettings = () => chrome.storage.sync.get(DEFAULTS);

// ---------- state (session storage survives the worker sleeping) ----------
const jobKey = (id) => "job_" + id;
const dlKey = (id) => "dl_" + id;
async function getJob(id) { return (await chrome.storage.session.get(jobKey(id)))[jobKey(id)] || null; }
async function saveJob(job, makeLast = true) {
  await chrome.storage.session.set(makeLast ? { [jobKey(job.id)]: job, lastJob: job.id } : { [jobKey(job.id)]: job });
}
async function getDl(id) { return (await chrome.storage.session.get(dlKey(id)))[dlKey(id)] || null; }
const setDl = (id, info) => chrome.storage.session.set({ [dlKey(id)]: info });
const baseName = (p) => (p || "").split(/[\\/]/).pop();

function notify(job, title, message) {
  chrome.notifications.create(jobKey(job.id), { type: "basic", iconUrl: "icons/icon128.png", title, message });
}

// ---------- native helper ----------
function callHelper(msg) {
  return new Promise((resolve) => {
    let port, answered = false;
    try { port = chrome.runtime.connectNative(HOST); }
    catch { return resolve({ ok: false, error: "NO_HOST" }); }
    port.onMessage.addListener((m) => { answered = true; resolve(m); port.disconnect(); });
    port.onDisconnect.addListener(() => {
      if (answered) return;
      const err = chrome.runtime.lastError?.message || "";
      resolve({ ok: false, error: /not found|forbidden/i.test(err) ? "NO_HOST" : err || "The converter closed unexpectedly." });
    });
    port.postMessage(msg);
  });
}

// ---------- offscreen page (does the fetch + in-browser XAPK extraction) ----------
async function ensureOffscreen() {
  if (chrome.offscreen.hasDocument && (await chrome.offscreen.hasDocument())) return;
  try {
    await chrome.offscreen.createDocument({
      url: "offscreen.html",
      reasons: ["BLOBS"],
      justification: "Download XAPK bundles and extract the APK before saving"
    });
  } catch (e) {
    if (!/single offscreen|already/i.test(String(e))) throw e;
  }
}

// ---------- download flow ----------
async function startDownload(pkg, tabIndex) {
  const job = { id: Date.now(), pkg, url: DIRECT.url(pkg), tabIndex, stage: "downloading", msg: "Downloading…", received: 0, total: 0 };
  await saveJob(job);
  try {
    await ensureOffscreen();
    chrome.runtime.sendMessage({ target: "offscreen", type: "fetch", jobId: job.id, url: job.url, pkg });
  } catch {
    await directDownload(job);
  }
  return { ok: true, id: job.id };
}

// Fallback: let Chrome download the file itself (big files, blocked fetch).
async function directDownload(job) {
  try {
    const dlId = await chrome.downloads.download({ url: job.url, conflictAction: "uniquify" });
    job.dlId = dlId;
    job.mode = "direct";
    job.msg = "Downloading…";
    await setDl(dlId, { jobId: job.id, kind: "auto" });
    await saveJob(job);
  } catch {
    await pageFallback(job);
  }
}

async function pageFallback(job) {
  job.stage = "failed";
  job.msg = "APKPure wants you to open the page first. Opened it in a new tab.";
  await saveJob(job);
  chrome.tabs.create({ url: job.url, index: job.tabIndex });
}

// Chrome sometimes ignores the filename for files built inside the extension
// (they come out as <random-id>.txt), so we also supply the name when Chrome asks.
const pendingNames = new Map();
async function rememberName(url, filename) {
  pendingNames.set(url, filename);
  await chrome.storage.session.set({ ["name_" + url]: filename });
}
chrome.downloads.onDeterminingFilename.addListener((item, suggest) => {
  const url = item.url || "";
  if (!url.startsWith("blob:chrome-extension://" + chrome.runtime.id)) return; // not ours: Chrome decides
  const name = pendingNames.get(url);
  if (name) {
    pendingNames.delete(url);
    suggest({ filename: name, conflictAction: "uniquify" });
    return;
  }
  chrome.storage.session.get("name_" + url).then((r) => {
    const n = r["name_" + url];
    suggest(n ? { filename: n, conflictAction: "uniquify" } : undefined);
  });
  return true; // answering asynchronously
});

async function saveResult(job, r) {
  job.stage = "saving";
  job.msg = "Saving…";
  job.kind = r.kind;
  job.note = r.note;
  await rememberName(r.main.url, r.main.filename);
  const dlId = await chrome.downloads.download({ url: r.main.url, filename: r.main.filename, conflictAction: "uniquify" });
  job.dlId = dlId;
  await setDl(dlId, { jobId: job.id, kind: r.kind, blobUrl: r.main.url });
  for (const o of r.obb || []) {
    await rememberName(o.url, o.filename);
    const id = await chrome.downloads.download({ url: o.url, filename: o.filename, conflictAction: "overwrite" });
    await setDl(id, { jobId: job.id, kind: "obb", blobUrl: o.url });
  }
  await saveJob(job);
}

async function bundleSaved(job) {
  const { autoConvert } = await getSettings();
  if (autoConvert) return convertJob(job);
  job.stage = "saved-xapk";
  job.msg = "Saved as XAPK (auto-convert is off). Click Convert to make an APK.";
  await saveJob(job);
  notify(job, "XAPK saved", baseName(job.file));
}

async function convertJob(job) {
  job.stage = "converting";
  job.msg = "Split APKs inside. Merging into one APK…";
  await saveJob(job);

  const r = await callHelper({ action: "convert", path: job.file });
  if (r.ok) {
    job.stage = "ready";
    job.apk = r.apk;
    job.converted = true;
    job.msg = r.resigned
      ? "Merged into one APK and re-signed. Uninstall any Play Store copy before installing."
      : "Converted to APK (original signature kept).";
    const { deleteXapk } = await getSettings();
    if (deleteXapk && job.dlId != null && BUNDLE_RE.test(job.file || "")) {
      try { await chrome.downloads.removeFile(job.dlId); await chrome.downloads.erase({ id: job.dlId }); job.msg += " The .xapk was deleted."; } catch {}
    }
    notify(job, "APK ready", baseName(r.apk));
  } else if (r.error === "NO_HOST") {
    job.stage = "needs-setup";
    job.msg = "This app comes as split APKs, which need the converter helper. Run xapk-converter\\install.bat once, then click Convert.";
    notify(job, "XAPK saved", "Split APKs: run install.bat once to convert them.");
  } else if (r.error === "JAVA_MISSING") {
    job.stage = "needs-setup";
    job.msg = "Merging split APKs needs Java. Run install.bat (it can install Java), restart Chrome, then click Convert.";
    notify(job, "Java needed", "Run install.bat, then click Convert.");
  } else {
    job.stage = "convert-failed";
    job.msg = "Conversion failed: " + (r.error || "unknown error");
    notify(job, "Conversion failed", r.error || "unknown error");
  }
  await saveJob(job);
}

chrome.downloads.onChanged.addListener(async (d) => {
  const map = await getDl(d.id);
  if (!map) return;
  const job = await getJob(map.jobId);
  if (!job) return;

  if (d.filename?.current && map.kind !== "obb") { job.file = d.filename.current; await saveJob(job, false); }
  const state = d.state?.current;
  if (!state || state === "in_progress") return;

  if (map.blobUrl) {
    chrome.runtime.sendMessage({ target: "offscreen", type: "revoke", url: map.blobUrl }).catch(() => {});
    chrome.storage.session.remove("name_" + map.blobUrl);
  }
  if (map.kind === "obb") return;

  if (state === "interrupted") {
    if (map.kind === "auto") return pageFallback(job);
    job.stage = "failed";
    job.msg = "Saving the file failed.";
    return saveJob(job);
  }

  // complete
  const [item] = await chrome.downloads.search({ id: d.id });
  job.file = item?.filename || job.file;
  const name = baseName(job.file);

  if (map.kind === "apk" || (map.kind === "auto" && APK_RE.test(name))) {
    job.stage = "ready";
    job.apk = job.file;
    job.msg = job.note || "It's already an APK, ready to install.";
    await saveJob(job);
    notify(job, "APK ready", name);
  } else if (map.kind === "xapk" || (map.kind === "auto" && BUNDLE_RE.test(name))) {
    await bundleSaved(job);
  } else {
    job.stage = "failed";
    job.msg = `Got "${name}" instead of an APK. Try one of the other download sites.`;
    await saveJob(job);
  }
});

// After the user runs the setup, wait for the helper to appear (up to ~5 min),
// then convert any XAPK that was waiting for it.
let watching = false;
async function watchForHelper() {
  if (watching) return;
  watching = true;
  try {
    for (let i = 0; i < 100; i++) {
      const r = await callHelper({ action: "ping" });
      if (r.ok && r.java) break;
      await new Promise((res) => setTimeout(res, 3000));
    }
    const { autoConvert } = await getSettings();
    if (!autoConvert) return;
    const all = await chrome.storage.session.get(null);
    for (const [k, job] of Object.entries(all)) {
      if (k.startsWith("job_") && job?.stage === "needs-setup" && job.file) await convertJob(job);
    }
  } finally {
    watching = false;
  }
}

async function showJob(id) {
  const job = await getJob(id);
  if (!job) return;
  if (job.converted && job.apk) await callHelper({ action: "reveal", path: job.apk });
  else if (job.dlId != null) chrome.downloads.show(job.dlId);
}

chrome.notifications.onClicked.addListener((nid) => {
  if (nid.startsWith("job_")) showJob(Number(nid.slice(4)));
});

// ---------- messages ----------
chrome.runtime.onMessage.addListener((msg, sender, sendResponse) => {
  if (msg?.target === "offscreen") return; // meant for the offscreen page

  // From the offscreen page
  if (msg?.type === "progress" || msg?.type === "fallback" || msg?.type === "open-page" || msg?.type === "result") {
    getJob(msg.jobId).then(async (job) => {
      if (!job) return;
      if (msg.type === "progress") {
        job.received = msg.received;
        job.total = msg.total;
        if (msg.stage) job.msg = msg.stage;
        await saveJob(job, false);
      } else if (msg.type === "fallback") {
        await directDownload(job);
      } else if (msg.type === "open-page") {
        await pageFallback(job);
      } else {
        await saveResult(job, msg);
      }
    });
    return;
  }

  const tabIndex = sender.tab ? sender.tab.index + 1 : undefined;
  if (msg?.type === "download") {
    const pkg = parsePackageInput(msg.pkg || "");
    if (!pkg) return sendResponse({ ok: false });
    startDownload(pkg, tabIndex).then(sendResponse);
    return true;
  }
  if (msg?.type === "convert") {
    getJob(msg.id).then(async (job) => {
      if (job?.file) await convertJob(job);
      sendResponse({ ok: true });
    });
    return true;
  }
  if (msg?.type === "show") {
    showJob(msg.id).then(() => sendResponse({ ok: true }));
    return true;
  }
  if (msg?.type === "setup-launched") {
    watchForHelper();
    return;
  }
  if (msg?.type === "helper-status") {
    callHelper({ action: "ping" }).then(sendResponse);
    return true;
  }
  if (msg?.type === "open" && typeof msg.url === "string" && msg.url.startsWith("https://")) {
    chrome.tabs.create({ url: msg.url, index: tabIndex });
  }
});

// Right-click a Play Store app link -> Download APK.
chrome.runtime.onInstalled.addListener(() => {
  chrome.contextMenus.create({
    id: "pad-link",
    title: "Download APK with 2%APK",
    contexts: ["link"],
    targetUrlPatterns: ["https://play.google.com/store/apps/details*"]
  });
});
chrome.contextMenus.onClicked.addListener((info, tab) => {
  const pkg = getPackageFromUrl(info.linkUrl || "");
  if (pkg) startDownload(pkg, tab ? tab.index + 1 : undefined);
});
