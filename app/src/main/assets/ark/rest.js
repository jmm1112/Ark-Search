// Silent videos stop while their page is out of sight (another tab is in front, or Ark isn't on screen) and go on when
// it's back. Gecko keeps fetching and unpacking them otherwise, and nobody sees or hears it. Anything with sound is
// left alone: that is listened to. So is a call's picture.
(() => {
  let resting = [];
  const silent = (v) => v.muted || v.volume === 0 || v.mozHasAudio === false;
  // A page that insists on playing gets its way after a few tries: no tug-of-war.
  let tries = new WeakMap();
  const rest = (v) => {
    const n = tries.get(v) || 0;
    if (n > 2 || v.paused || v.ended || v.srcObject || !silent(v)) return;
    tries.set(v, n + 1); resting.push(new WeakRef(v)); v.pause();
  };
  const look = (root) => {
    for (const v of root.querySelectorAll("video")) rest(v);
    for (const el of root.querySelectorAll("*")) { const s = el.openOrClosedShadowRoot; if (s) look(s); }
  };
  document.addEventListener("visibilitychange", () => {
    if (document.hidden) { look(document); return; }
    const list = resting; resting = []; tries = new WeakMap();
    for (const w of list) { const v = w.deref(); if (v && v.isConnected && v.paused && !v.ended) v.play().catch(() => {}); }
  }, true);
  // One that starts by itself meanwhile (the next advert in a row of them).
  document.addEventListener("playing", (e) => { if (document.hidden && e.target && e.target.localName === "video") rest(e.target); }, true);
})();
