// MAIN-world MediaSource, Blob/fetch/XHR manifest sniffer, & EME DRM observer.
// Runs before page scripts at document_start when enabled; never blocks playback or bypasses DRM.
(() => {
  if (window.__arkMseInstalled) return;
  try {
    Object.defineProperty(window, "__arkMseInstalled", { value: true, configurable: false });
  } catch (_) { return; }

  const MAX_BYTES_TOTAL = 128 * 1024 * 1024;
  const MAX_MANIFEST_TEXT = 1024 * 1024;
  const tracks = new Map(); // id -> { id, mime, bytes, chunks: Uint8Array[], lastSig: string }
  const blobMap = new Map(); // id -> { id, mime, bytes, blob: Blob }
  const drmSystems = new Set();
  const emittedUrls = new Set();
  let seq = 1;
  let blobSeq = 1;
  let totalBytes = 0;
  let currentPathKey = location.pathname + location.search;

  const resetOnSpaNav = () => {
    const nextKey = location.pathname + location.search;
    if (nextKey === currentPathKey) return;
    currentPathKey = nextKey;
    tracks.clear();
    blobMap.clear();
    drmSystems.clear();
    emittedUrls.clear();
    totalBytes = 0;
  };
  try {
    const wrapHist = (fn) => function () {
      const r = fn.apply(this, arguments);
      resetOnSpaNav();
      return r;
    };
    if (history.pushState) history.pushState = wrapHist(history.pushState);
    if (history.replaceState) history.replaceState = wrapHist(history.replaceState);
    window.addEventListener("popstate", resetOnSpaNav, { passive: true });
  } catch (_) {}

  const notifyDrm = (ks) => {
    if (!ks) return;
    const s = String(ks).slice(0, 120);
    if (drmSystems.has(s)) return;
    drmSystems.add(s);
    try {
      window.dispatchEvent(new CustomEvent("__ark_drm", { detail: JSON.stringify({ keySystem: s }) }));
    } catch (_) {}
  };

  const emitDiscoveredManifest = (url, mime, inlineText) => {
    try {
      const txt = typeof inlineText === "string" ? inlineText : "";
      const head = txt.trimStart().slice(0, 32);
      const isHls = head.startsWith("#EXTM3U");
      const isDash = head.startsWith("<MPD") || head.startsWith("<?xml") && txt.slice(0, 400).includes("<MPD");
      if (!isHls && !isDash && !/\.(m3u8|mpd)(?:$|\?|#)/i.test(String(url || ""))) return;
      const key = (url || "") + "|" + txt.length;
      if (emittedUrls.has(key)) return;
      emittedUrls.add(key);
      if (emittedUrls.size > 64) emittedUrls.delete(emittedUrls.values().next().value);
      window.dispatchEvent(new CustomEvent("__ark_media_url", {
        detail: JSON.stringify({
          url: String(url || location.href),
          mime: isHls ? "application/vnd.apple.mpegurl" : isDash ? "application/dash+xml" : String(mime || ""),
          inlineText: txt.slice(0, MAX_MANIFEST_TEXT),
          referer: location.href,
        }),
      }));
    } catch (_) {}
  };

  // EME DRM observation: only record DRM when keys are actually attached to a media element,
  // avoiding false positives from players probing requestMediaKeySystemAccess() on clear streams.
  try {
    const keySystemByAccess = new WeakMap();
    const keySystemByKeys = new WeakMap();
    const nav = navigator;
    if (nav && typeof nav.requestMediaKeySystemAccess === "function") {
      const origReq = nav.requestMediaKeySystemAccess.bind(nav);
      nav.requestMediaKeySystemAccess = function (keySystem, supportedConfigs) {
        return origReq(keySystem, supportedConfigs).then((access) => {
          try {
            if (access) {
              keySystemByAccess.set(access, String(keySystem || ""));
              if (typeof access.createMediaKeys === "function" && !access.__arkWrappedCreateKeys) {
                const origCreate = access.createMediaKeys.bind(access);
                access.__arkWrappedCreateKeys = true;
                access.createMediaKeys = function () {
                  return origCreate().then((mk) => {
                    try {
                      if (mk) keySystemByKeys.set(mk, keySystemByAccess.get(access) || String(keySystem || ""));
                    } catch (_) {}
                    return mk;
                  });
                };
              }
            }
          } catch (_) {}
          return access;
        });
      };
    }
    const proto = window.HTMLMediaElement && window.HTMLMediaElement.prototype;
    if (proto && typeof proto.setMediaKeys === "function") {
      const origSet = proto.setMediaKeys;
      proto.setMediaKeys = function (mediaKeys) {
        if (mediaKeys) {
          const ks = keySystemByKeys.get(mediaKeys) || "eme";
          notifyDrm(ks);
        }
        return origSet.apply(this, arguments);
      };
    }
  } catch (_) {}

  // Passive fetch() manifest/playlist sniffer (reads only small text/manifest responses; never holds big video bodies)
  try {
    if (typeof window.fetch === "function") {
      const origFetch = window.fetch;
      window.fetch = function () {
        const p = origFetch.apply(this, arguments);
        try {
          p.then((res) => {
            if (!res || !res.ok || !res.clone) return;
            const ct = String((res.headers && res.headers.get("content-type")) || "").toLowerCase();
            const cl = parseInt((res.headers && res.headers.get("content-length")) || "-1", 10);
            const u = String(res.url || "");
            const maybePlaylist = /mpegurl|dash\+xml|xml|text|json|octet-stream|binary|^$/i.test(ct) || /\.(m3u8|mpd|txt|json)(?:$|\?)/i.test(u);
            if (!maybePlaylist || (cl > MAX_MANIFEST_TEXT)) return;
            const cloned = res.clone();
            if (cloned.body && cloned.body.getReader) {
              const reader = cloned.body.getReader();
              const dec = new TextDecoder();
              let acc = "";
              const pump = () => reader.read().then(({ done, value }) => {
                if (value) acc += dec.decode(value, { stream: !done });
                if (acc.length >= 32) {
                  const trimmed = acc.trimStart();
                  if (!trimmed.startsWith("#EXTM3U") && !trimmed.startsWith("<MPD") && !(trimmed.startsWith("<?xml") && trimmed.includes("<MPD"))) {
                    try { reader.cancel(); } catch (_) {}
                    return;
                  }
                }
                if (acc.length > MAX_MANIFEST_TEXT) {
                  try { reader.cancel(); } catch (_) {}
                  emitDiscoveredManifest(u, ct, acc);
                  return;
                }
                if (done) {
                  if (acc) emitDiscoveredManifest(u, ct, acc);
                  return;
                }
                return pump();
              }).catch(() => {});
              pump();
            }
          }).catch(() => {});
        } catch (_) {}
        return p;
      };
    }
  } catch (_) {}

  // Passive XMLHttpRequest manifest sniffer
  try {
    const XHR = window.XMLHttpRequest;
    if (XHR && XHR.prototype && typeof XHR.prototype.send === "function") {
      const origSend = XHR.prototype.send;
      XHR.prototype.send = function () {
        try {
          this.addEventListener("load", function () {
            try {
              if (this.status < 200 || this.status >= 400) return;
              if (this.responseType && this.responseType !== "" && this.responseType !== "text") return;
              const txt = typeof this.responseText === "string" ? this.responseText : "";
              if (!txt || txt.length > MAX_MANIFEST_TEXT) return;
              const ct = String(this.getResponseHeader("content-type") || "").toLowerCase();
              emitDiscoveredManifest(this.responseURL || "", ct, txt);
            } catch (_) {}
          }, { passive: true });
        } catch (_) {}
        return origSend.apply(this, arguments);
      };
    }
  } catch (_) {}

  // Decrypted in-memory blob: manifest sniffer + full video/audio Blob capture
  try {
    if (typeof URL.createObjectURL === "function") {
      const origCreate = URL.createObjectURL.bind(URL);
      URL.createObjectURL = function (obj) {
        const blobUrl = origCreate(obj);
        try {
          if (obj && typeof obj.size === "number") {
            const bt = String(obj.type || "").toLowerCase();
            if (obj.size > 16 && obj.size <= MAX_MANIFEST_TEXT && typeof obj.text === "function") {
              if (!bt || /mpegurl|dash|text|xml|json|octet/i.test(bt)) {
                obj.slice(0, 64).text().then((head) => {
                  const tr = head.trimStart();
                  if (tr.startsWith("#EXTM3U") || tr.startsWith("<MPD") || (tr.startsWith("<?xml") && tr.includes("<MPD"))) {
                    return obj.text().then((full) => emitDiscoveredManifest(location.href, bt, full));
                  }
                }).catch(() => {});
              }
            }
            if ((/^video\/|^audio\//i.test(bt) && obj.size >= 32768) || (obj.size >= 65536 && /mp4|webm|matroska|quicktime|mpeg/i.test(bt))) {
              if (totalBytes + obj.size <= MAX_BYTES_TOTAL && blobMap.size < 16) {
                const bid = "blob_" + (blobSeq++);
                blobMap.set(bid, { id: bid, mime: bt || "video/mp4", bytes: obj.size, blob: obj });
              }
            }
          }
        } catch (_) {}
        return blobUrl;
      };
    }
  } catch (_) {}

  const quickChunkSig = (u8) => {
    if (!u8 || !u8.byteLength) return "";
    const n = Math.min(24, u8.byteLength);
    let sig = String(u8.byteLength) + ":";
    for (let i = 0; i < n; i++) sig += u8[i].toString(16);
    return sig;
  };

  // MediaSource / SourceBuffer passive chunk recording (bounded 128 MB cap across tracks)
  try {
    const MS = window.MediaSource || window.ManagedMediaSource;
    if (MS && MS.prototype && typeof MS.prototype.addSourceBuffer === "function") {
      const origAdd = MS.prototype.addSourceBuffer;
      MS.prototype.addSourceBuffer = function (mime) {
        const sb = origAdd.apply(this, arguments);
        try {
          const trackId = "mse_" + (seq++);
          const rec = { id: trackId, mime: String(mime || "video/mp4"), bytes: 0, chunks: [], lastSig: "" };
          tracks.set(trackId, rec);
          const origAppend = sb.appendBuffer;
          if (typeof origAppend === "function") {
            sb.appendBuffer = function (data) {
              try {
                if (data && totalBytes < MAX_BYTES_TOTAL) {
                  let view = null;
                  if (data instanceof ArrayBuffer) view = new Uint8Array(data.slice(0));
                  else if (ArrayBuffer.isView(data) && data.buffer) {
                    view = new Uint8Array(data.buffer.slice(data.byteOffset, data.byteOffset + data.byteLength));
                  }
                  if (view && view.byteLength > 0 && totalBytes + view.byteLength <= MAX_BYTES_TOTAL) {
                    const sig = quickChunkSig(view);
                    const dupInit = rec.chunks.length > 0 && rec.lastSig === sig && view.byteLength < 65536;
                    if (!dupInit) {
                      rec.lastSig = sig;
                      rec.chunks.push(view);
                      rec.bytes += view.byteLength;
                      totalBytes += view.byteLength;
                    }
                  }
                }
              } catch (_) {}
              return origAppend.apply(this, arguments);
            };
          }
        } catch (_) {}
        return sb;
      };
    }
  } catch (_) {}

  const toBase64 = (u8) => {
    let bin = "";
    const step = 0x8000;
    for (let i = 0; i < u8.length; i += step) {
      bin += String.fromCharCode.apply(null, u8.subarray(i, i + step));
    }
    return btoa(bin);
  };

  const streamMergedBytes = (reqId, id, mime, merged) => {
    const SLICE = 192 * 1024;
    const total = Math.max(1, Math.ceil(merged.byteLength / SLICE));
    for (let i = 0; i < total; i++) {
      const part = merged.subarray(i * SLICE, Math.min(merged.byteLength, (i + 1) * SLICE));
      window.dispatchEvent(new CustomEvent("__ark_mse_dump", {
        detail: JSON.stringify({
          reqId: reqId || "",
          trackId: id,
          mime,
          index: i,
          total,
          done: i === total - 1,
          data: toBase64(part),
        }),
      }));
    }
  };

  window.addEventListener("__ark_mse_cmd", (ev) => {
    try {
      const cmd = typeof ev.detail === "string" ? JSON.parse(ev.detail) : (ev.detail || {});
      if (cmd.op === "summary") {
        const list = [];
        tracks.forEach((r) => {
          if (r.bytes > 0) list.push({ id: r.id, mime: r.mime, bytes: r.bytes });
        });
        const blobs = [];
        blobMap.forEach((b) => {
          if (b.bytes > 0) blobs.push({ id: b.id, mime: b.mime, bytes: b.bytes });
        });
        window.dispatchEvent(new CustomEvent("__ark_mse_res", {
          detail: JSON.stringify({ reqId: cmd.reqId || "", tracks: list, blobs, drm: [...drmSystems] }),
        }));
      } else if ((cmd.op === "dump" || cmd.op === "dumpBlob") && cmd.trackId) {
        const blobRec = blobMap.get(cmd.trackId);
        if (blobRec && blobRec.blob && typeof blobRec.blob.arrayBuffer === "function") {
          blobRec.blob.arrayBuffer().then((ab) => {
            const u8 = new Uint8Array(ab);
            if (!u8.byteLength) {
              window.dispatchEvent(new CustomEvent("__ark_mse_dump", {
                detail: JSON.stringify({ reqId: cmd.reqId || "", trackId: cmd.trackId, error: "empty" }),
              }));
              return;
            }
            streamMergedBytes(cmd.reqId, blobRec.id, blobRec.mime, u8);
          }).catch(() => {
            window.dispatchEvent(new CustomEvent("__ark_mse_dump", {
              detail: JSON.stringify({ reqId: cmd.reqId || "", trackId: cmd.trackId, error: "read_failed" }),
            }));
          });
          return;
        }
        const r = tracks.get(cmd.trackId);
        if (!r || !r.bytes) {
          window.dispatchEvent(new CustomEvent("__ark_mse_dump", {
            detail: JSON.stringify({ reqId: cmd.reqId || "", trackId: cmd.trackId, error: "empty" }),
          }));
          return;
        }
        const merged = new Uint8Array(r.bytes);
        let off = 0;
        for (const c of r.chunks) { merged.set(c, off); off += c.byteLength; }
        streamMergedBytes(cmd.reqId, r.id, r.mime, merged);
      }
    } catch (_) {}
  });
})();
