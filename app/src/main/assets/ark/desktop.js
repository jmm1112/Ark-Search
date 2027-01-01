// Desktop site viewport helper: runs at document_start on top-level HTTP(S) pages when Desktop
// site mode is active so mobile-targeted <meta name="viewport"> tags (width=device-width,
// initial-scale=1, maximum-scale=1, user-scalable=no) can't trap the desktop layout in a zoomed-in
// phone-width view. Keeps pinch-zoom unlocked so users can zoom in or back out freely.
(() => {
  if (window.top !== window) return;
  if (!/^https?:$/i.test(location.protocol)) return;
  const ua = navigator.userAgent || "";
  if (!/\bX11;\s*Linux\b/i.test(ua) || /\bAndroid\b/i.test(ua)) return;

  const DESKTOP_WIDTH = 1280;
  const computeScale = () => {
    const sw = Number(window.screen && window.screen.width) || 0;
    if (sw <= 0 || sw >= DESKTOP_WIDTH) return 1;
    return Math.max(0.25, Math.min(1, Math.round((sw / DESKTOP_WIDTH) * 1000) / 1000));
  };
  const desiredContent = () => {
    const scale = computeScale();
    return `width=${DESKTOP_WIDTH}, initial-scale=${scale}, minimum-scale=0.1, maximum-scale=5.0, user-scalable=yes`;
  };

  let applying = false;
  let headObserved = null;
  let observer = null;

  const syncObserver = () => {
    if (!observer) return;
    const head = document.head;
    if (head && headObserved !== head) {
      observer.disconnect();
      observer.observe(head, {
        childList: true,
        subtree: false,
        attributes: true,
        attributeFilter: ["content", "name"],
      });
      headObserved = head;
    } else if (!head && document.documentElement && headObserved !== document.documentElement) {
      observer.disconnect();
      observer.observe(document.documentElement, { childList: true, subtree: false });
      headObserved = document.documentElement;
    }
  };

  const applyViewport = () => {
    if (applying) return;
    applying = true;
    try {
      const container = document.head || document.documentElement;
      if (!container) return;
      const want = desiredContent();
      const metas = [...document.querySelectorAll('meta[name="viewport" i]')];
      let primary = metas[0] || null;
      for (let i = 1; i < metas.length; i++) {
        try { metas[i].remove(); } catch (_) {}
      }
      if (!primary) {
        primary = document.createElement("meta");
        primary.setAttribute("name", "viewport");
        primary.setAttribute("content", want);
        container.prepend(primary);
      } else {
        if (primary.getAttribute("content") !== want) primary.setAttribute("content", want);
        if (document.head && primary.parentElement !== document.head) {
          document.head.prepend(primary);
        }
      }
      syncObserver();
    } catch (_) {
    } finally {
      applying = false;
    }
  };

  try {
    observer = new MutationObserver(() => applyViewport());
  } catch (_) {}

  applyViewport();
  document.addEventListener("DOMContentLoaded", applyViewport, { once: true });
  window.addEventListener("load", applyViewport, { once: true });
})();
