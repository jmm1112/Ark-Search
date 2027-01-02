(() => {
  if (window.top !== window) return;
  let port;
  try { port = browser.runtime.connectNative("ark"); } catch (e) { return; }

  // ---------------------------------------------------------------- theme colour and icon
  //
  // This runs on every page, so it stays off the path to the first paint: the <meta name="theme-color"> tag
  // is read straight away (no layout needed), and the fallback (the page's own background colour, which
  // needs computed style) only once the first frame is out and that style already exists. It used to force
  // a style flush on every page the moment its HTML had been parsed.

  // Turns a named or otherwise exotic CSS colour into rgb(); hex and rgb() go to the app as they are. Done through
  // a detached canvas: no element is added to the page, so its own observers never see one and no style
  // recalculation is forced.
  let cx;
  const norm = (c) => {
    if (!c) return "";
    try {
      cx = cx || document.createElement("canvas").getContext("2d");
      cx.fillStyle = "#010203";
      cx.fillStyle = c;
      const v = String(cx.fillStyle);
      if (v === "#010203" && !/^#?010203$/i.test(c.trim())) return "";
      const m = /^#([0-9a-f]{2})([0-9a-f]{2})([0-9a-f]{2})$/i.exec(v);
      return m ? `rgb(${parseInt(m[1], 16)}, ${parseInt(m[2], 16)}, ${parseInt(m[3], 16)})` : v;
    } catch (e) { return ""; }
  };

  const themeTag = () => {
    const m = document.querySelector('meta[name="theme-color"]:not([media])') ||
      [...document.querySelectorAll('meta[name="theme-color"][media]')].find(x => matchMedia(x.media).matches);
    return m && m.content ? m.content.trim() : "";
  };

  const background = () => {
    if (!document.body) return "";
    const bg = getComputedStyle(document.body).backgroundColor;
    if (bg && !bg.startsWith("rgba(0, 0, 0, 0)") && bg !== "transparent") return bg;
    const hb = getComputedStyle(document.documentElement).backgroundColor;
    return hb && !hb.startsWith("rgba(0, 0, 0, 0)") ? hb : "";
  };

  const iconUrl = () => {
    const links = [...document.querySelectorAll('link[rel~="icon"], link[rel="apple-touch-icon"], link[rel="apple-touch-icon-precomposed"]')];
    const best = links.sort((a, b) => {
      const s = (l) => { const z = (l.sizes && l.sizes.value || "").split("x")[0]; return parseInt(z) || (l.rel.includes("apple") ? 180 : 16); };
      return s(b) - s(a);
    })[0];
    return best && best.href && !best.href.endsWith(".svg") ? best.href : "";
  };

  let sent = null;
  const meta = (painted) => {
    let theme = themeTag();
    if (theme && !/^(#|rgb)/i.test(theme)) theme = norm(theme);
    if (!theme) {
      // Without a tag the colour comes from the page itself, which is only worth asking once it has drawn.
      if (!painted) return;
      theme = background();
    }
    const icon = iconUrl();
    const sig = theme + "|" + icon;
    if (sig === sent) return;
    sent = sig;
    port.postMessage({ type: "meta", theme, icon, url: location.href });
  };
  let metaTimer = 0;
  const metaSoon = (ms) => { clearTimeout(metaTimer); metaTimer = setTimeout(() => meta(true), ms); };

  // ---------------------------------------------------------------- article text (summaries, reading mode)

  // Readability-lite: find the element holding the most real paragraph text without forcing layout reflows.
  const JUNK = "script,style,noscript,nav,footer,header,aside,form,svg,iframe,button,dialog,[role=navigation],[role=banner],[role=contentinfo],[role=complementary],[aria-hidden=true],.comments,#comments,.related,.share,.newsletter,.cookie,.advert,.ad";
  const linkDensity = (el) => {
    const len = (el.textContent || "").length || 1;
    let l = 0; el.querySelectorAll("a").forEach(a => l += (a.textContent || "").length);
    return l / len;
  };
  const pickRoot = () => {
    const explicit = document.querySelector("article [itemprop=articleBody], [itemprop=articleBody], article, main, [role=main]");
    const scores = new Map();
    const ps = document.querySelectorAll("p");
    let scanned = 0;
    for (let i = 0; i < ps.length && scanned < 240; i++) {
      const p = ps[i];
      const t = (p.textContent || "").trim();
      if (t.length < 60 || p.closest(JUNK) || linkDensity(p) > 0.5) continue;
      scanned++;
      const add = (el, w) => { if (el) scores.set(el, (scores.get(el) || 0) + t.length * w); };
      add(p.parentElement, 1); add(p.parentElement && p.parentElement.parentElement, 0.5);
    }
    let best = null, bestScore = 0;
    scores.forEach((v, el) => { if (v > bestScore) { best = el; bestScore = v; } });
    if (explicit && (!best || explicit.contains(best) || (explicit.textContent || "").length < 20000)) {
      const inside = best && explicit.contains(best);
      return inside || !best ? explicit : best;
    }
    return best || explicit || document.body;
  };

  const absImgUrl = (raw) => {
    if (!raw) return "";
    const s = String(raw).trim();
    if (!s || /^data:|^blob:|^javascript:/i.test(s)) return "";
    try {
      const u = new URL(s, location.href);
      if (u.protocol !== "https:") return "";
      if (/\.svg(\?|$)/i.test(u.pathname)) return "";
      return u.href;
    } catch (e) { return ""; }
  };

  const canonicalImgKey = (url) => {
    try {
      const u = new URL(url);
      return u.hostname.toLowerCase() + u.pathname.replace(/\/+$/, "").toLowerCase();
    } catch (e) { return url.toLowerCase(); }
  };

  const readJsonLd = () => {
    let image = "", author = "", publishedDate = "";
    const pickImg = (val) => {
      if (!val) return "";
      if (typeof val === "string") return absImgUrl(val);
      if (Array.isArray(val)) { for (const x of val) { const u = pickImg(x); if (u) return u; } return ""; }
      if (typeof val === "object") return absImgUrl(val.url || val.contentUrl || "");
      return "";
    };
    const pickAuthor = (val) => {
      if (!val) return "";
      if (typeof val === "string") return val.trim();
      if (Array.isArray(val)) { for (const x of val) { const a = pickAuthor(x); if (a) return a; } return ""; }
      if (typeof val === "object" && val.name) return String(val.name).trim();
      return "";
    };
    const visit = (node) => {
      if (!node || typeof node !== "object") return;
      if (Array.isArray(node)) { node.forEach(visit); return; }
      if (!image && node.image) image = pickImg(node.image);
      if (!author && node.author) author = pickAuthor(node.author);
      if (!publishedDate && (node.datePublished || node.dateCreated)) publishedDate = String(node.datePublished || node.dateCreated).trim();
      if (node["@graph"]) visit(node["@graph"]);
    };
    document.querySelectorAll('script[type="application/ld+json"]').forEach(sc => {
      try { visit(JSON.parse(sc.textContent || "")); } catch (e) {}
    });
    return { image, author, publishedDate };
  };

  const extractImages = (root, ldImage) => {
    const metaContent = (sel) => {
      const el = document.querySelector(sel);
      return el ? (el.getAttribute("content") || el.getAttribute("href") || "").trim() : "";
    };
    let hero =
      absImgUrl(metaContent('meta[property="og:image:secure_url"]')) ||
      absImgUrl(metaContent('meta[property="og:image"]')) ||
      absImgUrl(metaContent('meta[name="twitter:image"]')) ||
      absImgUrl(metaContent('meta[name="twitter:image:src"]')) ||
      absImgUrl(metaContent('link[rel="image_src"]')) ||
      ldImage || "";

    const seen = new Set();
    if (hero) seen.add(canonicalImgKey(hero));
    const gallery = [];
    const badHint = /logo|icon|avatar|profile|badge|emoji|spinner|pixel|tracker|spacer|sprite|ads?[/_-]|favicon|author|placeholder|1x1/i;

    const candidates = root ? root.querySelectorAll("img") : [];
    const maxScan = Math.min(candidates.length, 64);
    for (let i = 0; i < maxScan; i++) {
      if (gallery.length >= 8 && hero) break;
      const img = candidates[i];
      if (img.closest(JUNK)) continue;
      const rawSrc = img.currentSrc || img.getAttribute("src") || img.getAttribute("data-src") || img.getAttribute("data-lazy-src") || img.getAttribute("data-original") || "";
      const url = absImgUrl(rawSrc);
      if (!url) continue;
      const key = canonicalImgKey(url);
      if (seen.has(key)) continue;
      const hint = (img.className || "") + " " + (img.id || "") + " " + url;
      if (badHint.test(hint)) continue;
      const wAttr = parseInt(img.getAttribute("width") || "0", 10) || 0;
      const hAttr = parseInt(img.getAttribute("height") || "0", 10) || 0;
      const w = img.naturalWidth || wAttr || 0;
      const h = img.naturalHeight || hAttr || 0;
      if ((w > 0 && w < 180) || (h > 0 && h < 110)) continue;
      if (w > 0 && h > 0 && (w / h > 4.5 || h / w > 3.0)) continue;
      const alt = (img.getAttribute("alt") || img.closest("figure")?.querySelector("figcaption")?.textContent || "").replace(/\s+/g, " ").trim().slice(0, 140);
      seen.add(key);
      if (!hero && (w >= 260 || w === 0)) {
        hero = url;
      } else if (gallery.length < 8) {
        gallery.push({ url, alt });
      }
    }
    return { hero, gallery };
  };

  const extract = (m) => {
    const root = pickRoot();
    const clone = root.cloneNode(true);
    clone.querySelectorAll(JUNK).forEach(n => n.remove());
    const parts = [];
    let totalLen = 0;
    const MAX_LEN = 140000;
    const h1 = document.querySelector("h1");
    if (h1 && !root.contains(h1)) {
      const h1t = (h1.textContent || "").replace(/\s+/g, " ").trim();
      if (h1t) { parts.push(h1t); totalLen += h1t.length; }
    }
    const nodes = clone.querySelectorAll("h1,h2,h3,h4,p,li,blockquote,pre,figcaption,td");
    for (let i = 0; i < nodes.length && totalLen < MAX_LEN; i++) {
      const n = nodes[i];
      if (n.tagName === "LI" && (n.querySelector("p") || linkDensity(n) > 0.6)) continue;
      const raw = n.textContent || "";
      if (n.tagName === "TD" && raw.length < 30) continue;
      const t = raw.replace(/\s+/g, " ").trim();
      if (t.length > 1) {
        parts.push(t);
        totalLen += t.length + 1;
      }
    }
    let text = parts.join("\n");
    if (text.length < 400) text = (root.innerText || document.body.innerText || "").slice(0, MAX_LEN);
    const headings = [...root.querySelectorAll("h1,h2,h3")].map(h => (h.textContent || "").replace(/\s+/g, " ").trim()).filter(Boolean).slice(0, 16);
    const ld = readJsonLd();
    const imgs = extractImages(root, ld.image);
    const metaVal = (sel) => (document.querySelector(sel)?.getAttribute("content") || "").trim();
    const author = (
      metaVal('meta[name="author"]') ||
      metaVal('meta[property="article:author"]') ||
      ld.author ||
      (document.querySelector('[rel="author"], [itemprop="author"]')?.textContent || "").replace(/\s+/g, " ").trim()
    ).slice(0, 80);
    const rawDate = (
      metaVal('meta[property="article:published_time"]') ||
      metaVal('meta[name="publishdate"]') ||
      metaVal('meta[name="date"]') ||
      ld.publishedDate ||
      document.querySelector("article time[datetime], time[datetime]")?.getAttribute("datetime") ||
      ""
    ).trim();
    const publishedDate = rawDate ? rawDate.slice(0, 10) : "";
    const siteName = (metaVal('meta[property="og:site_name"]') || metaVal('meta[name="application-name"]') || "").slice(0, 60);
    port.postMessage({
      type: "text",
      reqId: (m && m.reqId) || "",
      text: text.slice(0, MAX_LEN),
      headings,
      links: document.links.length,
      lang: document.documentElement.lang || "",
      heroImage: imgs.hero,
      images: imgs.gallery,
      author,
      publishedDate,
      siteName,
    });
  };

  // "Browse for me": the organic results on a search engine's page (loaded in a hidden tab), as
  // [{ u, t }]. Result titles are links to other sites with a heading inside or around them; the engine's own
  // links, ads and repeats of a site are left out. An empty list means the page isn't the results yet (a
  // "checking your browser" page that moves on by itself), so the app waits for the next page.
  const serp = () => {
    const own = location.hostname.replace(/^www\./, "").split(".").slice(-2).join(".");
    const seen = new Set();
    const out = [];
    for (const a of document.querySelectorAll("a[href]")) {
      if (out.length >= 20) break;
      let u;
      try { u = new URL(a.href, location.href); } catch (e) { continue; }
      if (!/^https?:$/.test(u.protocol)) continue;
      const host = u.hostname.replace(/^www\./, "");
      if (!host || host.endsWith(own) || seen.has(host)) continue;
      if (a.closest("[class*=ad-],[class*=ads],[data-testid*=ad],[aria-label*=Ad i],nav,header,footer")) continue;
      const h = a.querySelector("h2,h3") || a.closest("h2,h3");
      const titled = h || /result-title|result__a|result-link/.test(a.className || "") || a.getAttribute("data-testid") === "result-title-a";
      if (!titled) continue;
      const t = ((h || a).innerText || "").replace(/\s+/g, " ").trim();
      if (t.length < 4) continue;
      seen.add(host);
      out.push({ u: u.href, t });
    }
    port.postMessage({ type: "serp", links: out });
  };

  // Elements Ark draws over the page start from a clean slate, so the page's own CSS can't restyle them.
  const make = (tag, styles, text) => {
    const el = document.createElement(tag);
    el.style.setProperty("all", "initial", "important");
    for (const k in styles) el.style.setProperty(k, styles[k], "important");
    if (text) el.textContent = text;
    return el;
  };
  const TOP = "2147483646";

  // ---------------------------------------------------------------- reading mode
  //
  // The article alone, over the page: a copy of the element that holds the text, with scripts, styles,
  // navigation and every attribute but links and pictures removed. Its stylesheet is put in by the helper's
  // background page as a user sheet, which beats the page's CSS and isn't subject to its content policy;
  // the inline styles below are the fallback if that ever fails.

  let reader = null;
  let readerCss = false;

  const closeReader = () => {
    if (!reader) return;
    if (ended === reader.el) setEnd(null);
    reader.el.remove();
    document.documentElement.style.overflow = reader.overflow;
    reader = null;
    port.postMessage({ type: "reader", on: false });
  };

  const openReader = (m) => {
    const L = (m && m.labels) || {};  // the buttons' names in Ark's language
    const root = pickRoot();
    const clone = root.cloneNode(true);
    clone.querySelectorAll(JUNK + ",link,meta,input,select,textarea,object,embed,canvas,audio,video,template").forEach(n => n.remove());
    // Page furniture that sits inside the article element on many sites: edit links, tab strips, tables of
    // contents, share rows, "related" boxes.
    clone.querySelectorAll("[role=tablist],[role=menu],[role=toolbar],[role=search],.noprint,.navbox,.toc,#toc,[class*=editsection],[class*=share],[class*=social],[class*=related],[class*=newsletter],[class*=promo],[class*=breadcrumb]").forEach(n => n.remove());
    // Lists and boxes that are nearly all links are menus, not prose.
    const words = (n) => (n.textContent || "").replace(/\s+/g, " ").trim().length;
    clone.querySelectorAll("ul,ol,nav,menu").forEach(n => {
      const all = words(n);
      if (!all) { n.remove(); return; }
      let linked = 0; n.querySelectorAll("a").forEach(a => linked += words(a));
      if (linked / all > 0.7 && all < 600) n.remove();
    });
    // Pictures that only load when scrolled to keep their real address in a data attribute.
    clone.querySelectorAll("img").forEach(img => {
      const lazy = img.getAttribute("data-src") || img.getAttribute("data-lazy-src") || img.getAttribute("data-original");
      const src = img.getAttribute("src") || "";
      if (lazy && (!src || src.startsWith("data:"))) img.setAttribute("src", lazy);
      const set = img.getAttribute("data-srcset");
      if (set && !img.getAttribute("srcset")) img.setAttribute("srcset", set);
    });
    clone.querySelectorAll("source").forEach(s => { const set = s.getAttribute("data-srcset"); if (set) s.setAttribute("srcset", set); });
    const KEEP = new Set(["href", "src", "srcset", "sizes", "media", "type", "alt", "title", "colspan", "rowspan", "datetime"]);
    const strip = (n) => { for (const a of [...n.attributes]) if (!KEEP.has(a.name)) n.removeAttribute(a.name); };
    clone.querySelectorAll("*").forEach(strip);
    clone.querySelectorAll("a[href^='javascript:']").forEach(a => a.removeAttribute("href"));

    const text = (clone.textContent || "").replace(/\s+/g, " ").trim();
    if (text.length < 280) { port.postMessage({ type: "reader", on: false, failed: true }); return; }

    const h1 = document.querySelector("h1");
    const title = ((h1 && h1.innerText) || document.title || "").trim();
    const first = clone.querySelector("h1");
    if (first && first.textContent.trim() === title) first.remove();

    let size = (m.size || 100) / 100;
    const el = make("div", {
      position: "fixed", inset: "0", "z-index": TOP, "overflow-y": "auto", "overflow-x": "hidden", display: "block",
      background: m.bg, color: m.fg, "font-family": 'Georgia, "Noto Serif", serif', "font-size": "19px", "line-height": "1.7",
    });
    el.id = "ark-reader";
    const vars = () => {
      el.style.setProperty("--ark-bg", m.bg); el.style.setProperty("--ark-fg", m.fg);
      el.style.setProperty("--ark-accent", m.accent); el.style.setProperty("--ark-size", String(size));
    };
    vars();

    const page = document.createElement("div"); page.className = "ark-page";
    page.style.setProperty("max-width", "680px"); page.style.setProperty("margin", "0 auto"); page.style.setProperty("padding", "72px 22px 120px");
    const site = document.createElement("div"); site.className = "ark-site"; site.textContent = location.hostname.replace(/^www\./, "");
    const head = document.createElement("div"); head.className = "ark-title"; head.textContent = title;
    const body = document.createElement("div"); body.className = "ark-body";
    while (clone.firstChild) body.appendChild(clone.firstChild);
    page.append(site, head, body);

    const bar = document.createElement("div"); bar.className = "ark-bar";
    const button = (label, name, action) => {
      const b = document.createElement("div"); b.className = "ark-btn"; b.textContent = label;
      b.setAttribute("role", "button"); b.setAttribute("aria-label", name);
      b.addEventListener("click", (e) => { e.preventDefault(); e.stopPropagation(); action(); });
      return b;
    };
    const resize = (d) => {
      size = Math.min(1.8, Math.max(0.7, Math.round((size + d) * 10) / 10));
      vars();
      port.postMessage({ type: "readerSize", size: Math.round(size * 100) });
    };
    bar.append(button("A−", L.smaller || "Smaller text", () => resize(-0.1)), button("A+", L.larger || "Larger text", () => resize(0.1)), button("✕", L.close || "Close reading mode", closeReader));
    el.append(bar, page);

    let scrollPending = false;
    el.addEventListener("scroll", () => {
      if (scrollPending) return;
      scrollPending = true;
      requestAnimationFrame(() => {
        scrollPending = false;
        if (!reader || reader.el !== el) return;
        const dpr = window.devicePixelRatio || 1;
        port.postMessage({ type: "readerScroll", y: Math.round(el.scrollTop * dpr) });
      });
    }, { passive: true });

    reader = { el, overflow: document.documentElement.style.overflow };
    document.documentElement.style.overflow = "hidden";
    document.documentElement.appendChild(el);
    if (!readerCss) {
      readerCss = true;
      try { browser.runtime.sendMessage({ type: "readerCss" }).catch(() => { readerCss = false; }); } catch (e) { readerCss = false; }
    }
    port.postMessage({ type: "reader", on: true });
  };

  // ---------------------------------------------------------------- hide an element for good
  //
  // Tap something (a cookie banner, a newsletter box, a "related" rail), check the outline, press Hide. The
  // selector goes to the app, which keeps it for the site; from the next visit on it is injected as CSS
  // before the page draws, so the thing never appears at all.

  let picker = null;

  const okName = (s) => s && s.length < 40 && !/\d{3,}/.test(s) && /^[a-zA-Z_][\w-]*$/.test(s);
  const part = (el) => {
    if (el.id && okName(el.id)) return "#" + CSS.escape(el.id);
    let s = el.localName;
    const cls = [...el.classList].filter(okName).slice(0, 3);
    if (cls.length) s += "." + cls.map(c => CSS.escape(c)).join(".");
    return s;
  };
  const unique = (sel) => { try { return document.querySelectorAll(sel).length === 1; } catch (e) { return false; } };
  const selectorFor = (el) => {
    let cur = el, sel = "";
    for (let depth = 0; cur && cur !== document.documentElement && cur !== document.body && depth < 6; depth++) {
      let p = part(cur);
      const par = cur.parentElement;
      if (par && !p.startsWith("#")) {
        let same = 0;
        try { for (const c of par.children) if (c.matches(p)) same++; } catch (e) {}
        if (same > 1) p += ":nth-of-type(" + ([...par.children].filter(c => c.localName === cur.localName).indexOf(cur) + 1) + ")";
      }
      sel = sel ? p + " > " + sel : p;
      if (unique(sel)) return sel;
      cur = par;
    }
    return sel;
  };

  const stopPicker = () => {
    if (!picker) return;
    picker.clear(); picker.bar.remove();
    document.removeEventListener("click", picker.onClick, true);
    window.removeEventListener("scroll", picker.onScroll, true);
    picker = null;
    port.postMessage({ type: "picker", on: false });
  };

  const startPicker = (m) => {
    const L = (m && m.labels) || {};  // the bar's texts in Ark's language
    const focus = m && m.mode === "focus";
    // Colours come from the app's scheme (the bar is an inverse surface, like a snackbar).
    const ACCENT = (m && m.accent) || "#e53935", ON_ACCENT = (m && m.onAccent) || "#ffffff";
    const BAR = (m && m.bar) || "#372e31", ON_BAR = (m && m.onBar) || "#fdedef";
    const outline = () => make("div", {
      position: "fixed", "z-index": TOP, "pointer-events": "none", display: "none", "box-sizing": "border-box",
      border: "2px solid " + ACCENT, background: "color-mix(in srgb, " + ACCENT + " 20%, transparent)", "border-radius": "8px",
    });
    const bar = make("div", {
      position: "fixed", "z-index": "2147483647", left: "12px", right: "12px", bottom: "28px", margin: "0 auto",
      width: "fit-content", "max-width": "calc(100% - 24px)", display: "flex", "flex-wrap": "wrap", gap: "8px",
      padding: "8px", "border-radius": "32px", "box-sizing": "border-box", background: BAR, "box-shadow": "0 6px 24px rgba(0,0,0,.4)", "align-items": "center",
      "font-family": "system-ui, sans-serif", "white-space": "nowrap",
    });
    const pill = (label, bg, fg) => make("div", {
      display: "flex", "align-items": "center", "justify-content": "center", "box-sizing": "border-box", "min-height": "48px", "min-width": "48px",
      padding: "0 14px", "border-radius": "24px", background: bg, color: fg,
      "font-family": "system-ui, sans-serif", "font-size": "15px", "font-weight": "600", "line-height": "1", cursor: "pointer",
    }, label);
    const hint = make("div", { display: "block", flex: "1 1 0", "min-width": "min-content", padding: "8px 8px 8px 14px", color: ON_BAR, "font-family": "system-ui, sans-serif", "font-size": "15px", "line-height": "1.3", "white-space": "normal" }, L.hint || "Tap what to hide");
    const quiet = "color-mix(in srgb, " + ON_BAR + " 16%, " + BAR + ")";
    // A cross: next to three words in some languages there is no room for a fourth.
    const cancel = pill("", quiet, ON_BAR);
    cancel.setAttribute("aria-label", L.cancel || "Cancel"); cancel.style.setProperty("padding", "0", "important");
    for (const turn of ["45deg", "-45deg"]) cancel.append(make("div", { display: "block", width: "18px", height: "2px", margin: "0 -9px", "border-radius": "1px", background: ON_BAR, transform: "rotate(" + turn + ")" }));
    const wider = pill(L.wider || "Wider", quiet, ON_BAR);
    const similar = pill(L.similar || "Similar", quiet, ON_BAR);
    const hide = pill(L.hide || "Hide", ACCENT, ON_ACCENT);
    for (const b of [cancel, wider, similar, hide]) { b.setAttribute("role", "button"); b.style.setProperty("flex", b === cancel ? "0 0 48px" : "1 0 auto", "important"); }
    for (const b of [wider, similar, hide]) b.style.setProperty("display", "none", "important");
    bar.append(hint, cancel, wider, similar, hide);

    let target = null, level = 0, steps = [], boxes = [];
    const clear = () => { for (const b of boxes) b.remove(); boxes = []; };
    const all = () => { try { return level ? [...document.querySelectorAll(steps[level - 1])] : [target]; } catch (e) { return [target]; } };
    // The steps that mean something here: each takes more than the one before, and none takes the page itself.
    const plan = () => {
      steps = []; if (focus) return;
      let last = 1; const page = Math.max(document.documentElement.scrollHeight, innerHeight) * innerWidth * 0.8;
      for (const s of arkAlike(target, selectorFor)) {
        if (!s) continue;
        let hit; try { hit = [...document.querySelectorAll(s)]; } catch (e) { continue; }
        if (hit.length <= last || !hit.includes(target) || hit.some(e => e === document.body || e === document.documentElement || bar.contains(e))) continue;
        let area = 0; for (const e of hit) { const r = e.getBoundingClientRect(); area += r.width * r.height; }
        if (area > page) continue;
        steps.push(s); last = hit.length;
      }
    };
    const draw = () => {
      clear();
      for (const el of all().slice(0, 200)) {
        const r = el.getBoundingClientRect();
        if (r.bottom < 0 || r.top > innerHeight || !r.width) continue;
        const box = outline();
        for (const [k, v] of [["display", "block"], ["left", r.left + "px"], ["top", r.top + "px"], ["width", r.width + "px"], ["height", r.height + "px"]]) box.style.setProperty(k, v, "important");
        boxes.push(box); document.documentElement.append(box);
      }
      hint.style.setProperty("display", "none", "important");
      wider.style.setProperty("display", "flex", "important"); hide.style.setProperty("display", "flex", "important");
      similar.style.setProperty("display", steps.length ? "flex" : "none", "important");
      similar.textContent = (L.similar || "Similar") + (level ? " · " + all().length : "");
    };
    const show = (el) => { target = el; level = 0; plan(); draw(); };
    const onClick = (e) => {
      if (bar.contains(e.target)) return;
      e.preventDefault(); e.stopPropagation(); e.stopImmediatePropagation();
      const el = document.elementFromPoint(e.clientX, e.clientY);
      if (!el || el === document.documentElement || el === document.body) return;
      show(el);
    };
    const onScroll = () => { if (target) draw(); };
    const press = (el, action) => el.addEventListener("click", (e) => { e.preventDefault(); e.stopPropagation(); action(); });
    press(cancel, stopPicker);
    press(wider, () => { const p = target && target.parentElement; if (p && p !== document.body && p !== document.documentElement) show(p); });
    press(similar, () => { level = (level + 1) % (steps.length + 1); draw(); });
    press(hide, () => {
      if (!target) return;
      const selector = level ? steps[level - 1] : selectorFor(target);
      if (!focus) for (const el of all()) el.style.setProperty("display", "none", "important");
      stopPicker();
      if (selector) port.postMessage({ type: focus ? "focused" : "hidden", selector });
    });

    document.addEventListener("click", onClick, true);
    window.addEventListener("scroll", onScroll, true);
    document.documentElement.append(bar);
    picker = { clear, bar, onClick, onScroll };
    port.postMessage({ type: "picker", on: true });
  };

  // ---------------------------------------------------------------- keep obscured bottom inputs visible without resizing SurfaceView

  let imeRatio = 0;
  let imePadApplied = false;
  let imePrevRootPad = "";
  let imeLiftedEl = null;
  let imePrevTransform = "";
  let imePrevTransition = "";

  const isEditableInput = (el) => {
    if (!el || el.nodeType !== 1) return false;
    if (el.isContentEditable) return true;
    const tag = el.tagName;
    if (tag === "TEXTAREA" || tag === "SELECT") return true;
    if (tag === "INPUT") {
      const t = (el.getAttribute("type") || "text").toLowerCase();
      return !/^(button|submit|reset|checkbox|radio|file|range|color|hidden|image)$/.test(t);
    }
    return false;
  };

  const clearImeAdjustments = () => {
    if (imePadApplied) {
      document.documentElement.style.paddingBottom = imePrevRootPad;
      imePadApplied = false;
      imePrevRootPad = "";
    }
    if (imeLiftedEl) {
      try {
        imeLiftedEl.style.transform = imePrevTransform;
        imeLiftedEl.style.transition = imePrevTransition;
      } catch (_) {}
      imeLiftedEl = null;
      imePrevTransform = "";
      imePrevTransition = "";
    }
  };

  const findFixedAncestor = (el) => {
    let cur = el;
    while (cur && cur !== document.body && cur !== document.documentElement) {
      try {
        const pos = getComputedStyle(cur).position;
        if (pos === "fixed" || pos === "sticky") return cur;
      } catch (_) { break; }
      cur = cur.parentElement;
    }
    return null;
  };

  const ensureFocusedInputVisible = () => {
    if (imeRatio <= 0) {
      clearImeAdjustments();
      return;
    }
    const el = document.activeElement;
    if (!isEditableInput(el)) return;
    const vh = window.innerHeight || document.documentElement.clientHeight || 0;
    if (vh <= 0) return;
    const coveredCss = vh * imeRatio;
    const safeBottom = vh - coveredCss - 16;
    const rect = el.getBoundingClientRect();
    if (rect.bottom <= safeBottom) return;

    const fixed = findFixedAncestor(el);
    if (fixed) {
      if (imeLiftedEl && imeLiftedEl !== fixed) clearImeAdjustments();
      if (!imeLiftedEl) {
        imeLiftedEl = fixed;
        imePrevTransform = fixed.style.transform || "";
        imePrevTransition = fixed.style.transition || "";
      }
      const delta = Math.ceil(rect.bottom - safeBottom);
      fixed.style.transition = imePrevTransition ? `${imePrevTransition}, transform 160ms ease-out` : "transform 160ms ease-out";
      fixed.style.transform = imePrevTransform ? `${imePrevTransform} translateY(-${delta}px)` : `translateY(-${delta}px)`;
      return;
    }

    if (!imePadApplied) {
      imePrevRootPad = document.documentElement.style.paddingBottom || "";
      document.documentElement.style.paddingBottom = `${Math.ceil(coveredCss)}px`;
      imePadApplied = true;
    }
    try {
      el.scrollIntoView({ block: "center", behavior: "smooth" });
    } catch (_) {
      el.scrollIntoView(false);
    }
  };

  document.addEventListener("focusin", () => {
    if (imeRatio > 0) requestAnimationFrame(ensureFocusedInputVisible);
  }, true);

  // ---------------------------------------------------------------- mobile DOM agent sensor & actuator

  const agentNodes = new Map();
  let agentRing = null;
  let agentRingTimer = 0;

  const clearAgentRing = () => {
    clearTimeout(agentRingTimer);
    if (agentRing) {
      try { agentRing.remove(); } catch (_) {}
      agentRing = null;
    }
  };

  const flashAgentTarget = (el, accent, badge) => {
    if (!el || !el.getBoundingClientRect) return;
    const r = el.getBoundingClientRect();
    if (r.width <= 0 || r.height <= 0) return;
    clearAgentRing();
    const color = accent || "#EF6C00";
    agentRing = make("div", {
      position: "fixed",
      "z-index": TOP,
      "pointer-events": "none",
      "box-sizing": "border-box",
      left: Math.max(0, r.left - 3) + "px",
      top: Math.max(0, r.top - 3) + "px",
      width: (r.width + 6) + "px",
      height: (r.height + 6) + "px",
      border: "2.5px solid " + color,
      background: "color-mix(in srgb, " + color + " 14%, transparent)",
      "border-radius": "10px",
      transition: "opacity 220ms ease-out",
      opacity: "1",
    });
    agentRing.id = "ark-agent-ring";
    if (badge) {
      const tip = make("div", {
        position: "absolute",
        left: "0",
        top: r.top > 30 ? "-24px" : (r.height + 6) + "px",
        background: color,
        color: "#ffffff",
        "font-family": "system-ui, sans-serif",
        "font-size": "11px",
        "font-weight": "600",
        padding: "2px 8px",
        "border-radius": "999px",
        "white-space": "nowrap",
        "box-shadow": "0 2px 8px rgba(0,0,0,0.28)",
      });
      tip.textContent = String(badge).slice(0, 36);
      agentRing.appendChild(tip);
    }
    document.documentElement.appendChild(agentRing);
    agentRingTimer = setTimeout(() => {
      if (agentRing) agentRing.style.setProperty("opacity", "0", "important");
      setTimeout(clearAgentRing, 240);
    }, 1250);
  };

  const deepActiveElement = () => {
    let cur = document.activeElement;
    let depth = 0;
    while (cur && cur.shadowRoot && cur.shadowRoot.activeElement && depth < 6) {
      cur = cur.shadowRoot.activeElement;
      depth++;
    }
    return cur || null;
  };

  // Discover shadow roots once per observation, shared by controls, security checks and media.
  const snapshotQuery = () => {
    const roots = [];
    const visit = (root, depth) => {
      roots.push(root);
      if (depth === 5) return;
      const all = root.querySelectorAll("*");
      for (let i = 0; i < all.length; i++) {
        const child = all[i].shadowRoot;
        if (child) visit(child, depth + 1);
      }
    };
    visit(document, 0);
    return (selector, limit) => {
      const out = [];
      for (const root of roots) {
        const matches = root.querySelectorAll(selector);
        for (let i = 0; i < matches.length; i++) {
          out.push(matches[i]);
          if (out.length >= limit) return out;
        }
      }
      return out;
    };
  };

  const isVisibleElement = (el) => {
    if (!el || el.nodeType !== 1) return false;
    if (el.id === "ark-agent-ring" || (el.closest && el.closest("#ark-reader, #ark-agent-ring, [aria-hidden='true']"))) return false;
    let st;
    try { st = getComputedStyle(el); } catch (_) { return false; }
    if (!st || st.display === "none" || st.visibility === "hidden" || parseFloat(st.opacity || "1") <= 0.05) return false;
    const r = el.getBoundingClientRect();
    return r.width >= 6 && r.height >= 6;
  };

  const labelForElement = (el) => {
    const clean = (s) => String(s || "").replace(/\s+/g, " ").trim();
    let label = clean(el.getAttribute && (el.getAttribute("aria-label") || el.getAttribute("aria-placeholder") || ""));
    if (!label && el.id) {
      try {
        const root = el.getRootNode ? el.getRootNode() : document;
        const lbl = (root && root.querySelector) ? root.querySelector(`label[for="${CSS.escape(el.id)}"]`) : null;
        if (lbl) label = clean(lbl.innerText || lbl.textContent);
      } catch (_) {}
    }
    if (!label && el.closest && el.closest("label")) label = clean(el.closest("label").innerText);
    if (!label && el.getAttribute) label = clean(el.getAttribute("placeholder") || el.getAttribute("title") || el.getAttribute("alt"));
    if (!label && (el.tagName === "INPUT" || el.tagName === "TEXTAREA") && el.getAttribute) label = clean(el.getAttribute("name"));
    if (!label) label = clean(el.innerText || el.textContent);
    if (!label && el.tagName === "INPUT" && /^(submit|button|reset)$/i.test(el.type || "")) label = clean(el.value);
    if (!label && el.querySelector) {
      const img = el.querySelector("img[alt], svg[aria-label], [aria-label]");
      if (img) label = clean(img.getAttribute("alt") || img.getAttribute("aria-label"));
    }
    return label.slice(0, 90);
  };

  const roleForElement = (el) => {
    const explicit = (el.getAttribute && el.getAttribute("role") || "").toLowerCase();
    if (explicit) return explicit.slice(0, 20);
    const tag = (el.tagName || "").toLowerCase();
    if (tag === "a") return "link";
    if (tag === "button" || tag === "yt-button-shape" || tag === "ytmusic-play-button-renderer") return "button";
    if (tag === "select") return "select";
    if (tag === "textarea") return "textarea";
    if (tag === "input") {
      const t = (el.type || "text").toLowerCase();
      if (t === "checkbox" || t === "radio") return t;
      if (t === "submit" || t === "button" || t === "reset") return "button";
      return "input";
    }
    if (el.isContentEditable) return "editor";
    return tag || "button";
  };

  const detectSecuritySignals = (snippet, queryDeepAll) => {
    let hasPassword = false;
    let hasOtp = false;
    let hasCaptcha = false;

    const pwInputs = queryDeepAll('input[type="password"]', 40);
    for (const i of pwInputs) {
      if (isVisibleElement(i)) { hasPassword = true; break; }
    }
    const otpInputs = queryDeepAll('input[autocomplete="one-time-code"], input[name*="otp" i], input[id*="otp" i], input[placeholder*="otp" i], input[placeholder*="verification code" i]', 40);
    for (const i of otpInputs) {
      if (isVisibleElement(i)) { hasOtp = true; break; }
    }
    const captchaNodes = queryDeepAll('iframe[src*="recaptcha"], iframe[src*="hcaptcha"], iframe[src*="challenges.cloudflare.com"], .cf-turnstile, .g-recaptcha, .h-captcha', 40);
    for (const c of captchaNodes) {
      if (isVisibleElement(c)) { hasCaptcha = true; break; }
    }
    if (!hasCaptcha) {
      if (/verify you are human|checking your browser before accessing|complete the security check|press & hold/i.test(snippet)) {
        hasCaptcha = true;
      }
    }
    return { hasPassword, hasOtp, hasCaptcha };
  };

  const isEditableControl = (el) => {
    if (!el || el.nodeType !== 1) return false;
    if (el.isContentEditable) return true;
    if (el.tagName === "TEXTAREA") return true;
    if (el.tagName === "INPUT") {
      const t = (el.type || "text").toLowerCase();
      return !/^(hidden|file|submit|button|reset|image|checkbox|radio)$/.test(t);
    }
    return false;
  };

  const resolveEditableTarget = (el) => {
    if (isEditableControl(el)) return el;
    if (el) {
      const scanInner = (root, depth) => {
        if (!root || depth > 4) return null;
        try {
          const direct = root.querySelectorAll('input:not([type="hidden"]):not([type="file"]):not([type="submit"]):not([type="button"]), textarea, [contenteditable="true"], [role="searchbox"], [role="combobox"], [role="textbox"]');
          for (const d of direct) {
            if (isEditableControl(d) && isVisibleElement(d)) return d;
          }
          const kids = root.querySelectorAll("*");
          for (let i = 0; i < kids.length && i < 60; i++) {
            if (kids[i].shadowRoot) {
              const hit = scanInner(kids[i].shadowRoot, depth + 1);
              if (hit) return hit;
            }
          }
        } catch (_) {}
        return null;
      };
      const childHit = scanInner(el.shadowRoot || el, 0) || (el.shadowRoot ? scanInner(el, 0) : null);
      if (childHit) return childHit;
    }
    return null;
  };

  const collectDomSnapshot = (m) => {
    const reqId = (m && m.reqId) || "";
    agentNodes.clear();
    const vh = window.innerHeight || document.documentElement.clientHeight || 800;
    const vw = window.innerWidth || document.documentElement.clientWidth || 360;
    const active = deepActiveElement();
    const selector = [
      'a[href]', 'button', 'input', 'select', 'textarea',
      '[role="button"]', '[role="link"]', '[role="tab"]', '[role="menuitem"]',
      '[role="checkbox"]', '[role="switch"]', '[role="searchbox"]',
      '[role="combobox"]', '[role="textbox"]', '[role="option"]', '[role="listitem"]',
      '[contenteditable="true"]', 'summary',
      'ytmusic-search-box', 'ytmusic-responsive-list-item-renderer', 'ytmusic-card-shelf-renderer',
      'ytmusic-two-row-item-renderer', 'ytmusic-play-button-renderer', 'a.yt-simple-endpoint',
      'yt-button-shape', 'ytm-video-with-context-renderer', 'ytd-video-renderer', '[tabindex="0"][aria-label]',
    ].join(', ');
    const queryDeepAll = snapshotQuery();
    const raw = queryDeepAll(selector, 320);
    if (active && active !== document.body && active !== document.documentElement && raw.indexOf(active) < 0) raw.unshift(active);

    const priority = [];
    const inView = [];
    const nearView = [];
    const seenEl = new Set();

    for (let i = 0; i < raw.length && (priority.length + inView.length + nearView.length) < 110; i++) {
      const el = raw[i];
      if (seenEl.has(el) || !isVisibleElement(el)) continue;
      seenEl.add(el);
      const r = el.getBoundingClientRect();
      const isActive = el === active;
      if (!isActive && (r.right < -24 || r.left > vw + 24)) continue;
      const isInView = isActive || (r.bottom >= -40 && r.top <= vh + 40);
      if (!isInView && (nearView.length >= 24 || r.bottom < -40)) continue;
      const role = roleForElement(el);
      const label = labelForElement(el);
      const inputType = el.tagName === "INPUT" ? (el.type || "text").toLowerCase() : "";
      if (!label && !isEditableControl(el) && !isActive) continue;
      const item = { el, role, label, type: inputType, inViewport: isInView, focused: isActive };
      if (isActive || isEditableControl(el) || role === "searchbox" || role === "combobox") priority.push(item);
      else if (isInView) inView.push(item);
      else if (nearView.length < 24) nearView.push(item);
    }

    const picked = [...priority, ...inView, ...nearView].slice(0, 45);
    const elements = picked.map((entry, idx) => {
      const id = idx + 1;
      const el = entry.el;
      const href = el.tagName === "A" ? el.href : "";
      agentNodes.set(id, { el, href, label: entry.label, url: location.href, type: el.type, snapshotId: reqId });
      let val = "";
      if (entry.type === "password" || el.autocomplete === "one-time-code" || /^cc-/.test(el.autocomplete || "")) {
        val = el.value ? "[masked]" : "";
      } else if (el.tagName === "INPUT" || el.tagName === "TEXTAREA" || el.tagName === "SELECT") {
        val = String(el.value || "").replace(/\s+/g, " ").trim().slice(0, 60);
      } else if (el.isContentEditable) {
        val = String(el.textContent || "").replace(/\s+/g, " ").trim().slice(0, 60);
      }
      return {
        id,
        role: entry.role,
        mediaLink: /^https:\/\/music\.youtube\.com\/watch\?v=/.test(href),
        label: entry.label || (isEditableControl(el) ? "Text input" : ""),
        type: entry.type,
        value: val,
        checked: Boolean(el.checked || (el.getAttribute && el.getAttribute("aria-checked") === "true")),
        disabled: Boolean(el.disabled || (el.getAttribute && el.getAttribute("aria-disabled") === "true")),
        inViewport: entry.inViewport,
        focused: entry.focused,
      };
    });

    const maxScroll = Math.max(1, (document.documentElement.scrollHeight || 0) - vh);
    const scrollY = window.scrollY || document.documentElement.scrollTop || 0;
    const scrollPercent = Math.max(0, Math.min(100, Math.round((scrollY / maxScroll) * 100)));
    const visibleText = ((document.body && document.body.innerText) || "").slice(0, 6000)
      .replace(/\s+/g, " ")
      .trim()
      .slice(0, 1800);
    const sec = detectSecuritySignals(visibleText, queryDeepAll);
    let mediaPlaying = false;
    try {
      const mediaEls = queryDeepAll("audio, video", 16);
      mediaPlaying = mediaEls.some(m => !m.paused && !m.ended && m.readyState >= 2);
    } catch (_) {}

    port.postMessage({
      type: "domSnapshotResult",
      reqId,
      url: location.href,
      title: String(document.title || "").slice(0, 120),
      scrollPercent,
      hasPassword: sec.hasPassword,
      hasOtp: sec.hasOtp,
      hasCaptcha: sec.hasCaptcha,
      mediaPlaying,
      visibleText,
      elements,
    });
  };

  const setNativeValue = (el, val) => {
    const tag = el.tagName;
    const proto = tag === "TEXTAREA" ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
    const desc = Object.getOwnPropertyDescriptor(proto, "value");
    if (desc && typeof desc.set === "function") desc.set.call(el, val);
    else el.value = val;
    try {
      el.dispatchEvent(new InputEvent("beforeinput", { bubbles: true, composed: true, inputType: "insertText", data: val }));
    } catch (_) {}
    try {
      el.dispatchEvent(new InputEvent("input", { bubbles: true, composed: true, inputType: "insertText", data: val }));
    } catch (_) {
      el.dispatchEvent(new Event("input", { bubbles: true, composed: true }));
    }
    el.dispatchEvent(new Event("change", { bubbles: true, composed: true }));
  };

  const waitForDomSettled = (m) => {
    const reqId = (m && m.reqId) || "";
    const maxMs = Math.min(4000, Math.max(250, Number((m && m.maxMs) || 2000)));
    const quietMs = Math.min(1000, Math.max(150, Number((m && m.quietMs) || 380)));
    const startUrl = location.href;
    let done = false;
    let quietTimer = 0;
    let maxTimer = 0;
    let mo = null;

    const finish = () => {
      if (done) return;
      done = true;
      clearTimeout(quietTimer);
      clearTimeout(maxTimer);
      if (mo) { try { mo.disconnect(); } catch (_) {} }
      port.postMessage({ type: "waitDomResult", reqId, ok: true, urlChanged: location.href !== startUrl });
    };

    const bump = () => {
      clearTimeout(quietTimer);
      quietTimer = setTimeout(finish, quietMs);
    };

    try {
      const root = document.body || document.documentElement;
      if (root) {
        mo = new MutationObserver(() => bump());
        mo.observe(root, { childList: true, subtree: true });
      }
    } catch (_) {}

    maxTimer = setTimeout(finish, maxMs);
    bump();
  };

  const executeDomAction = (m) => {
    const reqId = (m && m.reqId) || "";
    const reply = (ok, detail, error, extra) => port.postMessage(Object.assign({
      type: "domActionResult",
      reqId,
      ok: Boolean(ok),
      detail: detail || "",
      error: error || "",
      url: location.href,
    }, extra || {}));

    const op = String((m && m.action) || "").toLowerCase();
    const vh = window.innerHeight || document.documentElement.clientHeight || 800;

    if (op === "scroll") {
      const dir = String((m && m.direction) || "down").toLowerCase();
      if (dir === "up") window.scrollBy({ top: -Math.round(vh * 0.72), behavior: "smooth" });
      else if (dir === "top") window.scrollTo({ top: 0, behavior: "smooth" });
      else if (dir === "bottom") window.scrollTo({ top: document.documentElement.scrollHeight || vh, behavior: "smooth" });
      else window.scrollBy({ top: Math.round(vh * 0.72), behavior: "smooth" });
      reply(true, "Scrolled " + dir, "");
      return;
    }

    const id = Number(m && m.targetId);
    const target = agentNodes.get(id);
    const el = target && target.el;
    if (!el || !el.isConnected || !isVisibleElement(el) || target.snapshotId !== m.snapshotId ||
        target.url !== location.href || target.type !== el.type || target.label !== labelForElement(el) ||
        (el.tagName === "A" && target.href !== el.href)) {
      reply(false, "", "Target element [" + id + "] is no longer on the page — check the refreshed snapshot");
      return;
    }
    if (el.disabled || (el.getAttribute && el.getAttribute("aria-disabled") === "true")) {
      reply(false, "", "Target element is disabled");
      return;
    }
    if (el.tagName === "INPUT" && (el.type || "").toLowerCase() === "file") {
      reply(false, "", "File input requires user action");
      return;
    }

    try { el.scrollIntoView({ block: "center", behavior: "instant" }); } catch (_) {}
    flashAgentTarget(el, m && m.accent, m && m.badge);

    if (op === "click") {
      let clickTarget = el;
      const tagLower = (el.tagName || "").toLowerCase();
      if ((tagLower.indexOf("ytmusic-responsive-list-item") === 0 || tagLower.indexOf("ytmusic-card-shelf") === 0 || tagLower.indexOf("ytmusic-two-row-item") === 0) && el.querySelector) {
        const innerPlay = el.querySelector('ytmusic-play-button-renderer button, ytmusic-play-button-renderer, button[aria-label*="Play" i], a.yt-simple-endpoint[href*="watch"], a[href]');
        if (innerPlay && isVisibleElement(innerPlay)) clickTarget = innerPlay;
      }
      try { clickTarget.focus({ preventScroll: true }); } catch (_) {}
      const r = clickTarget.getBoundingClientRect();
      const cx = r.left + r.width / 2;
      const cy = r.top + r.height / 2;
      for (const evtName of ["pointerdown", "mousedown", "pointerup", "mouseup"]) {
        try {
          clickTarget.dispatchEvent(new MouseEvent(evtName, { bubbles: true, composed: true, cancelable: true, view: window, clientX: cx, clientY: cy }));
        } catch (_) {}
      }
      if (typeof clickTarget.click === "function") clickTarget.click();
      else clickTarget.dispatchEvent(new MouseEvent("click", { bubbles: true, composed: true, cancelable: true, view: window, clientX: cx, clientY: cy }));
      reply(true, "Clicked [" + id + "]", "");
      return;
    }

    if (op === "type") {
      const text = String((m && m.text) || "");
      const editable = resolveEditableTarget(el);
      if (!editable) {
        reply(false, "", "Target element [" + id + "] is not an editable input — tap a button first or pick an input field");
        return;
      }
      if (editable.disabled || editable.readOnly || editable.autocomplete === "one-time-code" ||
          (editable.type || "").toLowerCase() === "password") {
        reply(false, "", "Password entry requires user takeover");
        return;
      }
      flashAgentTarget(editable, m && m.accent, m && m.badge);
      try { editable.focus({ preventScroll: true }); } catch (_) {}
      if (editable.isContentEditable) {
        editable.textContent = text;
        editable.dispatchEvent(new Event("input", { bubbles: true, composed: true }));
      } else {
        setNativeValue(editable, text);
      }
      if (m && m.submit) {
        const enterOpts = { key: "Enter", code: "Enter", keyCode: 13, which: 13, bubbles: true, composed: true, cancelable: true };
        const allowSubmit = editable.dispatchEvent(new KeyboardEvent("keydown", enterOpts));
        editable.dispatchEvent(new KeyboardEvent("keypress", enterOpts));
        editable.dispatchEvent(new KeyboardEvent("keyup", enterOpts));
        if (allowSubmit && editable.form) {
          try { if (typeof editable.form.requestSubmit === "function") editable.form.requestSubmit(); else editable.form.submit(); } catch (_) {}
        }
      }
      const actualVal = editable.isContentEditable
        ? String(editable.textContent || "")
        : String(editable.value || "");
      const isFocusedNow = deepActiveElement() === editable;
      if (!(m && m.submit) && text.length > 0 && actualVal.length === 0) {
        reply(false, "", "Input value cleared itself after typing — click inner input and retry", {
          actualValue: actualVal,
          focused: isFocusedNow,
        });
        return;
      }
      reply(true, "Typed into [" + id + "]", "", { actualValue: actualVal, focused: isFocusedNow });
      return;
    }

    if (op === "select") {
      const want = String((m && m.text) || "").trim().toLowerCase();
      if (el.tagName !== "SELECT") {
        // Custom ARIA combobox / listbox option tap fallback
        if ((el.getAttribute && (el.getAttribute("role") === "option" || el.getAttribute("role") === "menuitem")) || !el.querySelector) {
          el.click();
          reply(true, "Selected [" + id + "]", "");
          return;
        }
        const optHit = [...el.querySelectorAll('[role="option"], [role="menuitem"], option')].find(o => String(o.innerText || o.textContent || "").toLowerCase().includes(want));
        if (optHit) {
          optHit.click();
          reply(true, "Selected option in [" + id + "]", "");
          return;
        }
        reply(false, "", "Target is not a select dropdown — use click on menu items instead");
        return;
      }
      let matched = -1;
      for (let i = 0; i < el.options.length; i++) {
        const opt = el.options[i];
        if (String(opt.value || "").trim().toLowerCase() === want || String(opt.text || "").trim().toLowerCase() === want) {
          matched = i; break;
        }
      }
      if (matched < 0) {
        for (let i = 0; i < el.options.length; i++) {
          if (String(el.options[i].text || "").toLowerCase().includes(want)) { matched = i; break; }
        }
      }
      if (matched < 0) {
        reply(false, "", "Option not found");
        return;
      }
      el.selectedIndex = matched;
      el.dispatchEvent(new Event("input", { bubbles: true, composed: true }));
      el.dispatchEvent(new Event("change", { bubbles: true, composed: true }));
      reply(true, "Selected option in [" + id + "]", "");
      return;
    }

    reply(false, "", "Unknown DOM action: " + op);
  };

  // ---------------------------------------------------------------- on-demand DOM + MSE media scanner

  const drmSystemsObserved = new Set();
  const inlineManifests = []; // { url, mime, inlineText, referer }
  window.addEventListener("__ark_drm", (ev) => {
    try {
      const info = typeof ev.detail === "string" ? JSON.parse(ev.detail) : ev.detail;
      if (info && info.keySystem) drmSystemsObserved.add(String(info.keySystem));
    } catch (_) {}
  });
  window.addEventListener("__ark_media_url", (ev) => {
    try {
      const info = typeof ev.detail === "string" ? JSON.parse(ev.detail) : ev.detail;
      if (!info || !info.url) return;
      const idx = inlineManifests.findIndex(x => x.url === info.url && x.inlineText === info.inlineText);
      if (idx < 0) {
        inlineManifests.push(info);
        if (inlineManifests.length > 16) inlineManifests.shift();
      }
      port.postMessage(Object.assign({ type: "webMediaInline", pageUrl: location.href }, info));
    } catch (_) {}
  });
  window.addEventListener("__ark_mse_dump", (ev) => {
    try {
      const chunk = typeof ev.detail === "string" ? JSON.parse(ev.detail) : ev.detail;
      if (chunk && chunk.reqId) port.postMessage(Object.assign({ type: "mseChunk" }, chunk));
    } catch (_) {}
  });

  const absMediaUrl = (raw) => {
    if (!raw) return "";
    const s = String(raw).trim();
    if (!s || /^javascript:|^about:/i.test(s)) return "";
    try { return new URL(s, location.href).href; } catch (_) { return ""; }
  };

  const pickBestSrcset = (set) => {
    if (!set) return "";
    let bestUrl = "", bestScore = -1;
    for (const part of String(set).split(",")) {
      const segs = part.trim().split(/\s+/);
      if (!segs[0]) continue;
      let score = 0;
      if (segs[1]) {
        const m = /^(\d+(?:\.\d+)?)(w|x)$/i.exec(segs[1]);
        if (m) score = parseFloat(m[1]) * (m[2].toLowerCase() === "x" ? 1000 : 1);
      }
      if (score >= bestScore) { bestScore = score; bestUrl = segs[0]; }
    }
    return absMediaUrl(bestUrl);
  };

  const queryMseSummary = () => {
    let out = { tracks: [], drm: [] };
    const handler = (ev) => {
      try {
        const d = typeof ev.detail === "string" ? JSON.parse(ev.detail) : ev.detail;
        if (d) out = d;
      } catch (_) {}
    };
    window.addEventListener("__ark_mse_res", handler, { once: true });
    try { window.dispatchEvent(new CustomEvent("__ark_mse_cmd", { detail: JSON.stringify({ op: "summary" }) })); } catch (_) {}
    window.removeEventListener("__ark_mse_res", handler);
    return out;
  };

  const parseIsoDurationSec = (iso) => {
    const m = /^P(?:(\d+)D)?T?(?:(\d+)H)?(?:(\d+)M)?(?:(\d+(?:\.\d+)?)S)?$/i.exec(String(iso || "").trim());
    if (!m) return 0;
    const d = parseInt(m[1] || "0", 10);
    const h = parseInt(m[2] || "0", 10);
    const min = parseInt(m[3] || "0", 10);
    const s = Math.round(parseFloat(m[4] || "0"));
    return d * 86400 + h * 3600 + min * 60 + s;
  };

  const scanPageMedia = (m) => {
    const reqId = (m && m.reqId) || "";
    const media = [];
    const subtitles = [];
    const images = [];
    const embeds = [];
    const seenMedia = new Set();
    const seenSub = new Set();
    const seenImg = new Set();
    const seenEmbeds = new Set();
    let hasDrmElement = false;
    let maxVideoDurationSec = 0;
    let maxBufferedSec = 0;
    try {
      const q = snapshotQuery();
      const avEls = q("video, audio", 48);
      for (const el of avEls) {
        const elHasDrm = Boolean(el.mediaKeys);
        if (elHasDrm) hasDrmElement = true;
        const kind = el.tagName === "AUDIO" ? "audio" : "video";
        const dur = (typeof el.duration === "number" && isFinite(el.duration) && el.duration > 0) ? Math.round(el.duration) : 0;
        if (dur > maxVideoDurationSec) maxVideoDurationSec = dur;
        try {
          if (el.buffered && el.buffered.length > 0) {
            let bSum = 0;
            for (let bi = 0; bi < el.buffered.length; bi++) {
              bSum += Math.max(0, el.buffered.end(bi) - el.buffered.start(bi));
            }
            if (bSum > maxBufferedSec) maxBufferedSec = Math.round(bSum);
          }
        } catch (_) {}
        const w = el.videoWidth || el.clientWidth || 0;
        const h = el.videoHeight || el.clientHeight || 0;
        const elLabel = (el.getAttribute("aria-label") || el.getAttribute("title") || document.title || "").trim().slice(0, 80);
        const poster = absMediaUrl(el.getAttribute && (el.getAttribute("poster") || el.getAttribute("data-poster")));
        const addUrl = (u, mime, extraLabel, extraHeight, extraSize) => {
          const abs = absMediaUrl(u);
          if (!abs || seenMedia.has(abs)) return;
          seenMedia.add(abs);
          media.push({
            url: abs,
            kind,
            mime: mime || "",
            width: w,
            height: extraHeight || h,
            durationSec: dur,
            label: extraLabel || elLabel,
            poster,
            sizeBytes: extraSize || -1,
            hasDrm: elHasDrm,
          });
        };
        if (el.currentSrc) addUrl(el.currentSrc, "", elLabel, 0, -1);
        for (const attr of ["src", "data-src", "data-lazy-src", "data-video-src", "data-url"]) {
          const v = el.getAttribute(attr);
          if (v) addUrl(v, "", elLabel, 0, -1);
        }
        el.querySelectorAll("source").forEach(s => {
          const sSrc = s.getAttribute("src") || s.getAttribute("data-src") || s.getAttribute("data-lazy-src");
          const sLbl = (s.getAttribute("label") || s.getAttribute("data-label") || s.getAttribute("title") || "").trim();
          const resStr = s.getAttribute("res") || s.getAttribute("data-res") || s.getAttribute("quality") || s.getAttribute("size") || sLbl;
          const resNum = parseInt(String(resStr || "").replace(/[^0-9]/g, ""), 10) || 0;
          const qH = (resNum in { 144: 1, 240: 1, 360: 1, 480: 1, 540: 1, 720: 1, 1080: 1, 1440: 1, 2160: 1, 4320: 1 }) ? resNum : 0;
          addUrl(sSrc, s.getAttribute("type") || "", sLbl || elLabel, qH, parseInt(s.getAttribute("data-size") || "-1", 10) || -1);
        });
        el.querySelectorAll("track").forEach(tr => {
          const trUrl = absMediaUrl(tr.getAttribute("src"));
          if (!trUrl || seenSub.has(trUrl)) return;
          seenSub.add(trUrl);
          subtitles.push({
            url: trUrl,
            lang: tr.getAttribute("srclang") || "",
            label: tr.getAttribute("label") || tr.getAttribute("srclang") || "Subtitles",
          });
        });
      }

      // OpenGraph / Twitter video tags
      ['meta[property="og:video:secure_url"]', 'meta[property="og:video:url"]', 'meta[property="og:video"]', 'meta[name="twitter:player:stream"]'].forEach(sel => {
        const el = document.querySelector(sel);
        const abs = el ? absMediaUrl(el.getAttribute("content")) : "";
        if (abs && /^https?:/i.test(abs) && !seenMedia.has(abs)) {
          if (/\.(m3u8|mpd|mp4|m4v|webm|mkv|mov)(?:$|\?|#)/i.test(abs) || /stream|video/i.test(sel)) {
            seenMedia.add(abs);
            media.push({ url: abs, kind: "video", mime: "", width: 0, height: 0, durationSec: maxVideoDurationSec, label: document.title.slice(0, 80), poster: "", sizeBytes: -1 });
          }
        }
      });

      // JSON-LD VideoObject / AudioObject metadata
      try {
        const visitLdMedia = (node) => {
          if (!node || typeof node !== "object") return;
          if (Array.isArray(node)) { node.forEach(visitLdMedia); return; }
          const typ = String(node["@type"] || "");
          if (/VideoObject|AudioObject|MediaObject/i.test(typ)) {
            const ldDur = parseIsoDurationSec(node.duration);
            if (ldDur > maxVideoDurationSec) maxVideoDurationSec = ldDur;
            const ldTitle = String(node.name || node.headline || "").trim().slice(0, 80);
            const ldPoster = absMediaUrl(typeof node.thumbnailUrl === "string" ? node.thumbnailUrl : (Array.isArray(node.thumbnailUrl) ? node.thumbnailUrl[0] : ""));
            const cu = absMediaUrl(node.contentUrl);
            if (cu && /^https?:/i.test(cu) && !seenMedia.has(cu)) {
              seenMedia.add(cu);
              const isAud = /AudioObject/i.test(typ) || /\.(mp3|m4a|aac|opus|flac)(?:$|\?|#)/i.test(cu);
              media.push({
                url: cu,
                kind: isAud ? "audio" : "video",
                mime: String(node.encodingFormat || ""),
                width: parseInt(node.width || "0", 10) || 0,
                height: parseInt(node.height || "0", 10) || 0,
                durationSec: ldDur || maxVideoDurationSec,
                label: ldTitle || document.title.slice(0, 80),
                poster: ldPoster,
                sizeBytes: parseInt(node.contentSize || "-1", 10) || -1,
              });
            }
            const eu = absMediaUrl(node.embedUrl);
            if (eu && /^https?:/i.test(eu) && !seenEmbeds.has(eu)) { seenEmbeds.add(eu); embeds.push(eu); }
          }
          if (node["@graph"]) visitLdMedia(node["@graph"]);
        };
        document.querySelectorAll('script[type="application/ld+json"]').forEach(sc => {
          try { visitLdMedia(JSON.parse(sc.textContent || "")); } catch (_) {}
        });
      } catch (_) {}

      // Direct media download links (<a href>)
      try {
        const anchors = q("a[href]", 120);
        for (const a of anchors) {
          const abs = absMediaUrl(a.getAttribute("href"));
          if (!abs || !/^https?:/i.test(abs) || seenMedia.has(abs)) continue;
          if (/\.(mp4|m4v|webm|mkv|mov|m3u8|mpd|mp3|m4a|aac|opus|flac)(?:$|\?|#)/i.test(abs)) {
            seenMedia.add(abs);
            const isAud = /\.(mp3|m4a|aac|opus|flac)(?:$|\?|#)/i.test(abs);
            const lbl = (a.getAttribute("title") || a.innerText || document.title || "").replace(/\s+/g, " ").trim().slice(0, 80);
            media.push({ url: abs, kind: isAud ? "audio" : "video", mime: "", width: 0, height: 0, durationSec: maxVideoDurationSec, label: lbl, poster: "", sizeBytes: -1 });
          }
        }
      } catch (_) {}

      // Lightweight scan of inline <script> blocks for direct m3u8 / mpd / mp4 stream URLs
      try {
        const scList = document.querySelectorAll("script:not([src])");
        const URL_SCAN_RE = /https?:\\?\/\\?\/[^"'\s<>\\]+\.(?:m3u8|mpd|mp4|m4v|webm|m4a|mp3)(?:\?[^"'\s<>\\]*)?/gi;
        for (let si = 0; si < scList.length && si < 40 && media.length < 40; si++) {
          const txt = scList[si].textContent || "";
          if (txt.length < 20 || txt.length > 220000) continue;
          const hits = txt.match(URL_SCAN_RE);
          if (!hits) continue;
          for (let hi = 0; hi < hits.length && hi < 8; hi++) {
            const clean = hits[hi].replace(/\\\//g, "/");
            if (/favicon|sprite|preview\.mp4/i.test(clean) || seenMedia.has(clean)) continue;
            seenMedia.add(clean);
            const isAud = /\.(m4a|mp3)(?:$|\?)/i.test(clean);
            media.push({ url: clean, kind: isAud ? "audio" : "video", mime: "", width: 0, height: 0, durationSec: maxVideoDurationSec, label: document.title.slice(0, 80), poster: "", sizeBytes: -1 });
          }
        }
      } catch (_) {}

      // Scan PerformanceResourceTiming entries for manifests or streams fetched before sniffer attached
      try {
        const resEntries = performance.getEntriesByType && performance.getEntriesByType("resource");
        if (resEntries && resEntries.length) {
          for (const ent of resEntries) {
            const u = ent && ent.name ? String(ent.name) : "";
            if (!/^https?:/i.test(u) || seenMedia.has(u)) continue;
            if (/\.(m3u8|mpd|mp4|m4v|webm|mkv|mov|mp3|m4a|aac|opus|flac)(?:$|\?|#)/i.test(u)) {
              seenMedia.add(u);
              const isAud = /\.(mp3|m4a|aac|opus|flac)(?:$|\?|#)/i.test(u);
              media.push({ url: u, kind: isAud ? "audio" : "video", mime: "", width: 0, height: 0, durationSec: maxVideoDurationSec, label: document.title.slice(0, 80), poster: "", sizeBytes: -1 });
            } else if (/\.(vtt|srt)(?:$|\?|#)/i.test(u) && !seenSub.has(u)) {
              seenSub.add(u);
              subtitles.push({ url: u, lang: "", label: "Subtitles" });
            }
          }
        }
      } catch (_) {}

      // Scan embedded player iframes (streaming sites often wrap the real player inside an iframe)
      q("iframe[src], iframe[data-src], embed[src], object[data]", 28).forEach(fr => {
        const raw = fr.getAttribute("src") || fr.getAttribute("data-src") || fr.getAttribute("data") || "";
        const abs = absMediaUrl(raw);
        if (!abs || !/^https?:/i.test(abs) || seenEmbeds.has(abs)) return;
        const r = fr.getBoundingClientRect ? fr.getBoundingClientRect() : { width: 0, height: 0 };
        const looksLikePlayer = /youtube\.com|youtu\.be|vimeo\.com|dailymotion|twitch|streamable|jwplayer|cloudflarestream|bunny|mediadelivery|vidhide|streamtape|filemoon|dood|ok\.ru|vk\.com|rumble|bitchute|odysee|embed|player|video/i.test(abs) ||
          (r.width >= 260 && r.height >= 150 && !/recaptcha|hcaptcha|turnstile|doubleclick|googlesyndication/i.test(abs));
        if (looksLikePlayer) {
          seenEmbeds.add(abs);
          embeds.push(abs);
        }
      });

      // Also catch standalone <track> tags anywhere
      q("track[src]", 32).forEach(tr => {
        const trUrl = absMediaUrl(tr.getAttribute("src"));
        if (!trUrl || seenSub.has(trUrl)) return;
        seenSub.add(trUrl);
        subtitles.push({ url: trUrl, lang: tr.getAttribute("srclang") || "", label: tr.getAttribute("label") || tr.getAttribute("srclang") || "Subtitles" });
      });

      const addImg = (u, w, h, alt) => {
        const abs = absMediaUrl(u);
        if (!abs || seenImg.has(abs) || /^data:image\/svg/i.test(abs) || /\.svg(\?|$)/i.test(abs)) return;
        if (!/^https?:/i.test(abs) && !/^data:image\/(png|jpeg|webp)/i.test(abs)) return;
        if ((w > 0 && w < 80) || (h > 0 && h < 80)) return;
        seenImg.add(abs);
        images.push({ url: abs, width: w || 0, height: h || 0, alt: String(alt || "").trim().slice(0, 80) });
      };
      // OpenGraph / Twitter hero images
      ['meta[property="og:image:secure_url"]', 'meta[property="og:image"]', 'meta[name="twitter:image"]'].forEach(sel => {
        const el = document.querySelector(sel);
        if (el) addImg(el.getAttribute("content"), 0, 0, document.title);
      });
      // Pictures & Img elements
      q("picture", 60).forEach(pic => {
        let best = "";
        pic.querySelectorAll("source").forEach(s => { const u = pickBestSrcset(s.getAttribute("srcset") || s.getAttribute("data-srcset")); if (u) best = u; });
        const img = pic.querySelector("img");
        const u = best || (img && (pickBestSrcset(img.getAttribute("srcset")) || img.currentSrc || img.getAttribute("src") || img.getAttribute("data-src")));
        if (u) addImg(u, img ? (img.naturalWidth || img.width || 0) : 0, img ? (img.naturalHeight || img.height || 0) : 0, img ? img.alt : "");
      });
      q("img", 160).forEach(img => {
        if (images.length >= 90) return;
        const raw = pickBestSrcset(img.getAttribute("srcset") || img.getAttribute("data-srcset")) ||
          img.currentSrc || img.getAttribute("src") || img.getAttribute("data-src") || img.getAttribute("data-original") || "";
        const w = img.naturalWidth || parseInt(img.getAttribute("width") || "0", 10) || img.clientWidth || 0;
        const h = img.naturalHeight || parseInt(img.getAttribute("height") || "0", 10) || img.clientHeight || 0;
        addImg(raw, w, h, img.getAttribute("alt") || "");
      });
      // Computed background-image for hero/banner divs
      q("[style*='background-image'], [class*='hero'], [class*='cover'], [class*='poster'], [class*='thumb']", 48).forEach(el => {
        if (images.length >= 100) return;
        try {
          const bg = getComputedStyle(el).backgroundImage;
          const hit = /url\(["']?(https?:[^"')]+)["']?\)/i.exec(bg || "");
          if (hit && hit[1]) {
            const r = el.getBoundingClientRect();
            if (r.width >= 100 && r.height >= 80) addImg(hit[1], Math.round(r.width), Math.round(r.height), "");
          }
        } catch (_) {}
      });
    } catch (_) {}

    const mse = queryMseSummary();
    const drmList = [...new Set([...drmSystemsObserved, ...(mse.drm || [])])];
    port.postMessage({
      type: "mediaScanResult",
      reqId,
      pageUrl: location.href,
      title: String(document.title || "").slice(0, 140),
      hasDrm: hasDrmElement || drmList.length > 0,
      drmSystems: drmList,
      maxDurationSec: maxVideoDurationSec,
      maxBufferedSec,
      media,
      subtitles,
      images,
      embeds,
      inlineManifests,
      mseTracks: mse.tracks || [],
      blobTracks: mse.blobs || [],
    });
  };

  // ---------------------------------------------------------------- messages from the app

  let listening = null;

  let desktopMode = /\bX11;\s*Linux\b/i.test(navigator.userAgent || "") && !/\bAndroid\b/i.test(navigator.userAgent || "");
  let desktopTargetWidth = 1280;
  let userZoom = 1;

  const applyEffectiveZoom = () => {
    if (userZoom && userZoom !== 1) {
      document.documentElement.style.zoom = String(userZoom);
      return;
    }
    if (desktopMode && /^https?:$/i.test(location.protocol) && document.documentElement) {
      const vw = window.innerWidth || 0;
      const sw = document.documentElement.scrollWidth || 0;
      // Only apply a CSS fit fallback if Gecko kept a narrow mobile layout width (< 960px)
      // or a fixed desktop wrapper overflows the desktop viewport significantly (> 12%).
      if (vw > 0 && (vw < 960 || sw > vw * 1.12)) {
        const targetW = Math.max(desktopTargetWidth, sw);
        const fit = Math.max(0.25, Math.min(1, vw / targetW));
        if (fit < 0.98) {
          document.documentElement.style.zoom = String(Math.round(fit * 1000) / 1000);
          return;
        }
      }
    }
    document.documentElement.style.zoom = "";
  };

  if (desktopMode) {
    requestAnimationFrame(() => applyEffectiveZoom());
    window.addEventListener("load", () => applyEffectiveZoom(), { once: true });
  }

  port.onMessage.addListener((m) => {
    if (!m || !m.type) return;
    if (m.type === "zoom") {
      userZoom = typeof m.value === "number" && m.value > 0 ? m.value : 1;
      applyEffectiveZoom();
    } else if (m.type === "desktop") {
      desktopMode = !!m.on;
      if (typeof m.desktopWidth === "number" && m.desktopWidth >= 800) desktopTargetWidth = m.desktopWidth;
      applyEffectiveZoom();
    } else if (m.type === "ime") {
      imeRatio = typeof m.ratio === "number" ? m.ratio : 0;
      ensureFocusedInputVisible();
    } else if (m.type === "scanMedia") {
      scanPageMedia(m);
    } else if (m.type === "mseExport" || m.type === "blobExport") {
      try {
        window.dispatchEvent(new CustomEvent("__ark_mse_cmd", {
          detail: JSON.stringify({
            op: m.type === "blobExport" ? "dumpBlob" : "dump",
            reqId: m.reqId || "",
            trackId: m.trackId || "",
          }),
        }));
      } catch (_) {}
    } else if (m.type === "agentRead") {
      // Only rendered text is needed. Never serialize form values, links, or hidden DOM.
      const reply = { type: "agentReadResult", reqId: m.reqId, url: location.href, safe: false };
      try {
        const query = snapshotQuery();
        const text = (pickRoot().innerText || document.body.innerText || "").slice(0, 100000);
        const signals = detectSecuritySignals(text.slice(0, 3000), query);
        const editors = query('textarea, [contenteditable]:not([contenteditable="false"]), input[autocomplete^="cc-"]', 64);
        if (!signals.hasPassword && !signals.hasOtp && !signals.hasCaptcha &&
            !editors.some(isVisibleElement) && text.trim()) {
          reply.safe = true;
          reply.text = text;
        }
      } catch (_) { /* fail closed if the page is being replaced */ }
      port.postMessage(reply);
    } else if (m.type === "extract") {
      extract(m);
    } else if (m.type === "domSnapshot") {
      collectDomSnapshot(m);
    } else if (m.type === "domAction") {
      executeDomAction(m);
    } else if (m.type === "waitDom") {
      waitForDomSettled(m);
    } else if (m.type === "serp") {
      serp();
    } else if (m.type === "meta") {
      sent = null; meta(true);
    } else if (m.type === "reader") {
      if (reader) closeReader(); else openReader(m);
    } else if (m.type === "pick") {
      if (picker) stopPicker(); else startPicker(m);
    } else if (m.type === "show") {
      // Hidden before, wanted back: without a reload.
      try { for (const el of document.querySelectorAll(m.selector)) { el.style.removeProperty("display"); el.setAttribute("ark-show", ""); } } catch (e) {}
    } else if (m.type === "restyle") {
      // Customize site. What the page measured comes back as an event only this pair knows the name of.
      if (m.all && m.all.word && m.all.word !== listening) {
        listening = m.all.word;
        document.addEventListener(listening + "r", (e) => { if (typeof e.detail === "string" && e.detail.length <= 8000) port.postMessage({ type: "measured", roles: e.detail }); });
      }
      if (!m.listen) browser.runtime.sendMessage(m).catch(() => {});
    } else if (m.type === "mediaControlQuery") {
      probeMediaControls(true);
    } else if (m.type === "mediaControl") {
      runMediaControl(m.op);
    } else if (m.type === "scrollMetrics") {
      const se = document.scrollingElement || document.documentElement || document.body;
      const dpr = window.devicePixelRatio || 1;
      port.postMessage({
        type: "scrollMetricsResult",
        reqId: m.reqId || "",
        scrollY: Math.round(window.scrollY || (se ? se.scrollTop : 0) || 0),
        scrollHeight: Math.round((se ? se.scrollHeight : document.body.scrollHeight) || 0),
        innerHeight: Math.round(window.innerHeight || (se ? se.clientHeight : 0) || 0),
        innerWidth: Math.round(window.innerWidth || (se ? se.clientWidth : 0) || 0),
        dpr,
      });
    } else if (m.type === "capturePrepare") {
      try {
        if (!Array.isArray(window.__arkCapHidden)) window.__arkCapHidden = [];
        // Restore any previous leftovers before hiding anew.
        for (const rec of window.__arkCapHidden) {
          try {
            if (rec.vis) rec.el.style.setProperty("visibility", rec.vis, rec.visPrio || "");
            else rec.el.style.removeProperty("visibility");
            if (rec.tr) rec.el.style.setProperty("transition", rec.tr, rec.trPrio || "");
            else rec.el.style.removeProperty("transition");
          } catch (_) {}
        }
        window.__arkCapHidden = [];
        const vw = window.innerWidth || 0;
        const vh = window.innerHeight || 0;
        const all = document.querySelectorAll("body *");
        const maxScan = Math.min(all.length, 4000);
        for (let i = 0; i < maxScan; i++) {
          const el = all[i];
          if (!el || el.nodeType !== 1) continue;
          const cs = getComputedStyle(el);
          if (cs.position !== "fixed" && cs.position !== "sticky") continue;
          if (cs.display === "none" || cs.visibility === "hidden" || parseFloat(cs.opacity) === 0) continue;
          const r = el.getBoundingClientRect();
          if (r.width <= 0 || r.height <= 0) continue;
          // Skip full-viewport backdrops/containers so the actual page content isn't hidden.
          if (r.width >= vw * 0.92 && r.height >= vh * 0.92) continue;
          window.__arkCapHidden.push({
            el,
            vis: el.style.getPropertyValue("visibility"),
            visPrio: el.style.getPropertyPriority("visibility"),
            tr: el.style.getPropertyValue("transition"),
            trPrio: el.style.getPropertyPriority("transition"),
          });
          el.style.setProperty("transition", "none", "important");
          el.style.setProperty("visibility", "hidden", "important");
        }
        port.postMessage({
          type: "capturePrepareResult",
          reqId: m.reqId || "",
          hidden: window.__arkCapHidden.length,
        });
      } catch (_) {
        port.postMessage({ type: "capturePrepareResult", reqId: m.reqId || "", hidden: 0 });
      }
    } else if (m.type === "captureRestore") {
      let restored = 0;
      try {
        const list = Array.isArray(window.__arkCapHidden) ? window.__arkCapHidden : [];
        for (const rec of list) {
          try {
            if (rec.vis) rec.el.style.setProperty("visibility", rec.vis, rec.visPrio || "");
            else rec.el.style.removeProperty("visibility");
            if (rec.tr) rec.el.style.setProperty("transition", rec.tr, rec.trPrio || "");
            else rec.el.style.removeProperty("transition");
            restored++;
          } catch (_) {}
        }
        window.__arkCapHidden = [];
      } catch (_) {}
      port.postMessage({ type: "captureRestoreResult", reqId: m.reqId || "", restored });
    } else if (m.type === "scrollTo") {
      const y = Math.max(0, Math.round(Number(m.y) || 0));
      const waitForAssets = !!m.waitForAssets;
      const smooth = !!m.smooth;
      try {
        window.scrollTo({ top: y, left: 0, behavior: smooth ? "smooth" : "instant" });
      } catch (_) {
        window.scrollTo(0, y);
      }
      const sendResult = () => {
        const se = document.scrollingElement || document.documentElement || document.body;
        port.postMessage({
          type: "scrollToResult",
          reqId: m.reqId || "",
          scrollY: Math.round(window.scrollY || (se ? se.scrollTop : 0) || 0),
          scrollHeight: Math.round((se ? se.scrollHeight : document.body.scrollHeight) || 0),
          innerHeight: Math.round(window.innerHeight || (se ? se.clientHeight : 0) || 0),
          innerWidth: Math.round(window.innerWidth || (se ? se.clientWidth : 0) || 0),
          dpr: window.devicePixelRatio || 1,
        });
      };
      const waitAssetsAndSend = () => {
        const capMs = (p, ms) => Promise.race([
          p.catch(() => {}),
          new Promise((res) => setTimeout(res, ms)),
        ]);
        const waitFonts = (document.fonts && document.fonts.ready)
          ? capMs(document.fonts.ready, 400)
          : Promise.resolve();
        const waitImages = (async () => {
          const vh = window.innerHeight || 0;
          const imgs = Array.from(document.querySelectorAll("img"));
          const pending = [];
          for (const img of imgs) {
            try {
              const r = img.getBoundingClientRect();
              if (r.bottom < -220 || r.top > vh + 220) continue;
              if (img.loading === "lazy" && !img.complete) img.loading = "eager";
              if (!img.complete) {
                pending.push(new Promise((res) => {
                  const done = () => {
                    img.removeEventListener("load", done);
                    img.removeEventListener("error", done);
                    res();
                  };
                  img.addEventListener("load", done, { once: true });
                  img.addEventListener("error", done, { once: true });
                }));
              } else if (typeof img.decode === "function") {
                pending.push(img.decode().catch(() => {}));
              }
            } catch (_) {}
          }
          if (pending.length) await capMs(Promise.all(pending), 1200);
        })();
        Promise.all([waitFonts, waitImages]).then(() => {
          requestAnimationFrame(() => {
            requestAnimationFrame(() => setTimeout(sendResult, 90));
          });
        }).catch(() => {
          requestAnimationFrame(() => requestAnimationFrame(sendResult));
        });
      };
      const waitSmoothSettle = (cb) => {
        const start = Date.now();
        let lastPos = Math.round(window.scrollY || 0);
        let stableTicks = 0;
        const tick = () => {
          const cur = Math.round(window.scrollY || 0);
          const elapsed = Date.now() - start;
          if (Math.abs(cur - y) <= 2 || elapsed >= 680) {
            cb();
            return;
          }
          if (Math.abs(cur - lastPos) <= 1) stableTicks++;
          else stableTicks = 0;
          lastPos = cur;
          if (stableTicks >= 4 && elapsed >= 180) {
            cb();
            return;
          }
          requestAnimationFrame(tick);
        };
        requestAnimationFrame(tick);
      };
      if (!waitForAssets && !smooth) {
        requestAnimationFrame(() => requestAnimationFrame(sendResult));
      } else if (smooth) {
        waitSmoothSettle(waitForAssets ? waitAssetsAndSend : sendResult);
      } else {
        waitAssetsAndSend();
      }
    } else if (m.type === "siteStorage") {
      const cookies = [];
      try {
        const raw = document.cookie || "";
        if (raw.trim()) {
          raw.split(";").forEach((pair) => {
            const eq = pair.indexOf("=");
            const name = (eq >= 0 ? pair.slice(0, eq) : pair).trim();
            const val = eq >= 0 ? pair.slice(eq + 1).trim() : "";
            if (name) cookies.push({ name: name.slice(0, 120), value: val.slice(0, 240) });
          });
        }
      } catch (_) {}
      const ls = [];
      try {
        for (let i = 0; i < Math.min(localStorage.length, 60); i++) {
          const k = localStorage.key(i);
          if (k != null) ls.push({ key: k.slice(0, 120), size: String(localStorage.getItem(k) || "").length });
        }
      } catch (_) {}
      const ss = [];
      try {
        for (let i = 0; i < Math.min(sessionStorage.length, 60); i++) {
          const k = sessionStorage.key(i);
          if (k != null) ss.push({ key: k.slice(0, 120), size: String(sessionStorage.getItem(k) || "").length });
        }
      } catch (_) {}
      port.postMessage({
        type: "siteStorageResult",
        reqId: m.reqId || "",
        host: location.hostname || "",
        cookies,
        localStorage: ls,
        sessionStorage: ss,
      });
    } else if (m.type === "clearSiteStorage") {
      try {
        const names = (document.cookie || "").split(";").map(c => c.split("=")[0].trim()).filter(Boolean);
        const host = location.hostname || "";
        const parts = host.split(".");
        for (const name of names) {
          document.cookie = name + "=;expires=Thu, 01 Jan 1970 00:00:00 GMT;path=/";
          if (host) document.cookie = name + "=;expires=Thu, 01 Jan 1970 00:00:00 GMT;path=/;domain=" + host;
          if (parts.length >= 2) {
            const root = "." + parts.slice(-2).join(".");
            document.cookie = name + "=;expires=Thu, 01 Jan 1970 00:00:00 GMT;path=/;domain=" + root;
          }
        }
      } catch (_) {}
      try { localStorage.clear(); } catch (_) {}
      try { sessionStorage.clear(); } catch (_) {}
      port.postMessage({ type: "clearSiteStorageResult", reqId: m.reqId || "", ok: true });
    } else if (m.type === "archivePage") {
      (async () => {
        try {
          const clone = document.documentElement.cloneNode(true);
          clone.querySelectorAll("script, noscript, iframe[src^='about:']").forEach(el => el.remove());
          // Remove event handler attributes for safe offline viewing
          clone.querySelectorAll("*").forEach(el => {
            for (const attr of [...el.attributes]) {
              if (/^on/i.test(attr.name)) el.removeAttribute(attr.name);
            }
          });
          // Ensure a base href for relative references that aren't inlined
          let head = clone.querySelector("head");
          if (!head) {
            head = document.createElement("head");
            clone.insertBefore(head, clone.firstChild);
          }
          // Inline accessible stylesheets so the snapshot keeps its layout offline
          const inlineCss = [];
          for (const sheet of [...document.styleSheets]) {
            try {
              const rules = sheet.cssRules;
              if (!rules) continue;
              let txt = "";
              for (let i = 0; i < Math.min(rules.length, 4000); i++) {
                txt += rules[i].cssText + "\n";
                if (txt.length > 260000) break;
              }
              if (txt) inlineCss.push(txt);
            } catch (_) {}
            if (inlineCss.length >= 20) break;
          }
          clone.querySelectorAll("link[rel='stylesheet']").forEach(el => el.remove());
          if (inlineCss.length > 0) {
            const st = document.createElement("style");
            st.setAttribute("data-ark-archive", "1");
            st.textContent = inlineCss.join("\n").slice(0, 750000);
            head.appendChild(st);
          }
          // Convert visible content images already loaded on the same origin or CORS-readable to data URLs (bounded size)
          const origImgs = [...document.querySelectorAll("img")];
          const cloneImgs = [...clone.querySelectorAll("img")];
          let inlinedBytes = 0;
          const MAX_IMG_BYTES = 1800000;
          for (let i = 0; i < Math.min(origImgs.length, cloneImgs.length, 60); i++) {
            const o = origImgs[i];
            const c = cloneImgs[i];
            c.removeAttribute("srcset");
            c.removeAttribute("loading");
            if (o.complete && o.naturalWidth > 0 && o.naturalHeight > 0 && inlinedBytes < MAX_IMG_BYTES) {
              try {
                const maxSide = 960;
                const scale = Math.min(1, maxSide / Math.max(o.naturalWidth, o.naturalHeight));
                const cw = Math.max(1, Math.round(o.naturalWidth * scale));
                const ch = Math.max(1, Math.round(o.naturalHeight * scale));
                const canvas = document.createElement("canvas");
                canvas.width = cw;
                canvas.height = ch;
                const ctx2d = canvas.getContext("2d");
                ctx2d.drawImage(o, 0, 0, cw, ch);
                const dataUrl = canvas.toDataURL("image/jpeg", 0.78);
                if (dataUrl && dataUrl.length < 400000) {
                  c.setAttribute("src", dataUrl);
                  inlinedBytes += dataUrl.length;
                }
              } catch (_) {
                if (o.currentSrc) c.setAttribute("src", o.currentSrc);
              }
            } else if (o.currentSrc) {
              c.setAttribute("src", o.currentSrc);
            }
          }
          const metaNote = document.createElement("meta");
          metaNote.setAttribute("charset", "utf-8");
          head.insertBefore(metaNote, head.firstChild);
          const csp = document.createElement("meta");
          csp.setAttribute("http-equiv", "Content-Security-Policy");
          csp.setAttribute("content", "script-src 'none'; object-src 'none';");
          head.insertBefore(csp, head.firstChild);
          const html = "<!DOCTYPE html>\n" + clone.outerHTML;
          if (html.length > 4500000) {
            port.postMessage({ type: "archivePageResult", reqId: m.reqId || "", ok: false, error: "too_large" });
          } else {
            port.postMessage({
              type: "archivePageResult",
              reqId: m.reqId || "",
              ok: true,
              title: String(document.title || "").slice(0, 160),
              url: location.href,
              html,
            });
          }
        } catch (err) {
          port.postMessage({ type: "archivePageResult", reqId: m.reqId || "", ok: false, error: String(err || "failed") });
        }
      })();
    }
  });

  // ---------------------------------------------------------------- media notification controls (Prev / Next / Like)

  const mediaHost = (() => {
    try { return (location.hostname || "").toLowerCase().replace(/^www\./, ""); } catch (_) { return ""; }
  })();
  const isMediaPlayerHost = /(^|\.)youtube\.com$|(^|\.)youtube-nocookie\.com$|(^|\.)spotify\.com$|(^|\.)soundcloud\.com$|(^|\.)music\.apple\.com$|(^|\.)deezer\.com$/.test(mediaHost);
  const isUsableCtrl = (el) => {
    if (!el || !el.isConnected) return false;
    if (el.disabled || el.getAttribute("aria-disabled") === "true") return false;
    try {
      if (getComputedStyle(el).display === "none") return false;
    } catch (_) {}
    return true;
  };
  const firstUsable = (selectors, filter) => {
    for (const sel of selectors) {
      let nodes;
      try { nodes = document.querySelectorAll(sel); } catch (_) { continue; }
      for (const el of nodes) {
        if (!isUsableCtrl(el)) continue;
        if (filter && !filter(el)) continue;
        return el;
      }
    }
    return null;
  };
  const notDislike = (el) => {
    if (el.closest && el.closest("dislike-button-view-model, #dislike-button, [class*='dislike' i]")) return false;
    const lbl = ((el.getAttribute("aria-label") || "") + " " + (el.getAttribute("title") || "")).toLowerCase();
    return !lbl.includes("dislike");
  };
  const isLikedElement = (el) => {
    if (!el) return false;
    if (el.getAttribute("aria-pressed") === "true" || el.getAttribute("aria-checked") === "true") return true;
    if (el.classList && el.classList.contains("sc-button-selected")) return true;
    const lbl = (el.getAttribute("aria-label") || "").toLowerCase();
    return /unlike|remove like|remove from your library|remove from favorites|undo favorite/.test(lbl);
  };
  const findSiteMediaControls = () => {
    if (mediaHost === "music.youtube.com") {
      return {
        prev: firstUsable(["ytmusic-player-bar .previous-button", "ytmusic-player-bar [class*='previous-button'] button"]),
        next: firstUsable(["ytmusic-player-bar .next-button", "ytmusic-player-bar [class*='next-button'] button"]),
        like: firstUsable([
          "ytmusic-player-bar ytmusic-like-button-renderer #button-shape-like button",
          "ytmusic-player-bar ytmusic-like-button-renderer .like",
          "ytmusic-like-button-renderer #button-shape-like button",
          "ytmusic-like-button-renderer button.like",
        ], notDislike),
      };
    }
    if (/(^|\.)youtube\.com$|(^|\.)youtube-nocookie\.com$/.test(mediaHost)) {
      return {
        prev: firstUsable([
          ".ytp-prev-button",
          "button[aria-label*='Previous video' i]",
          ".player-controls-middle button[aria-label*='previous' i]",
          "button[aria-label='Previous' i]",
        ]),
        next: firstUsable([
          ".ytp-next-button",
          "button[aria-label*='Next video' i]",
          ".player-controls-middle button[aria-label*='next' i]",
          "button[aria-label='Next' i]",
        ]),
        like: firstUsable([
          "ytd-watch-metadata like-button-view-model button",
          "ytm-slim-video-action-bar-renderer like-button-view-model button",
          "ytd-segmented-like-dislike-button-renderer like-button-view-model button",
          "ytm-segmented-like-dislike-button-renderer like-button-view-model button",
          "like-button-view-model button",
          "#top-level-buttons-computed toggle-button-view-model button[aria-pressed]",
          "#actions button[aria-label*='like this' i]",
          "button[aria-label*='like this video' i]",
        ], notDislike),
      };
    }
    if (/(^|\.)spotify\.com$/.test(mediaHost)) {
      return {
        prev: firstUsable(["button[data-testid='control-button-skip-back']"]),
        next: firstUsable(["button[data-testid='control-button-skip-forward']"]),
        like: firstUsable([
          "[data-testid='now-playing-widget'] button[data-testid='add-button']",
          "footer button[data-testid='add-button']",
          "button[data-testid='heart-button']",
          "[data-testid='now-playing-widget'] button[aria-label*='Your Library' i]",
        ]),
      };
    }
    if (/(^|\.)soundcloud\.com$/.test(mediaHost)) {
      return {
        prev: firstUsable([".playControls__prev", "button.skipControl__previous"]),
        next: firstUsable([".playControls__next", "button.skipControl__next"]),
        like: firstUsable([
          ".playControls button.playbackSoundBadge__like",
          ".playControls button.sc-button-like",
          ".listenEngagement__footer button.sc-button-like",
          "button.sc-button-like",
        ]),
      };
    }
    if (mediaHost === "music.apple.com") {
      return {
        prev: firstUsable(["[data-testid='previous-button']"]),
        next: firstUsable(["[data-testid='next-button']"]),
        like: firstUsable(["[data-testid='favorite-button']"]),
      };
    }
    if (/(^|\.)deezer\.com$/.test(mediaHost)) {
      return {
        prev: firstUsable(["[data-testid='previous_track_button']"]),
        next: firstUsable(["[data-testid='next_track_button']"]),
        like: firstUsable(["[data-testid='add_to_favorites_button']"]),
      };
    }
    return { prev: null, next: null, like: null };
  };

  let lastMediaCtrlSig = "";
  const probeMediaControls = (force) => {
    if (!isMediaPlayerHost && !document.querySelector("video, audio")) return;
    const ctrls = findSiteMediaControls();
    const canPrev = !!ctrls.prev;
    const canNext = !!ctrls.next;
    const canLike = !!ctrls.like;
    const liked = canLike && isLikedElement(ctrls.like);
    const sig = (canPrev ? 1 : 0) + "|" + (canNext ? 1 : 0) + "|" + (canLike ? 1 : 0) + "|" + (liked ? 1 : 0);
    if (!force && sig === lastMediaCtrlSig) return;
    lastMediaCtrlSig = sig;
    try { port.postMessage({ type: "mediaControls", canPrev, canNext, canLike, liked }); } catch (_) {}
  };
  let mediaCtrlTimer = 0;
  const probeMediaControlsSoon = (ms) => {
    clearTimeout(mediaCtrlTimer);
    mediaCtrlTimer = setTimeout(() => probeMediaControls(false), ms);
  };
  const runMediaControl = (op) => {
    const ctrls = findSiteMediaControls();
    const target = op === "prev" ? ctrls.prev : op === "next" ? ctrls.next : op === "like" ? ctrls.like : null;
    if (target) {
      try { target.click(); } catch (_) {}
    }
    setTimeout(() => probeMediaControls(true), 120);
    setTimeout(() => probeMediaControls(true), 450);
    setTimeout(() => probeMediaControls(true), 950);
  };
  if (isMediaPlayerHost) {
    document.addEventListener("play", () => probeMediaControlsSoon(150), { capture: true, passive: true });
    document.addEventListener("playing", () => probeMediaControlsSoon(150), { capture: true, passive: true });
    document.addEventListener("click", () => {
      setTimeout(() => probeMediaControls(false), 120);
      setTimeout(() => probeMediaControls(false), 450);
    }, { capture: true, passive: true });
    try {
      const mediaMo = new MutationObserver(() => probeMediaControlsSoon(400));
      const rootNode = document.body || document.documentElement;
      if (rootNode) mediaMo.observe(rootNode, { subtree: true, childList: true, attributes: true, attributeFilter: ["aria-pressed", "aria-checked", "aria-disabled", "class"] });
    } catch (_) {}
  }

  // ---------------------------------------------------------------- sign-in detection for fire mode
  //
  // A form with a filled-in password being submitted, or a button pressed next to one (sites that sign in
  // with script instead of a real form submit).
  let lastLogin = 0;
  const login = () => {
    const now = Date.now();
    if (now - lastLogin < 3000) return;
    lastLogin = now;
    port.postMessage({ type: "login", url: location.href });
  };
  const filledPassword = (root) => [...(root || document).querySelectorAll('input[type="password"]')].some(i => i.value && i.value.length > 0);
  document.addEventListener("submit", (e) => { if (filledPassword(e.target)) login(); }, true);
  document.addEventListener("click", (e) => {
    const b = e.target && e.target.closest && e.target.closest('button, input[type="submit"], input[type="button"], [role="button"]');
    if (!b || !filledPassword(b.form || document)) return;
    const label = ((b.innerText || b.value || "") + " " + (b.getAttribute("aria-label") || "")).toLowerCase();
    if (/show|hide|reveal|visib|forgot|cancel|back/.test(label)) return;
    const submits = b.tagName === "BUTTON" ? (b.getAttribute("type") || "submit") === "submit" && b.form : b.type === "submit";
    if (submits || /log ?in|sign ?in|continue|next|submit|enter|verify|connexion|anmelden|iniciar|entrar|accedi/.test(label)) login();
  }, true);
  document.addEventListener("keydown", (e) => {
    if (e.key === "Enter" && e.target && e.target.type === "password" && e.target.value) login();
  }, true);

  // ---------------------------------------------------------------- warm the connection a tap is about to use

  // A finger on a link to another site: have the app open the connection while the tap finishes.
  let lastWarm = "";
  document.addEventListener("pointerdown", (e) => {
    const a = e.target && e.target.closest && e.target.closest("a[href]");
    if (!a) return;
    const h = a.href;
    if (!/^https?:/i.test(h) || h === lastWarm) return;
    try { if (new URL(h).origin === location.origin) return; } catch (_) { return; }
    lastWarm = h;
    port.postMessage({ type: "warm", url: h });
  }, { capture: true, passive: true });

  // ---------------------------------------------------------------- the end of the page, clear of the bottom bar

  // With frosted glass or a hiding bar the page runs underneath Ark's bar, and its last lines would stay there: the
  // page has scrolled as far as it goes. Ark lifts the page (or puts the bar away) while it is at its end. Many
  // web apps never scroll the page itself, only a panel in it, so a panel counts too if it, or what it is in,
  // reaches under the bar.
  const page = () => document.scrollingElement || document.documentElement;
  let ended = null; // what is at its end
  let endTop = 0;
  // How much of the screen the bar covers: Gecko counts it in the page's scrollTopMax, but never scrolls that far.
  let bar = 0, barFor = -1;
  const covered = () => {
    if (barFor === innerWidth) return bar;
    const probe = document.createElement("div");
    probe.style.cssText = "position:absolute!important;visibility:hidden!important;width:0!important;height:calc(100lvh - 100svh)!important";
    document.documentElement.append(probe);
    bar = probe.offsetHeight;
    probe.remove();
    barFor = innerWidth;
    return bar;
  };
  const atEnd = (el) => {
    const left = el.scrollTopMax - el.scrollTop;
    return left <= 1.5 || (el === page() && left < 300 && left <= covered() + 1.5);
  };
  // clientHeight of the root is the part above the bar.
  const underBar = (el) => {
    const edge = document.documentElement.clientHeight + 1;
    for (let e = el; e && e !== document.body && e !== document.documentElement; e = e.parentElement) {
      if (e.getBoundingClientRect().bottom > edge) return true;
    }
    return false;
  };
  const setEnd = (el) => {
    if (!el && !ended) return;
    ended = el;
    if (el) endTop = el.scrollTop;
    port.postMessage({ type: "end", at: !!el, panel: !!el && el !== page() });
  };
  const left = () => !ended.isConnected || ended.scrollTop < endTop - 4;
  const scroller = (e) => e.target === document ? page() : e.target;
  document.addEventListener("scrollend", (e) => {
    const el = scroller(e);
    if (!el || !el.scrollTopMax || (el === ended && !left())) return;
    if (atEnd(el) && (el === page() || (reader && el === reader.el) || underBar(el))) setEnd(el);
    else if (el === ended) setEnd(null);
  }, { capture: true, passive: true });
  document.addEventListener("scroll", (e) => {
    if (ended && scroller(e) === ended && left()) setEnd(null);
  }, { capture: true, passive: true });
  // A tap can swap what is on the page without anything scrolling.
  document.addEventListener("click", () => {
    if (ended) setTimeout(() => { if (ended && (left() || !ended.getClientRects().length)) setEnd(null); }, 300);
  }, { capture: true, passive: true });
  // A page exactly as tall as the screen can't scroll, yet its foot is under the bar: a swipe is all there is to go by.
  let from = null;
  window.addEventListener("touchstart", (e) => {
    from = e.touches.length === 1 && !e.defaultPrevented ? e.touches[0].clientY : null;
  }, { passive: true });
  window.addEventListener("touchend", (e) => {
    if (from === null || e.defaultPrevented || !e.changedTouches.length) return;
    const by = e.changedTouches[0].clientY - from, el = page();
    from = null;
    if (Math.abs(by) < 40 || el.scrollTop > 0) return;
    if (by > 0) { if (ended === el) setEnd(null); }
    else if (!ended && el.scrollTopMax > 0 && atEnd(el)) setEnd(el);
  }, { passive: true });

  // ---------------------------------------------------------------- start

  meta(false);
  // After the first frame: a frame callback runs just before it is drawn, the timer inside it just after.
  requestAnimationFrame(() => setTimeout(() => meta(true), 0));
  const mo = new MutationObserver(() => metaSoon(400));
  const head = document.head;
  if (head) mo.observe(head, { subtree: true, childList: true, attributes: true, attributeFilter: ["content", "href"] });
  window.addEventListener("load", () => metaSoon(300));
  matchMedia("(prefers-color-scheme: dark)").addEventListener("change", () => metaSoon(0));
})();
