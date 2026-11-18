const $ = (id) => document.getElementById(id);
const input = $("pkg"), goBtn = $("go"), hint = $("hint");
const jobBox = $("job"), bar = $("bar");
let currentJobId = null, pollTimer = null;

const baseName = (p) => (p || "").split(/[\\/]/).pop();

function setHint(text, err = false) {
  hint.textContent = text;
  hint.className = err ? "err" : "";
}

function validate() {
  const pkg = parsePackageInput(input.value);
  const empty = !input.value.trim();
  goBtn.disabled = !pkg;
  input.classList.toggle("bad", !empty && !pkg);
  if (empty) setHint("");
  else if (!pkg && /play\.google\.com\/store\/search/i.test(input.value))
    setHint("That's a search results page. Open the app's page (or open this popup on the search page and pick the app from the list).", true);
  else if (!pkg) setHint("Couldn't find an app in that. Use the link from the app's own Play Store page (it contains ?id=).", true);
  else setHint("Ready to download: " + pkg);
  for (const b of $("sources").querySelectorAll("button")) b.disabled = !pkg;
  return pkg;
}

// ---------- job status ----------
function renderJob(job) {
  if (!job) return;
  currentJobId = job.id;
  jobBox.style.display = "block";
  const file = job.apk || job.file;
  $("jobTitle").textContent = file ? baseName(file) : job.pkg;
  $("jobMsg").textContent = job.msg || "";
  jobBox.className = job.stage === "ready" ? "ready" : /fail/.test(job.stage) ? "err" : "";

  const busy = ["downloading", "saving", "converting"].includes(job.stage);
  bar.style.display = busy ? "block" : "none";
  bar.classList.toggle("indeterminate", job.stage !== "downloading" || (job.mode !== "direct" && !job.total));
  const bundle = ["needs-setup", "convert-failed", "saved-xapk"].includes(job.stage);
  $("showBtn").style.display = job.stage === "ready" || bundle ? "block" : "none";
  $("convertBtn").style.display = bundle ? "block" : "none";
  $("jobSetup").style.display = job.stage === "needs-setup" ? "block" : "none";

  clearInterval(pollTimer);
  if (job.stage === "downloading") {
    if (job.mode === "direct" && job.dlId != null) pollTimer = setInterval(() => pollProgress(job.dlId), 500);
    else if (job.received) showProgress(job.received, job.total, job.msg);
  }
}

const mb = (n) => (n / 1048576).toFixed(1);
function showProgress(got, total, stageMsg) {
  const pct = total > 0 ? Math.round((got / total) * 100) : 0;
  bar.firstElementChild.style.width = pct + "%";
  $("jobMsg").textContent = stageMsg && !/^Downloading/.test(stageMsg) ? stageMsg
    : total > 0 ? `Downloading… ${pct}% (${mb(got)} / ${mb(total)} MB)` : `Downloading… ${mb(got)} MB`;
}

async function pollProgress(id) {
  const [item] = await chrome.downloads.search({ id });
  if (!item) return;
  showProgress(item.bytesReceived, item.totalBytes);
  if (item.filename) $("jobTitle").textContent = baseName(item.filename);
}

async function loadLastJob() {
  const { lastJob } = await chrome.storage.session.get("lastJob");
  if (lastJob == null) return;
  const key = "job_" + lastJob;
  renderJob((await chrome.storage.session.get(key))[key]);
}

chrome.storage.onChanged.addListener((changes, area) => {
  if (area !== "session") return;
  for (const [k, v] of Object.entries(changes)) {
    if (k.startsWith("job_") && v.newValue && (currentJobId == null || v.newValue.id === currentJobId)) renderJob(v.newValue);
  }
  if (changes.lastJob) loadLastJob();
});

// ---------- actions ----------
function download() {
  const pkg = validate();
  if (!pkg) return;
  goBtn.disabled = true;
  setHint("Starting download…");
  chrome.runtime.sendMessage({ type: "download", pkg }, (res) => {
    goBtn.disabled = false;
    if (res?.ok) {
      setHint("");
      currentJobId = res.id;
      loadLastJob();
    } else setHint("Direct download failed. Opened the download page in a new tab.", true);
  });
}

goBtn.addEventListener("click", download);
input.addEventListener("input", validate);
input.addEventListener("keydown", (e) => { if (e.key === "Enter" && !goBtn.disabled) download(); });
$("paste").addEventListener("click", async () => {
  try { input.value = (await navigator.clipboard.readText()).trim(); validate(); }
  catch { setHint("Couldn't read the clipboard. Press Ctrl+V in the box instead.", true); }
});
$("showBtn").addEventListener("click", () => chrome.runtime.sendMessage({ type: "show", id: currentJobId }));
$("convertBtn").addEventListener("click", () => chrome.runtime.sendMessage({ type: "convert", id: currentJobId }));

for (const src of APK_SOURCES) {
  const b = document.createElement("button");
  b.className = "src";
  b.disabled = true;
  b.textContent = src.name;
  const s = document.createElement("small");
  s.textContent = src.note;
  b.appendChild(s);
  b.addEventListener("click", () => {
    const pkg = parsePackageInput(input.value);
    if (pkg) chrome.tabs.create({ url: src.url(pkg) });
  });
  $("sources").appendChild(b);
}

