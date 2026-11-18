// Shared list of APK sources. Loaded by the content script, popup and background worker.
// Each url() receives the Play package name (e.g. "com.whatsapp").
const APK_SOURCES = [
  {
    id: "apkpure-direct",
    name: "APKPure (direct download)",
    note: "Starts the download right away. Large apps may arrive as .xapk",
    url: (pkg) => `https://d.apkpure.com/b/APK/${encodeURIComponent(pkg)}?version=latest`
  },
  {
    id: "apkcombo",
    name: "APKCombo",
    note: "Pick version and architecture",
    url: (pkg) => `https://apkcombo.com/downloader/#package=${encodeURIComponent(pkg)}`
  },
  {
    id: "apkpure",
    name: "APKPure (app page)",
    note: "Browse versions",
    url: (pkg) => `https://apkpure.com/search?q=${encodeURIComponent(pkg)}`
  },
  {
    id: "apkmirror",
    name: "APKMirror",
    note: "Signature-verified uploads",
    url: (pkg) => `https://www.apkmirror.com/?post_type=app_release&searchtype=apk&s=${encodeURIComponent(pkg)}`
  },
  {
    id: "evozi",
    name: "Evozi APK Downloader",
    note: "Generates a link from Google's servers",
    url: (pkg) => `https://apps.evozi.com/apk-downloader/?id=${encodeURIComponent(pkg)}`
  }
];

const DEFAULT_SOURCE_ID = "apkpure-direct";

// Pull the package id out of a Play Store URL, or return null.
function getPackageFromUrl(href) {
  try {
    const u = new URL(href);
    if (u.hostname !== "play.google.com") return null;
    if (!u.pathname.startsWith("/store/apps/details")) return null;
    const id = u.searchParams.get("id");
    return id && /^[A-Za-z0-9_.]+$/.test(id) ? id : null;
  } catch {
    return null;
  }
}

// Accepts anything a user might paste: a full Play link, a link without https://,
// a market://details?id=... link, or a bare package name. Returns the package or null.
const PKG = "[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_]+)+";
const MIRROR_HOSTS = /(^|\.)(apkpure\.com|apkpure\.net|apkcombo\.com|apkmirror\.com|uptodown\.com)$/i;

function parsePackageInput(text) {
  let v = (text || "").trim();
  if (!v) return null;
  // Undo URL-encoding (Google search / redirect links) and HTML entities.
  for (let i = 0; i < 3; i++) {
    try { const d = decodeURIComponent(v); if (d === v) break; v = d; } catch { break; }
  }
  v = v.replace(/&amp;/gi, "&");

  // 1. Bare package name, e.g. com.whatsapp
  if (new RegExp("^" + PKG + "$").test(v)) return v;

  // 2. Any "id=<package>" anywhere: Play links, market:// links, share text with the app name in front, etc.
  const m = v.match(new RegExp("(?:^|[^A-Za-z0-9_])id=(" + PKG + ")"));
  if (m) return m[1];

  // 3. Mirror-site links that put the package in the path (e.g. apkpure.com/whatsapp/com.whatsapp)
  const urlText = v.match(/https?:\/\/\S+/i);
  if (urlText) {
    try {
      const u = new URL(urlText[0]);
      if (MIRROR_HOSTS.test(u.hostname)) {
        const seg = u.pathname.split("/").reverse().find(
          (s) => new RegExp("^" + PKG + "$").test(s) && !/\.(apk|xapk|apkm|apks|html?)$/i.test(s)
        );
        if (seg) return seg;
      }
    } catch {}
  }
  return null;
}

function getSource(id) {
  return APK_SOURCES.find((s) => s.id === id) || APK_SOURCES.find((s) => s.id === DEFAULT_SOURCE_ID);
}
