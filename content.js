// Injects a floating "Download APK" button on Play Store app pages.
// Play is a single-page app, so we watch for URL changes instead of relying on page loads.
(() => {
  const ROOT_ID = "pad-root";
  let lastUrl = "";

  function open(url) {
    chrome.runtime.sendMessage({ type: "open", url });
  }

  function render() {
    if (location.href === lastUrl) return;
    lastUrl = location.href;

    document.getElementById(ROOT_ID)?.remove();
    const pkg = getPackageFromUrl(location.href);
    if (!pkg) return;

    const root = document.createElement("div");
    root.id = ROOT_ID;

    const main = document.createElement("button");
    main.className = "pad-main";
    main.title = `Download the APK for ${pkg}`;
    main.textContent = "⬇ Download APK";
    main.addEventListener("click", () => {
      main.textContent = "Downloading…";
      chrome.runtime.sendMessage({ type: "download", pkg }, () => {
        setTimeout(() => (main.textContent = "⬇ Download APK"), 2000);
      });
    });

    const toggle = document.createElement("button");
    toggle.className = "pad-toggle";
    toggle.title = "More sources";
    toggle.textContent = "▾";

    const menu = document.createElement("div");
    menu.className = "pad-menu";
    menu.hidden = true;

    const header = document.createElement("div");
    header.className = "pad-pkg";
    header.textContent = pkg;
    header.title = "Click to copy package name";
    header.addEventListener("click", () => {
      navigator.clipboard.writeText(pkg);
      header.textContent = "Copied!";
      setTimeout(() => (header.textContent = pkg), 1000);
    });
    menu.appendChild(header);

    for (const src of APK_SOURCES) {
      const item = document.createElement("button");
      item.className = "pad-item";
      const name = document.createElement("span");
      name.textContent = src.name;
      const note = document.createElement("small");
      note.textContent = src.note;
      item.append(name, note);
      item.addEventListener("click", () => {
        menu.hidden = true;
        open(src.url(pkg));
      });
      menu.appendChild(item);
    }

    toggle.addEventListener("click", (e) => {
      e.stopPropagation();
      menu.hidden = !menu.hidden;
    });
    document.addEventListener("click", (e) => {
      if (!root.contains(e.target)) menu.hidden = true;
    });

    const bar = document.createElement("div");
    bar.className = "pad-bar";
    bar.append(main, toggle);
    root.append(menu, bar);
    document.body.appendChild(root);
  }

  // Popup asks: which apps are on this page? (search results, categories, home, etc.)
  chrome.runtime.onMessage.addListener((msg, _sender, sendResponse) => {
    if (msg?.type !== "list-apps") return;
    const apps = new Map();
    for (const a of document.querySelectorAll('a[href*="/store/apps/details"]')) {
      const pkg = getPackageFromUrl(a.href);
      if (!pkg || apps.has(pkg)) continue;
      const img = a.querySelector("img[alt]");
      let name = (a.getAttribute("aria-label") || a.innerText || img?.alt || "").split("\n").map((s) => s.trim()).find(Boolean) || pkg;
      apps.set(pkg, { pkg, name: name.slice(0, 60) });
      if (apps.size >= 30) break;
    }
    sendResponse([...apps.values()]);
  });

  // Detect SPA navigation.
  new MutationObserver(render).observe(document, { subtree: true, childList: true });
  window.addEventListener("popstate", render);
  render();
})();