// ---------- auto-detect the page you're on ----------
chrome.tabs.query({ active: true, currentWindow: true }, ([tab]) => {
  const pkg = tab && getPackageFromUrl(tab.url || "");
  if (pkg) {
    input.value = tab.url;
    const name = (tab.title || "").replace(/\s*-\s*Apps on Google Play\s*$/i, "").trim();
    const app = $("app");
    app.style.display = "block";
    app.textContent = "This page: " + (name || pkg);
    const s = document.createElement("small");
    s.textContent = pkg;
    app.appendChild(s);
    goBtn.focus();
  } else if (tab && /^https:\/\/play\.google\.com\//.test(tab.url || "")) {
    // Search results / category page: list the apps on it to pick from.
    chrome.tabs.sendMessage(tab.id, { type: "list-apps" }, (apps) => {
      if (chrome.runtime.lastError || !apps?.length) {
        setHint("No apps found on this page. Open an app's page, or reload the tab and try again.");
        return;
      }
      showAppPicker(apps);
    });
    input.focus();
  } else {
    input.focus();
  }
  validate();
});

function showAppPicker(apps) {
  const box = $("app");
  box.style.display = "block";
  box.textContent = "Apps on this page: click one to select it";
  const list = document.createElement("div");
  list.className = "picker";
  for (const a of apps) {
    const b = document.createElement("button");
    b.textContent = a.name;
    const s = document.createElement("small");
    s.textContent = a.pkg;
    b.appendChild(s);
    b.addEventListener("click", () => {
      input.value = "https://play.google.com/store/apps/details?id=" + a.pkg;
      for (const x of list.children) x.classList.remove("sel");
      b.classList.add("sel");
      validate();
      goBtn.focus();
    });
    list.appendChild(b);
  }
  box.appendChild(list);
}

// ---------- settings ----------
chrome.storage.sync.get({ autoConvert: true, deleteXapk: true }, (s) => {
  $("autoConvert").checked = s.autoConvert;
  $("deleteXapk").checked = s.deleteXapk;
  $("deleteXapk").disabled = !s.autoConvert;
});
$("autoConvert").addEventListener("change", (e) => {
  chrome.storage.sync.set({ autoConvert: e.target.checked });
  $("deleteXapk").disabled = !e.target.checked;
});
$("deleteXapk").addEventListener("change", (e) => chrome.storage.sync.set({ deleteXapk: e.target.checked }));

// ---------- one-time converter setup link ----------
// 1st click: saves 2pctAPK-setup.bat to Downloads. Next click: runs it.
// Chrome only allows "allow"/"open" right inside a click, so the click handler uses
// the last known state (refreshed every second) instead of waiting on lookups.
const SETUP_URL = chrome.runtime.getURL("setup/2pctAPK-setup.bat");
let setupState = null;
const risky = (it) => it && it.state === "in_progress" && it.danger && !["safe", "accepted"].includes(it.danger);

async function refreshSetupLabel() {
  const { setupDl } = await chrome.storage.local.get("setupDl");
  let item = null;
  if (setupDl != null) {
    [item] = await chrome.downloads.search({ id: setupDl });
    if (!item || item.exists === false || item.state === "interrupted") item = null;
  }
  setupState = item;
  let label = "⬇ Set up the converter (one time)";
  if (risky(item)) label = "✔ Click to allow the setup file";
  else if (item?.state === "in_progress") label = "Downloading setup…";
  else if (item?.state === "complete") label = "▶ Run converter setup";
  for (const id of ["jobSetup", "footSetup"]) $(id).textContent = label;
}
refreshSetupLabel();
setInterval(refreshSetupLabel, 1000);

function setupHint(text) {
  $("jobSetupHint").textContent = text;
  if ($("jobSetup").style.display === "none") $("helper").textContent = text;
}

function onSetupClick(e) {
  e.preventDefault();
  const item = setupState;
  try {
    if (risky(item)) {
      chrome.downloads.acceptDanger(item.id);
      setupHint("Allowed. Click ▶ Run converter setup once it finishes.");
    } else if (item?.state === "complete") {
      chrome.downloads.open(item.id);
      chrome.runtime.sendMessage({ type: "setup-launched" });
      setupHint("Setup is running. When it says \"All set\", the waiting XAPK converts automatically. If Windows asks, choose Run.");
    } else if (!item) {
      chrome.downloads.download({ url: SETUP_URL, filename: "2pctAPK-setup.bat", conflictAction: "overwrite" }).then((id) => {
        chrome.storage.local.set({ setupDl: id });
        setupHint("Downloading setup… then click the link again to run it.");
        refreshSetupLabel();
      });
    }
  } catch (err) {
    setupHint("Couldn't start the setup (" + err.message + "). Opening Downloads: double-click 2pctAPK-setup.bat there.");
    if (item) chrome.downloads.show(item.id);
  }
}
$("jobSetup").addEventListener("click", onSetupClick);
$("footSetup").addEventListener("click", onSetupClick);

// ---------- converter helper status ----------
function updateHelperStatus(r) {
  const el = $("helper");
  $("footSetup").style.display = r?.ok && r.java ? "none" : "inline";
  if (r?.ok) {
    el.textContent = r.java ? "✔ Converter helper installed: all XAPKs convert automatically." : "✔ Helper installed, but Java is missing (needed for split apps). Rerun install.bat.";
    el.className = r.java ? "foot" : "foot warn";
  } else {
    el.textContent = "Single-APK XAPKs convert right in Chrome. Split apps need the one-time converter setup:";
    el.className = "foot warn";
  }
}
chrome.runtime.sendMessage({ type: "helper-status" }, updateHelperStatus);

loadLastJob();
