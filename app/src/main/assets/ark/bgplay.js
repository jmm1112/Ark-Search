// Keeps websites playing media in background tabs, while the screen is locked, or after switching apps.
// Runs in MAIN world at document_start only while Settings › Sites › Background playback is enabled.
(() => {
  if (window.__arkBgPlayInstalled) return;
  try {
    Object.defineProperty(window, "__arkBgPlayInstalled", { value: true, configurable: false });
  } catch (_) { return; }

  let active = typeof window.__arkBgPlayInitial === "boolean" ? window.__arkBgPlayInitial : true;

  const props = [
    ["hidden", false],
    ["visibilityState", "visible"],
    ["webkitHidden", false],
    ["webkitVisibilityState", "visible"],
    ["mozHidden", false],
    ["mozVisibilityState", "visible"],
  ];

  const proto = window.Document && window.Document.prototype;
  for (const [name, fakeVal] of props) {
    try {
      const owner = (proto && Object.getOwnPropertyDescriptor(proto, name)) ? proto
        : (Object.getOwnPropertyDescriptor(document, name) ? document : null);
      if (!owner) continue;
      const orig = Object.getOwnPropertyDescriptor(owner, name);
      if (!orig || !orig.configurable) continue;
      Object.defineProperty(owner, name, {
        configurable: true,
        enumerable: orig.enumerable,
        get: function () {
          if (active) return fakeVal;
          return orig.get ? orig.get.call(this) : orig.value;
        },
      });
    } catch (_) {}
  }

  const stopVis = (e) => {
    if (!active) return;
    e.stopImmediatePropagation();
  };
  for (const ev of ["visibilitychange", "webkitvisibilitychange", "mozvisibilitychange"]) {
    try { window.addEventListener(ev, stopVis, true); } catch (_) {}
    try { document.addEventListener(ev, stopVis, true); } catch (_) {}
  }

  const applyConfig = (e) => {
    try {
      const next = e && e.detail && typeof e.detail.enabled === "boolean" ? e.detail.enabled : null;
      if (next !== null) active = next;
    } catch (_) {}
  };
  try { window.addEventListener("ark-bgplay-config", applyConfig); } catch (_) {}
  try { document.addEventListener("ark-bgplay-config", applyConfig); } catch (_) {}
})();
