// 2%APK - hidden page that downloads the file, looks inside it, and converts
// single-APK bundles to a plain .apk before anything is saved to disk.

const MAX_IN_BROWSER = 300 * 1024 * 1024; // bigger files go straight to Chrome's downloader
const send = (m) => chrome.runtime.sendMessage(m);
const APK_TYPE = "application/vnd.android.package-archive";
const XAPK_TYPE = "application/xapk-package-archive";
const typed = (blob, type) => new Blob([blob], { type });

chrome.runtime.onMessage.addListener((msg) => {
  if (msg?.target !== "offscreen") return;
  if (msg.type === "fetch") run(msg).catch((e) => send({ type: "fallback", jobId: msg.jobId, reason: String(e) }));
  if (msg.type === "revoke") URL.revokeObjectURL(msg.url);
});

const clean = (s) => s.replace(/[\\/:*?"<>|\x00-\x1f]/g, "_").trim() || "app";

function filenameFrom(res, pkg) {
  const cd = res.headers.get("content-disposition") || "";
  let m = cd.match(/filename\*\s*=\s*UTF-8''([^;]+)/i);
  if (m) { try { return clean(decodeURIComponent(m[1].replace(/"/g, ""))); } catch {} }
  m = cd.match(/filename\s*=\s*"?([^";]+)"?/i);
  if (m) return clean(m[1]);
  const last = decodeURIComponent(new URL(res.url).pathname.split("/").pop() || "");
  if (/\.(apk|xapk|apkm|apks)$/i.test(last)) return clean(last);
  return pkg + ".xapk";
}

// ---------- minimal ZIP reader (central directory + stored/deflate entries) ----------
function readZip(buf) {
  const dv = new DataView(buf);
  const len = buf.byteLength;
  let eocd = -1;
  for (let i = len - 22; i >= Math.max(0, len - 65557); i--) {
    if (dv.getUint32(i, true) === 0x06054b50) { eocd = i; break; }
  }
  if (eocd < 0) throw new Error("Not a ZIP file");
  const count = dv.getUint16(eocd + 10, true);
  let p = dv.getUint32(eocd + 16, true);
  if (p === 0xffffffff) throw new Error("ZIP64 not supported");
  const dec = new TextDecoder();
  const entries = [];
  for (let n = 0; n < count; n++) {
    if (dv.getUint32(p, true) !== 0x02014b50) throw new Error("Bad ZIP directory");
    const nameLen = dv.getUint16(p + 28, true);
    const extraLen = dv.getUint16(p + 30, true);
    const commentLen = dv.getUint16(p + 32, true);
    entries.push({
      method: dv.getUint16(p + 10, true),
      compSize: dv.getUint32(p + 20, true),
      size: dv.getUint32(p + 24, true),
      offset: dv.getUint32(p + 42, true),
      name: dec.decode(new Uint8Array(buf, p + 46, nameLen))
    });
    p += 46 + nameLen + extraLen + commentLen;
  }
  return entries;
}

async function extract(buf, e) {
  const dv = new DataView(buf);
  if (dv.getUint32(e.offset, true) !== 0x04034b50) throw new Error("Bad ZIP entry: " + e.name);
  const start = e.offset + 30 + dv.getUint16(e.offset + 26, true) + dv.getUint16(e.offset + 28, true);
  const data = new Uint8Array(buf, start, e.compSize);
  if (e.method === 0) return new Blob([data]);
  if (e.method === 8) {
    const stream = new Blob([data]).stream().pipeThrough(new DecompressionStream("deflate-raw"));
    return await new Response(stream).blob();
  }
  throw new Error("Unsupported compression in " + e.name);
}

// ---------- main ----------
async function run({ jobId, url, pkg }) {
  let res;
  try {
    res = await fetch(url, { credentials: "include" });
  } catch (e) {
    return send({ type: "fallback", jobId, reason: "fetch blocked" });
  }
  if (!res.ok) return send({ type: "fallback", jobId, reason: "HTTP " + res.status });
  if (/text\/html/i.test(res.headers.get("content-type") || "")) {
    res.body?.cancel();
    return send({ type: "open-page", jobId });
  }
  const total = Number(res.headers.get("content-length")) || 0;
  if (total > MAX_IN_BROWSER) {
    res.body?.cancel();
    return send({ type: "fallback", jobId, reason: "large" });
  }
  const name = filenameFrom(res, pkg);

  // Read with progress
  const reader = res.body.getReader();
  const chunks = [];
  let got = 0, last = 0;
  for (;;) {
    const { done, value } = await reader.read();
    if (done) break;
    chunks.push(value);
    got += value.length;
    if (got > MAX_IN_BROWSER) { reader.cancel(); return send({ type: "fallback", jobId, reason: "large" }); }
    if (Date.now() - last > 400) { last = Date.now(); send({ type: "progress", jobId, received: got, total }); }
  }
  send({ type: "progress", jobId, received: got, total: total || got });

  const blob = new Blob(chunks);
  chunks.length = 0;
  const buf = await blob.arrayBuffer();
  const head = new Uint8Array(buf, 0, Math.min(2, buf.byteLength));
  if (head[0] !== 0x50 || head[1] !== 0x4b) {
    return send({ type: head[0] === 0x3c ? "open-page" : "fallback", jobId, reason: "not a zip" });
  }

  const base = name.replace(/\.(xapk|apkm|apks|apk|zip)$/i, "");
  let entries;
  try { entries = readZip(buf); }
  catch { return send({ type: "result", jobId, kind: "xapk", main: { url: URL.createObjectURL(typed(blob, XAPK_TYPE)), filename: name }, obb: [] }); }

  // Already a real APK
  if (entries.some((e) => e.name === "AndroidManifest.xml")) {
    return send({ type: "result", jobId, kind: "apk", main: { url: URL.createObjectURL(typed(blob, APK_TYPE)), filename: base + ".apk" }, obb: [], note: "It's already an APK, ready to install." });
  }

  const apks = entries.filter((e) => /\.apk$/i.test(e.name) && !e.name.includes("/"));
  if (apks.length === 1) {
    // Single-APK bundle: extract it right here (original signature kept)
    send({ type: "progress", jobId, received: got, total: total || got, stage: "Extracting APK from XAPK…" });
    const apk = await extract(buf, apks[0]);
    const obb = [];
    for (const e of entries.filter((x) => /^Android\/obb\/.+[^/]$/.test(x.name))) {
      const rel = e.name.replace(/^Android\/obb\//, "").split("/").map(clean).join("/");
      obb.push({ url: URL.createObjectURL(typed(await extract(buf, e), "application/octet-stream")), filename: `${clean(base)} - obb/${rel}` });
    }
    return send({
      type: "result", jobId, kind: "apk",
      main: { url: URL.createObjectURL(typed(apk, APK_TYPE)), filename: base + ".apk" }, obb,
      note: "Converted from XAPK inside Chrome (original signature kept)." + (obb.length ? " Game data saved in the \"- obb\" folder; copy it to /sdcard/Android/obb/." : "")
    });
  }

  // Split APKs: save the bundle; the background page hands it to the helper to merge.
  send({ type: "result", jobId, kind: "xapk", splits: apks.length, main: { url: URL.createObjectURL(typed(blob, XAPK_TYPE)), filename: name }, obb: [] });
}
