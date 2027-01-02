// Ark helper background page: the parts of the app's work that need extension APIs.
//  - "which sites have cookies?", used by fire mode to clear everything but fireproofed sites
//  - hidden elements: per-site CSS registered so it applies before a page draws its first frame
//  - customised sites: their script is registered so it runs before the page does
//  - the stylesheet for reading mode
(() => {
  let tries = 0;

  // ---------------------------------------------------------------- hidden elements
  //
  // The app sends the whole list ({ host: [selector, …] }) when it starts and whenever it changes. Each
  // site's selectors become a registered stylesheet matched on that site only, at document_start, as a user
  // sheet: WebExtension-native, so there is no script running per page and nothing ever flashes into view.
  let registered = [];
  let queue = Promise.resolve();
  const curtain = (rules) => {
    queue = queue.then(async () => {
      const old = registered; registered = [];
      for (const r of old) { try { await r.unregister(); } catch (e) {} }
      for (const host of Object.keys(rules || {})) {
        const list = (rules[host] || []).filter(s => typeof s === "string" && s && !/[{}]/.test(s));
        if (!list.length || !/^[a-z0-9.-]+$/i.test(host)) continue;
        // One rule per selector: a selector the engine rejects must not take the others down with it.
        // Something brought back from Customize site carries ark-show, so it returns without a reload.
        const code = list.map(s => ":is(" + s + "):not([ark-show]){display:none!important}").join("\n");
        try {
          registered.push(await browser.contentScripts.register({
            matches: ["*://" + host + "/*", "*://*." + host + "/*"],
            css: [{ code }], runAt: "document_start", cssOrigin: "user",
          }));
        } catch (e) {}
      }
    });
  };

  // ---------------------------------------------------------------- customised sites
  //
  // The app sends what each site should look like: { all } for the site's own documents and { some }, colours only,
  // for other sites' frames inside it. A site's data is registered for that site alone and handed over only after
  // the document itself says who it is: the address a tab is heading for isn't yet the page that is in it.
  const FILES = ["restyle-zen.js", "restyle-match.js", "restyle-page.js"];
  // Uses nothing a page could have replaced.
  const PUT = function (host, all, some) {
    const above = { proto: null, ...location.ancestorOrigins }; let top, k, i, name = "", inside = false;
    for (k in above) if (above[k]) top = above[k];
    const own = host === "*" || location.hostname === host || location.hostname === "www." + host;
    let data = null;
    if (top === undefined || host === "*") data = own ? all : null;
    else {
      for (i = 0; i < top.length && top[i] !== "/";) i++;
      for (i += 2; i < top.length && (inside || top[i] !== ":"); i++) {
        if (top[i] === "[") inside = true;
        if (top[i] === "]") inside = false;
        name += top[i];
      }
      if (name === host || name === "www." + host) data = own ? all : some;
    }
    Object.defineProperty(window, "__arkRestyle", { configurable: true, value: { data } });
  };
  // Runs beside the page, not in it: gives a frame its new data if the script is there, or says that it isn't.
  const SEND = function (host, all, some) {
    const up = location.ancestorOrigins, at = (o) => { try { return new URL(o).hostname.replace(/^www\./, ""); } catch (e) { return ""; } };
    const top = window === window.top ? location.hostname.replace(/^www\./, "") : up && up.length ? at(up[up.length - 1]) : "";
    if (host !== "*" && top !== host) return "no";
    const data = host === "*" || location.hostname.replace(/^www\./, "") === host ? all : some;
    const there = !document.dispatchEvent(new CustomEvent(data.word, { cancelable: true, detail: JSON.stringify({ op: "set", data }) }));
    return there || data.off ? "ok" : "missing";
  };
  const inject = async (target, d) => {
    await browser.scripting.executeScript({ target, world: "MAIN", injectImmediately: true, func: PUT, args: [d.host, d.all, d.some] });
    await browser.scripting.executeScript({ target, world: "MAIN", injectImmediately: true, files: FILES });
  };
  const live = async (tabId, d) => {
    const res = await browser.scripting.executeScript({ target: { tabId, allFrames: true }, injectImmediately: true, func: SEND, args: [d.host, d.all, d.some] });
    const frameIds = res.filter(r => r && r.result === "missing").map(r => r.frameId);
    if (frameIds.length) await inject({ tabId, frameIds }, d);
  };
  let sites = {}, word = null;
  const looks = new Map(); // host -> { key, reg }
  let styling = Promise.resolve();
  const restyle = (m) => {
    sites = m.sites || {}; word = m.word;
    styling = styling.then(async () => {
      const want = new Map(Object.entries(sites).map(([h, d]) => [h, { d: { ...d, host: h }, not: [] }]));
      if (m.every) want.set("*", { d: { ...m.every, host: "*" }, not: [...Object.keys(sites), ...(m.not || [])] });
      for (const [h, l] of looks) if (!want.has(h)) { looks.delete(h); try { await l.reg.unregister(); } catch (e) {} }
      for (const [h, w] of want) {
        const key = JSON.stringify(w), old = looks.get(h);
        if (old && old.key === key) continue;
        if (!/^(\*|[a-z0-9.-]+)$/i.test(h)) continue;
        const each = (x) => ["*://" + x + "/*", "*://www." + x + "/*"];
        try {
          const reg = await browser.contentScripts.register({
            matches: h === "*" ? ["<all_urls>"] : each(h),
            ...(h === "*" && w.not.length ? { excludeMatches: w.not.filter(x => /^[a-z0-9.-]+$/i.test(x)).flatMap(each) } : {}),
            js: [{ code: "(" + PUT + ")(" + [w.d.host, w.d.all, w.d.some].map(x => JSON.stringify(x)).join(",") + ")" }, ...FILES.map(f => ({ file: "/" + f }))],
            allFrames: true, matchAboutBlank: false, runAt: "document_start", world: "MAIN",
          });
          looks.set(h, { key, reg });
        } catch (e) { console.error("restyle " + h, e); }
        if (old) try { await old.reg.unregister(); } catch (e) {}
      }
    });
  };
  // Other sites' frames inside a customised page: its registration doesn't reach them.
  browser.webNavigation.onCommitted.addListener(async (d) => {
    if (!d.frameId || !/^https?:/.test(d.url) || !Object.keys(sites).length) return;
    try {
      const strip = (u) => new URL(u).hostname.replace(/^www\./, ""), host = strip((await browser.tabs.get(d.tabId)).url), s = sites[host];
      if (s && s.some && s.some.filter && strip(d.url) !== host) await inject({ tabId: d.tabId, frameIds: [d.frameId] }, { ...s, host });
    } catch (e) {}
  });
  browser.runtime.onMessage.addListener((m, sender) => {
    if (m && m.type === "restyle" && sender && sender.tab && m.all) live(sender.tab.id, m).catch(e => console.error("restyle", e));
    return undefined;
  });

  // ---------------------------------------------------------------- reading mode
  //
  // A user sheet wins over anything the page declares, important or not, so the article looks the same on
  // every site. Colours and text size arrive as custom properties on #ark-reader.
  const READER_CSS = `
#ark-reader, #ark-reader * { all: revert !important; box-sizing: border-box !important; }
#ark-reader { position: fixed !important; inset: 0 !important; z-index: 2147483646 !important; display: block !important;
  overflow-x: hidden !important; overflow-y: auto !important; overscroll-behavior: contain !important; margin: 0 !important; padding: 0 !important;
  background: var(--ark-bg) !important; color: var(--ark-fg) !important;
  font: 400 calc(19px * var(--ark-size, 1))/1.7 Georgia, "Noto Serif", "Times New Roman", serif !important;
  -moz-text-size-adjust: none !important; text-size-adjust: none !important; word-wrap: break-word !important; }
#ark-reader .ark-page { display: block !important; max-width: 680px !important; margin: 0 auto !important; padding: 76px 22px 120px !important; }
#ark-reader .ark-site { display: block !important; margin: 0 0 10px !important; color: var(--ark-accent) !important;
  font: 600 13px/1.4 system-ui, sans-serif !important; letter-spacing: .06em !important; text-transform: uppercase !important; }
#ark-reader .ark-title { display: block !important; margin: 0 0 28px !important; color: var(--ark-fg) !important;
  font: 700 calc(30px * var(--ark-size, 1))/1.2 system-ui, sans-serif !important; letter-spacing: -.01em !important; }
#ark-reader .ark-body { display: block !important; }
#ark-reader p, #ark-reader ul, #ark-reader ol, #ark-reader blockquote, #ark-reader pre, #ark-reader table { margin: 0 0 1.15em !important; }
#ark-reader ul, #ark-reader ol { padding-left: 1.4em !important; }
#ark-reader li { margin: 0 0 .4em !important; }
#ark-reader h1, #ark-reader h2, #ark-reader h3, #ark-reader h4, #ark-reader h5, #ark-reader h6 {
  margin: 1.6em 0 .6em !important; font-family: system-ui, sans-serif !important; font-weight: 700 !important; line-height: 1.25 !important; color: var(--ark-fg) !important; }
#ark-reader h1 { font-size: 1.5em !important; } #ark-reader h2 { font-size: 1.32em !important; }
#ark-reader h3 { font-size: 1.14em !important; } #ark-reader h4, #ark-reader h5, #ark-reader h6 { font-size: 1em !important; }
#ark-reader a { color: var(--ark-accent) !important; text-decoration: underline !important; text-underline-offset: 2px !important; }
#ark-reader img, #ark-reader picture { display: block !important; max-width: 100% !important; height: auto !important; margin: 0 auto !important; border-radius: 16px !important; }
#ark-reader figure { display: block !important; margin: 1.5em 0 !important; }
#ark-reader figcaption { display: block !important; margin: .6em 0 0 !important; text-align: center !important; opacity: .7 !important; font: 400 .78em/1.5 system-ui, sans-serif !important; }
#ark-reader blockquote { padding: 0 0 0 16px !important; border-left: 3px solid var(--ark-accent) !important; font-style: italic !important; }
#ark-reader code, #ark-reader pre { font: 400 .82em/1.55 ui-monospace, "Roboto Mono", monospace !important; }
#ark-reader pre { padding: 14px !important; overflow-x: auto !important; border-radius: 16px !important; background: color-mix(in srgb, var(--ark-fg) 9%, transparent) !important; }
#ark-reader table { display: block !important; overflow-x: auto !important; border-collapse: collapse !important; font-size: .85em !important; }
#ark-reader td, #ark-reader th { padding: 6px 10px !important; border: 1px solid color-mix(in srgb, var(--ark-fg) 22%, transparent) !important; }
#ark-reader hr { margin: 2em 0 !important; border: 0 !important; border-top: 1px solid color-mix(in srgb, var(--ark-fg) 22%, transparent) !important; }
#ark-reader .ark-bar { position: fixed !important; top: 12px !important; right: 12px !important; z-index: 2 !important; display: flex !important; gap: 6px !important; }
#ark-reader .ark-btn { display: flex !important; align-items: center !important; justify-content: center !important; width: 48px !important; height: 48px !important;
  border-radius: 24px !important; cursor: pointer !important; user-select: none !important; -moz-user-select: none !important;
  background: color-mix(in srgb, var(--ark-fg) 13%, var(--ark-bg)) !important; color: var(--ark-fg) !important; font: 600 15px/1 system-ui, sans-serif !important; }
`;
  browser.runtime.onMessage.addListener((m, sender) => {
    if (!m || m.type !== "readerCss" || !sender || !sender.tab) return undefined;
    return browser.tabs.insertCSS(sender.tab.id, { code: READER_CSS, cssOrigin: "user", runAt: "document_start" }).then(() => true);
  });

  // ---------------------------------------------------------------- fetches for "Browse for me"
  //
  // Search engines turn away requests that don't come from a real browser, so the app fetches search results
  // and the pages it reads through Gecko's own network stack instead. At most 1.5 MB of text per page.
  const fetchFor = async (port, m) => {
    const reply = (o) => { try { port.postMessage(Object.assign({ type: "fetched", id: m.id }, o)); } catch (e) {} };
    const ctl = new AbortController();
    const timer = setTimeout(() => ctl.abort(), m.timeout || 12000);
    try {
      const opts = { method: m.method || "GET", credentials: "omit", redirect: "follow", signal: ctl.signal, headers: {} };
      if (m.body != null) { opts.body = m.body; opts.headers["Content-Type"] = "application/x-www-form-urlencoded"; }
      const r = await fetch(m.url, opts);
      const type = r.headers.get("content-type") || "";
      if (type && !/html|text/i.test(type)) { reply({ status: r.status, url: r.url, error: "not a web page" }); return; }
      let text = await r.text();
      if (text.length > 1500000) text = text.slice(0, 1500000);
      reply({ status: r.status, url: r.url, text });
    } catch (e) {
      reply({ error: String((e && e.message) || e) });
    } finally { clearTimeout(timer); }
  };

  // ---------------------------------------------------------------- passive media sniffer & cookie export
  //
  // Watches network media responses (direct files, HLS/DASH manifests, subtitles, larger images) without blocking
  // or showing popups. Reports findings to the app's in-memory MediaRegistry and exports session cookies on demand
  // (never persistently stored) when the user explicitly requests a media grab.
  let bgPort = null;
  let snifferEnabled = true;
  let mseEnabled = true;
  let mseReg = null;
  let bgPlayEnabled = true;
  let bgPlayReg = null;
  let dataSaverActive = false;
  let dataSaverAllowHosts = new Set();
  let dataSaverPrivateAllowHosts = new Set();
  const tabMetaCache = new Map(); // tabId -> { url, incognito, ts }
  const reqReferers = new Map();  // requestId -> { referer, origin }
  const recentSent = new Map();   // "tabId|url" -> ts

  const syncMseScript = async () => {
    const want = snifferEnabled && mseEnabled;
    if (want && !mseReg) {
      try {
        mseReg = await browser.contentScripts.register({
          matches: ["<all_urls>"],
          js: [{ file: "/mse_hook.js" }],
          allFrames: true,
          matchAboutBlank: false,
          runAt: "document_start",
          world: "MAIN",
        });
      } catch (e) {}
    } else if (!want && mseReg) {
      try { await mseReg.unregister(); } catch (e) {}
      mseReg = null;
    }
  };

  const SET_BGPLAY = function (enabled) {
    window.__arkBgPlayInitial = enabled;
    if (!window.__arkBgPlayInstalled) return enabled ? "missing" : "ok";
    try { window.dispatchEvent(new CustomEvent("ark-bgplay-config", { detail: { enabled } })); } catch (e) {}
    return "ok";
  };

  const syncBgPlayScript = async (broadcast) => {
    if (bgPlayEnabled && !bgPlayReg) {
      try {
        bgPlayReg = await browser.contentScripts.register({
          matches: ["<all_urls>"],
          js: [{ file: "/bgplay.js" }],
          allFrames: true,
          matchAboutBlank: false,
          runAt: "document_start",
          world: "MAIN",
        });
      } catch (e) {}
    } else if (!bgPlayEnabled && bgPlayReg) {
      try { await bgPlayReg.unregister(); } catch (e) {}
      bgPlayReg = null;
    }
    if (!broadcast || !browser.tabs || !browser.scripting) return;
    try {
      const tabs = await browser.tabs.query({});
      for (const t of tabs) {
        if (!t || t.id == null || !/^https?:/.test(t.url || "")) continue;
        try {
          const res = await browser.scripting.executeScript({
            target: { tabId: t.id, allFrames: true },
            world: "MAIN",
            injectImmediately: true,
            func: SET_BGPLAY,
            args: [bgPlayEnabled],
          });
          if (bgPlayEnabled) {
            const missingFrames = (res || []).filter(r => r && r.result === "missing").map(r => r.frameId);
            if (missingFrames.length) {
              await browser.scripting.executeScript({
                target: { tabId: t.id, frameIds: missingFrames },
                world: "MAIN",
                injectImmediately: true,
                files: ["/bgplay.js"],
              });
            }
          }
        } catch (e) {}
      }
    } catch (e) {}
  };

  const getTabInfo = async (tabId) => {
    if (tabId == null || tabId < 0) return null;
    const now = Date.now();
    const cached = tabMetaCache.get(tabId);
    if (cached && now - cached.ts < 400) return cached;
    try {
      const t = await browser.tabs.get(tabId);
      const info = { url: t && t.url ? t.url : "", incognito: !!(t && t.incognito), ts: now };
      tabMetaCache.set(tabId, info);
      if (tabMetaCache.size > 64) {
        const first = tabMetaCache.keys().next().value;
        tabMetaCache.delete(first);
      }
      return info;
    } catch (e) { return cached || null; }
  };

  const MEDIA_EXT_RE = /\.(mp4|m4v|webm|mkv|mov|avi|flv|ts|m4s|m3u8|mpd|mp3|m4a|aac|ogg|opus|flac|wav|vtt|srt|ttml)(?:$|\?|#)/i;
  const STREAM_HINT_RE = /(m3u8|mpd|videoplayback|mime=video|mime=audio|\/hls\/|\/dash\/|playlist\.|master\.json)/i;
  const IMG_EXT_RE = /\.(jpe?g|png|webp|gif|avif)(?:$|\?|#)/i;
  const SKIP_NOISE_RE = /favicon|sprite|spacer|1x1|pixel|analytics|beacon|\.js(?:$|\?)|\.css(?:$|\?)|\.woff2?(?:$|\?)/i;

  const parseDispositionFilename = (raw) => {
    if (!raw) return "";
    const star = /filename\*\s*=\s*(?:UTF-8''|utf-8'')([^;\r\n]+)/i.exec(raw);
    if (star && star[1]) {
      try { return decodeURIComponent(star[1].trim().replace(/^["']|["']$/g, "")); } catch (_) {}
    }
    const plain = /filename\s*=\s*("?)([^";\r\n]+)\1/i.exec(raw);
    return plain && plain[2] ? plain[2].trim() : "";
  };

  const classifyResponse = (details) => {
    const url = details.url || "";
    if (!/^https?:/i.test(url) || SKIP_NOISE_RE.test(url)) return null;
    let mime = "", size = -1, fullRangeSize = -1, dispositionName = "", acceptRanges = false;
    for (const h of (details.responseHeaders || [])) {
      const n = (h.name || "").toLowerCase();
      if (n === "content-type" && h.value) mime = String(h.value).split(";")[0].trim().toLowerCase();
      else if (n === "content-length" && h.value) size = parseInt(h.value, 10) || -1;
      else if (n === "content-range" && h.value) {
        const m = /\/(\d+)\s*$/.exec(String(h.value));
        if (m) fullRangeSize = parseInt(m[1], 10) || -1;
      } else if (n === "content-disposition" && h.value) {
        dispositionName = parseDispositionFilename(String(h.value));
      } else if (n === "accept-ranges" && h.value) {
        if (/bytes/i.test(String(h.value))) acceptRanges = true;
      }
    }
    const effectiveSize = fullRangeSize > 0 ? fullRangeSize : size;
    const isManifest = (MEDIA_EXT_RE.test(url) && /\.(m3u8|mpd)(?:$|\?|#)/i.test(url)) ||
      (dispositionName && /\.(m3u8|mpd)$/i.test(dispositionName)) ||
      /mpegurl|dash\+xml/i.test(mime);
    const isSub = /\.(vtt|srt|ttml)(?:$|\?|#)/i.test(url) ||
      (dispositionName && /\.(vtt|srt|ttml)$/i.test(dispositionName)) ||
      /text\/vtt|subrip/i.test(mime);
    const isOctetHint = /octet-stream|binary/i.test(mime) && (
      MEDIA_EXT_RE.test(url) ||
      STREAM_HINT_RE.test(url) ||
      (dispositionName && MEDIA_EXT_RE.test(dispositionName)) ||
      (acceptRanges && effectiveSize >= 262144)
    );
    const isAv = details.type === "media" || /^video\/|^audio\//i.test(mime) || MEDIA_EXT_RE.test(url) ||
      (dispositionName && MEDIA_EXT_RE.test(dispositionName)) || STREAM_HINT_RE.test(url) || isOctetHint;
    const isImg = (details.type === "image" || /^image\//i.test(mime) || IMG_EXT_RE.test(url)) &&
      !/svg/i.test(mime) && (effectiveSize < 0 || effectiveSize >= 14336);
    if (!isManifest && !isSub && !isAv && !isImg) return null;
    return { mime, size: effectiveSize, dispositionName, acceptRanges: acceptRanges || fullRangeSize > 0 };
  };

  const hostOfUrl = (u) => {
    try { return new URL(String(u || "")).hostname.toLowerCase().replace(/^www\./, "").replace(/\.$/, ""); } catch (_) { return ""; }
  };

  try {
    if (browser.webRequest && browser.webRequest.onBeforeRequest) {
      browser.webRequest.onBeforeRequest.addListener((d) => {
        if (!dataSaverActive || d.tabId < 0) return {};
        const url = String(d.url || "");
        if (!/^https?:/i.test(url)) return {};
        const docHost = hostOfUrl(d.documentUrl || d.originUrl || "");
        const cachedTab = tabMetaCache.get(d.tabId);
        const tabHost = cachedTab ? hostOfUrl(cachedTab.url) : "";
        const isIncognito = cachedTab ? !!cachedTab.incognito : !!d.incognito;
        const allowSet = isIncognito ? dataSaverPrivateAllowHosts : dataSaverAllowHosts;
        if ((docHost && allowSet.has(docHost)) || (tabHost && allowSet.has(tabHost))) {
          return {};
        }
        return { cancel: true };
      }, { urls: ["<all_urls>"], types: ["image", "imageset"] }, ["blocking"]);
    }
    if (browser.webRequest && browser.webRequest.onBeforeSendHeaders) {
      browser.webRequest.onBeforeSendHeaders.addListener((d) => {
        if (!snifferEnabled || d.tabId < 0) return;
        let referer = "", origin = "";
        for (const h of (d.requestHeaders || [])) {
          const n = (h.name || "").toLowerCase();
          if (n === "referer" && h.value) referer = h.value;
          else if (n === "origin" && h.value) origin = h.value;
        }
        if (referer || origin) {
          reqReferers.set(d.requestId, { referer, origin });
          if (reqReferers.size > 200) reqReferers.delete(reqReferers.keys().next().value);
        }
      }, { urls: ["<all_urls>"], types: ["media", "xmlhttprequest", "other", "image", "sub_frame", "object"] }, ["requestHeaders"]);
    }
    if (browser.webRequest && browser.webRequest.onHeadersReceived) {
      browser.webRequest.onHeadersReceived.addListener(async (d) => {
        if (!snifferEnabled || !bgPort || d.tabId < 0) return;
        if (d.statusCode && (d.statusCode < 200 || d.statusCode >= 400)) return;
        const hit = classifyResponse(d);
        if (!hit) { reqReferers.delete(d.requestId); return; }
        const dedupeKey = d.tabId + "|" + d.url;
        const now = Date.now();
        const prev = recentSent.get(dedupeKey);
        if (prev && now - prev < 15000) { reqReferers.delete(d.requestId); return; }
        recentSent.set(dedupeKey, now);
        if (recentSent.size > 256) recentSent.delete(recentSent.keys().next().value);
        const tab = await getTabInfo(d.tabId);
        const reqHdr = reqReferers.get(d.requestId) || {};
        const referer = reqHdr.referer || d.originUrl || d.documentUrl || (tab && tab.url) || "";
        let origin = reqHdr.origin || "";
        if (!origin && referer) {
          try { origin = new URL(referer).origin; } catch (_) {}
        }
        reqReferers.delete(d.requestId);
        if (!bgPort || !tab || !/^https?:/i.test(tab.url || "")) return;
        try {
          bgPort.postMessage({
            type: "webMedia",
            tabUrl: tab.url,
            incognito: tab.incognito,
            url: d.url,
            mime: hit.mime,
            size: hit.size,
            referer,
            origin,
            reqType: d.type || "",
            dispositionName: hit.dispositionName || "",
            acceptRanges: !!hit.acceptRanges,
          });
        } catch (e) {}
      }, { urls: ["<all_urls>"], types: ["media", "xmlhttprequest", "other", "image", "sub_frame", "object"] }, ["responseHeaders"]);
    }
    if (browser.tabs && browser.tabs.onUpdated) {
      browser.tabs.onUpdated.addListener((tabId, changeInfo, tab) => {
        if (changeInfo.url || tab) {
          tabMetaCache.set(tabId, { url: (changeInfo.url || (tab && tab.url) || ""), incognito: !!(tab && tab.incognito), ts: Date.now() });
          if (changeInfo.url) {
            const prefix = tabId + "|";
            for (const k of recentSent.keys()) {
              if (k.startsWith(prefix)) recentSent.delete(k);
            }
          }
        }
      });
    }
    if (browser.tabs && browser.tabs.onRemoved) {
      browser.tabs.onRemoved.addListener((tabId) => {
        tabMetaCache.delete(tabId);
        const prefix = tabId + "|";
        for (const k of recentSent.keys()) {
          if (k.startsWith(prefix)) recentSent.delete(k);
        }
      });
    }
  } catch (e) {}

  const exportCookiesFor = async (port, m) => {
    const reqId = m.reqId || "";
    const targetUrl = m.url || "";
    const priv = !!m.incognito;
    const lines = ["# Netscape HTTP Cookie File"];
    const pairs = [];
    try {
      const targetHost = new URL(targetUrl).hostname.replace(/^www\./, "");
      const baseParts = targetHost.split(".");
      const rootHost = baseParts.length > 2 ? baseParts.slice(-2).join(".") : targetHost;
      const storeId = priv ? "firefox-private" : "firefox-default";
      let list = [];
      try { list = await browser.cookies.getAll({ url: targetUrl, storeId }); } catch (_) {}
      if (!list || !list.length) {
        const all = await browser.cookies.getAll({ firstPartyDomain: null, partitionKey: {} });
        list = (all || []).filter(c => {
          const isPrivStore = String(c.storeId || "").includes("private");
          if (priv !== isPrivStore) return false;
          const cd = String(c.domain || "").replace(/^\./, "").toLowerCase();
          return targetHost === cd || targetHost.endsWith("." + cd) || cd === rootHost || cd.endsWith("." + rootHost);
        });
      }
      const seen = new Set();
      for (const c of list) {
        const dom = String(c.domain || targetHost);
        const k = dom + "|" + (c.path || "/") + "|" + c.name;
        if (seen.has(k)) continue;
        seen.add(k);
        const includeSub = dom.startsWith(".") ? "TRUE" : "FALSE";
        const secure = c.secure ? "TRUE" : "FALSE";
        const exp = c.expirationDate ? Math.floor(c.expirationDate) : 0;
        lines.push(`${dom}\t${includeSub}\t${c.path || "/"}\t${secure}\t${exp}\t${c.name}\t${c.value}`);
        pairs.push(`${c.name}=${c.value}`);
      }
    } catch (e) {}
    try {
      port.postMessage({
        type: "cookiesExported",
        reqId,
        netscape: lines.join("\n") + "\n",
        header: pairs.join("; "),
      });
    } catch (e) {}
  };

  const fetchImageFor = async (port, m) => {
    const reqId = m.reqId || "";
    const reply = (o) => { try { port.postMessage(Object.assign({ type: "imageFetched", reqId }, o)); } catch (e) {} };
    const targetUrl = String(m.url || "");
    if (!/^https?:/i.test(targetUrl)) { reply({ error: "unsupported url" }); return; }
    const ctl = new AbortController();
    const timer = setTimeout(() => ctl.abort(), m.timeout || 8000);
    try {
      const opts = { method: "GET", credentials: "include", redirect: "follow", signal: ctl.signal };
      if (m.referer && /^https?:/i.test(String(m.referer))) opts.referrer = String(m.referer);
      const r = await fetch(targetUrl, opts);
      if (!r.ok) { reply({ error: "HTTP " + r.status }); return; }
      const mime = (r.headers.get("content-type") || "").split(";")[0].trim().toLowerCase();
      if (mime && !/^image\//i.test(mime)) { reply({ error: "not an image" }); return; }
      const buf = await r.arrayBuffer();
      const maxBytes = 8 * 1024 * 1024;
      if (!buf.byteLength || buf.byteLength > maxBytes) { reply({ error: "size out of range" }); return; }
      const bytes = new Uint8Array(buf);
      let bin = "";
      const chunk = 0x8000;
      for (let i = 0; i < bytes.length; i += chunk) {
        bin += String.fromCharCode.apply(null, bytes.subarray(i, Math.min(i + chunk, bytes.length)));
      }
      reply({ mime: mime || "image/jpeg", data: btoa(bin) });
    } catch (e) {
      reply({ error: String((e && e.message) || e) });
    } finally { clearTimeout(timer); }
  };

  // ---------------------------------------------------------------- the app's port

  const connect = () => {
    let port;
    try { port = browser.runtime.connectNative("arkbg"); } catch (e) { retry(); return; }
    bgPort = port;
    syncMseScript();
    syncBgPlayScript(false);
    port.onMessage.addListener(async (m) => {
      if (!m) return;
      if (m.type === "curtain") { curtain(m.rules); return; }
      if (m.type === "restyle") { restyle(m); return; }
      if (m.type === "fetch") { fetchFor(port, m); return; }
      if (m.type === "mediaConfig") {
        snifferEnabled = m.sniffer !== false;
        mseEnabled = m.mse !== false;
        const nextBgPlay = m.backgroundPlay !== false;
        const bgChanged = nextBgPlay !== bgPlayEnabled;
        bgPlayEnabled = nextBgPlay;
        syncMseScript();
        syncBgPlayScript(bgChanged);
        return;
      }
      if (m.type === "dataSaver") {
        dataSaverActive = !!m.active;
        const arr = Array.isArray(m.allowedHosts) ? m.allowedHosts : [];
        const privArr = Array.isArray(m.privateAllowedHosts) ? m.privateAllowedHosts : [];
        dataSaverAllowHosts = new Set(arr.map(h => String(h || "").toLowerCase().replace(/^www\./, "").replace(/\.$/, "")).filter(Boolean));
        dataSaverPrivateAllowHosts = new Set(privArr.map(h => String(h || "").toLowerCase().replace(/^www\./, "").replace(/\.$/, "")).filter(Boolean));
        return;
      }
      if (m.type === "exportCookies") { exportCookiesFor(port, m); return; }
      if (m.type === "fetchImage") { fetchImageFor(port, m); return; }
      if (m.type !== "cookieSites") return;
      const sites = new Set();
      const add = (d) => { if (d) sites.add(String(d).replace(/^\./, "").replace(/^https?:\/\//, "").replace(/[:/].*$/, "")); };
      try {
        const all = await browser.cookies.getAll({ firstPartyDomain: null, partitionKey: {} });
        for (const c of all) {
          add(c.domain);
          if (c.firstPartyDomain) add(c.firstPartyDomain);
          if (c.partitionKey && c.partitionKey.topLevelSite) add(c.partitionKey.topLevelSite);
        }
      } catch (e) {}
      port.postMessage({ type: "cookieSites", sites: [...sites] });
    });
    port.onDisconnect.addListener(() => { if (bgPort === port) bgPort = null; retry(); });
  };
  // The app registers its side of the port a moment after the extension starts, so keep trying.
  const retry = () => { if (++tries < 60) setTimeout(connect, 1000); };
  syncMseScript();
  syncBgPlayScript(false);
  connect();
})();
