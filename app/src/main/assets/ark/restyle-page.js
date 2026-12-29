// Customize site: the part that lives in the page. Runs before the page's own scripts, in the page's world, and
// only on sites that are customised (or on every site while Settings › Appearance gives websites a look).
//
// Colours are never filtered. Each colour the page wrote is put behind a variable named after it, with the
// original as its fallback: #111827 as a background becomes var(--rf_b_111827,#111827). One :root rule says what
// those variables are now, so a slider step rewrites that rule and nothing else, and photos are never touched.
((R) => {
  "use strict";
  if (!R) return;
  try { delete window.__arkRestyle; } catch (e) {}
  if (!R.data) return;

  // ---------------------------------------------------------------- the browser's own functions, before the page can change them
  const doc = document, desc = Object.getOwnPropertyDescriptor, stringify = JSON.stringify, parse = JSON.parse;
  const Ev = CustomEvent, MO = MutationObserver, dispatch = EventTarget.prototype.dispatchEvent, raf = window.requestAnimationFrame.bind(window);
  const later = window.setTimeout.bind(window), never = window.clearTimeout.bind(window), soon = window.queueMicrotask.bind(window), computed = window.getComputedStyle.bind(window);
  const rootOf = Node.prototype.getRootNode;
  const replace = CSSStyleSheet.prototype.replaceSync, adoptedDoc = desc(Document.prototype, "adoptedStyleSheets"), adoptedRoot = desc(ShadowRoot.prototype, "adoptedStyleSheets");
  const now = performance.now.bind(performance), Sheet = CSSStyleSheet;

  // What the site's pages were measured to look like comes as text.
  const unpack = (d) => { const m = d.filter && d.filter.match; if (m && typeof m.pages === "string") try { m.pages = parse(m.pages); } catch (e) { m.pages = []; } return d; };
  let data = unpack(R.data);
  const chan = data.word;
  // A copy that is already here answers for this page.
  if (!dispatch.call(doc, new Ev(chan, { cancelable: true, detail: stringify({ op: "set", data }) }))) return;
  const isTop = window === window.top;

  // ---------------------------------------------------------------- reading colours
  const NAMES = {};
  ("aliceblue f0f8ff antiquewhite faebd7 aqua 00ffff aquamarine 7fffd4 azure f0ffff beige f5f5dc bisque ffe4c4 black 000000 blanchedalmond ffebcd blue 0000ff blueviolet 8a2be2 brown a52a2a burlywood deb887 cadetblue 5f9ea0 chartreuse 7fff00 chocolate d2691e coral ff7f50 cornflowerblue 6495ed cornsilk fff8dc crimson dc143c cyan 00ffff darkblue 00008b darkcyan 008b8b darkgoldenrod b8860b darkgray a9a9a9 darkgreen 006400 darkgrey a9a9a9 darkkhaki bdb76b darkmagenta 8b008b darkolivegreen 556b2f darkorange ff8c00 darkorchid 9932cc darkred 8b0000 darksalmon e9967a darkseagreen 8fbc8f darkslateblue 483d8b darkslategray 2f4f4f darkslategrey 2f4f4f darkturquoise 00ced1 darkviolet 9400d3 deeppink ff1493 deepskyblue 00bfff dimgray 696969 dimgrey 696969 dodgerblue 1e90ff firebrick b22222 floralwhite fffaf0 forestgreen 228b22 fuchsia ff00ff gainsboro dcdcdc ghostwhite f8f8ff gold ffd700 goldenrod daa520 gray 808080 green 008000 greenyellow adff2f grey 808080 honeydew f0fff0 hotpink ff69b4 indianred cd5c5c indigo 4b0082 ivory fffff0 khaki f0e68c lavender e6e6fa lavenderblush fff0f5 lawngreen 7cfc00 lemonchiffon fffacd lightblue add8e6 lightcoral f08080 lightcyan e0ffff lightgoldenrodyellow fafad2 lightgray d3d3d3 lightgreen 90ee90 lightgrey d3d3d3 lightpink ffb6c1 lightsalmon ffa07a lightseagreen 20b2aa lightskyblue 87cefa lightslategray 778899 lightslategrey 778899 lightsteelblue b0c4de lightyellow ffffe0 lime 00ff00 limegreen 32cd32 linen faf0e6 magenta ff00ff maroon 800000 mediumaquamarine 66cdaa mediumblue 0000cd mediumorchid ba55d3 mediumpurple 9370db mediumseagreen 3cb371 mediumslateblue 7b68ee mediumspringgreen 00fa9a mediumturquoise 48d1cc mediumvioletred c71585 midnightblue 191970 mintcream f5fffa mistyrose ffe4e1 moccasin ffe4b5 navajowhite ffdead navy 000080 oldlace fdf5e6 olive 808000 olivedrab 6b8e23 orange ffa500 orangered ff4500 orchid da70d6 palegoldenrod eee8aa palegreen 98fb98 paleturquoise afeeee palevioletred db7093 papayawhip ffefd5 peachpuff ffdab9 peru cd853f pink ffc0cb plum dda0dd powderblue b0e0e6 purple 800080 rebeccapurple 663399 red ff0000 rosybrown bc8f8f royalblue 4169e1 saddlebrown 8b4513 salmon fa8072 sandybrown f4a460 seagreen 2e8b57 seashell fff5ee sienna a0522d silver c0c0c0 skyblue 87ceeb slateblue 6a5acd slategray 708090 slategrey 708090 snow fffafa springgreen 00ff7f steelblue 4682b4 tan d2b48c teal 008080 thistle d8bfd8 tomato ff6347 turquoise 40e0d0 violet ee82ee wheat f5deb3 white ffffff whitesmoke f5f5f5 yellow ffff00 yellowgreen 9acd32")
    .split(" ").forEach((v, i, all) => { if (!(i % 2)) NAMES[v] = all[i + 1]; });
  const named = (s) => Object.prototype.hasOwnProperty.call(NAMES, s) ? NAMES[s] : null;
  const hexOf = R.hexOf, rgbOf = R.rgbOf, clamp = R.clamp;
  const num = (s, full) => { if (s === "none") return 0; const m = /^([+-]?[\d.]+(?:e[+-]?\d+)?)(%)?$/i.exec(s); return m ? (m[2] ? m[1] / 100 * full : +m[1]) : NaN; };
  const turn = (s) => { const m = /^([+-]?[\d.]+)(deg|rad|grad|turn)?$/i.exec(s); return m ? m[1] * ({ rad: 57.29578, grad: 0.9, turn: 360 }[(m[2] || "").toLowerCase()] || 1) : s === "none" ? 0 : NaN; };
  const cache = new Map();
  /** { hex, a } (a in thousandths) for a colour written out in full; null when only the engine can tell. */
  const read = (text) => {
    if (cache.has(text)) return cache.get(text);
    let rgb = null, a = 1; const s = text.trim().toLowerCase();
    if (s[0] === "#") {
      let h = s.slice(1);
      if (h.length === 3 || h.length === 4) h = [...h].map(c => c + c).join("");
      if (h.length === 6 || h.length === 8) { rgb = rgbOf(h); if (h.length === 8) a = parseInt(h.slice(6), 16) / 255; }
    } else if (named(s)) rgb = rgbOf(named(s));
    else {
      const m = /^([a-z]+)\(([^()]*)\)$/.exec(s);
      if (m) {
        const p = m[2].replace(/[,/]/g, " ").trim().split(/\s+/);
        if (p.length === 4) a = num(p[3], 1);
        if (p.length === 3 || p.length === 4) {
          if (m[1] === "rgb" || m[1] === "rgba") rgb = p.slice(0, 3).map(x => num(x, 255));
          else if (m[1] === "hsl" || m[1] === "hsla") { const S = num(p[1], 100), L = num(p[2], 100), H = turn(p[0]); if (H === H && S === S && L === L) rgb = R.hsl(H, S / 100, L / 100); }
          else if (m[1] === "oklab") rgb = [num(p[0], 1), num(p[1], 0.4), num(p[2], 0.4)];
          else if (m[1] === "oklch") { const C = num(p[1], 0.4), H = turn(p[2]) / 57.29578; rgb = [num(p[0], 1), C * Math.cos(H), C * Math.sin(H)]; }
          if (rgb && m[1][0] === "o") rgb = rgb.every(v => v === v) ? R.fromLab(rgb) : null;
        }
      }
    }
    const out = rgb && rgb.every(v => v === v) && a === a ? { hex: hexOf(rgb.map(v => clamp(Math.round(v), 0, 255))), a: Math.round(clamp(a, 0, 1) * 1000) } : null;
    if (cache.size > 4000) cache.clear();
    cache.set(text, out);
    return out;
  };

  // ---------------------------------------------------------------- what each colour is for
  const FUN = /^(rgba?|hsla?|hwb|lab|lch|oklab|oklch|color)$/i, USES = ["b", "t", "l", "s", "u"];
  const useOf = (p) => {
    if (p[0] === "-" && p[1] === "-") return "u";
    if (p.startsWith("background") || p === "border-image" || p === "border-image-source") return "b";
    if (/^(border|outline|column-rule)/.test(p)) return /radius|width|style|spacing|collapse|offset/.test(p) ? null : "l";
    if (p.endsWith("shadow")) return "s";
    if (/^(color|fill|stroke|caret-color|stop-color|flood-color|lighting-color|text-decoration(-color)?|text-emphasis(-color)?|-webkit-text-(fill|stroke)-color|-webkit-text-stroke)$/.test(p)) return "t";
    if (p === "accent-color" || p === "-webkit-tap-highlight-color") return "b";
    if (p === "scrollbar-color") return "u";
    if (p === "filter" || p === "backdrop-filter") return "s";
    return null;
  };

  // The registry: every colour met so far, by use.
  const seen = new Map();
  // The engine's own maths is a last resort: every use of it is worked out again for each element, each time the page
  // is styled. GitHub's stylesheets, with a palette for each of its nine themes, have some three thousand colours.
  const CAP = 8000;
  const name = (use, c, channels) => {
    const n = "--rf_" + (channels ? "c" : "") + use + "_" + c.hex + (c.a < 1000 ? "_" + c.a : "");
    if (!seen.has(n)) { if (seen.size >= CAP) return null; seen.set(n, { use, rgb: rgbOf(c.hex), a: c.a / 1000, channels }); dirty(); }
    return n;
  };
  // For what no script can read: the engine runs the same maths. Exactly one of --rf_off and --rf_on is a space.
  const engine = (text, use) => `var(--rf_off,${text})var(--rf_on,rgb(from oklab(from ${text} var(--rf_l${use}) var(--rf_a${use}) var(--rf_b${use})/alpha) var(--rf_r) var(--rf_g) var(--rf_u)/alpha))`;

  const close = (s, i) => { // index just past the bracket that closes the one before i
    let depth = 1;
    for (; i < s.length; i++) {
      const c = s[i];
      if (c === '"' || c === "'") { for (i++; i < s.length && s[i] !== c; i++) if (s[i] === "\\") i++; } else if (c === "(") depth++; else if (c === ")" && !--depth) return i + 1;
    }
    return s.length;
  };
  const literal = (text, use, live) => {
    const c = read(text);
    if (!c) return null;
    if (!c.a) return text;
    const n = "--rf_" + use + "_" + c.hex + (c.a < 1000 ? "_" + c.a : "");
    // A colour an element gets while the page runs is often one frame of an animation: those aren't worth a name each.
    if (live && !seen.has(n)) return engine(text, use);
    return name(use, c) ? `var(${n},${text})` : engine(text, use);
  };
  const twin = (use, n) => "--rf" + use + "-" + n.slice(2);
  const rewrite = (v, use, live, whole) => {
    let out = "", i = 0;
    const bare = whole ? named(v.trim().toLowerCase()) !== null : true;
    while (i < v.length) {
      const c = v[i];
      if (c === '"' || c === "'") { let j = i + 1; while (j < v.length && v[j] !== c) { if (v[j] === "\\") j++; j++; } out += v.slice(i, j + 1); i = j + 1; continue; }
      if (c === "/" && v[i + 1] === "*") { const j = v.indexOf("*/", i + 2); const e = j < 0 ? v.length : j + 2; out += v.slice(i, e); i = e; continue; }
      if (c === "#") {
        const m = /^#[0-9a-f]{3,8}(?![\w-])/i.exec(v.slice(i, i + 10));
        if (m) { out += literal(m[0], use, live) || m[0]; i += m[0].length; continue; }
      }
      if (/[0-9.]/.test(c)) { const m = /^[\w.%]+/.exec(v.slice(i)); out += m[0]; i += m[0].length; continue; }
      if (/[a-z_-]/i.test(c)) {
        const id = /^[\w-]+/.exec(v.slice(i))[0]; const j = i + id.length; const low = id.toLowerCase();
        if (v[j] !== "(") { out += bare && named(low) ? literal(id, use, live) : id; i = j; continue; }
        const end = close(v, j + 1), text = v.slice(i, end), inner = v.slice(j + 1, end - 1);
        i = end;
        if (low === "url" || low === "attr" || low === "env") { out += text; continue; }
        if (FUN.test(low)) {
          if (/^\s*from\s/i.test(inner)) { out += id + "(" + rewrite(inner, use, live) + ")"; continue; }
          const lit = literal(text, use, live);
          if (lit) { out += lit; continue; }
          // rgb(17 24 39 / var(--o)): the channels are known, the opacity stays the page's.
          const m = /^rgba?$/.test(low) && /^\s*([\d.]+\s+[\d.]+\s+[\d.]+)\s*\/\s*((?:var|calc)\(.*\))\s*$/i.exec(inner);
          const ch = m && read("rgb(" + m[1] + ")"), n = ch && name(use, ch, true);
          out += n ? `${id}(var(${n},${m[1]})/${m[2]})` : engine(text, use);
          continue;
        }
        if (low === "var") {
          const m = /^\s*(--[^\s,)]+)\s*(,[\s\S]*)?$/.exec(inner);
          if (!m || m[1].startsWith("--rf")) { out += text; continue; }
          const self = "var(" + m[1] + (m[2] ? "," + rewrite(m[2].slice(1), use, live) : "") + ")";
          if (use === "u") { out += self; continue; }
          want(m[1], use);
          out += `var(${twin(use, m[1])},${self})`;
          continue;
        }
        out += id + "(" + rewrite(inner, use, live) + ")";
        continue;
      }
      out += c; i++;
    }
    return out;
  };
  /** The page's own text again: every var(--rf…, original) gives back its original. */
  const restore = (v) => {
    let i;
    while ((i = v.indexOf("var(--rf")) >= 0) {
      const end = close(v, i + 4), inner = v.slice(i + 4, end - 1), comma = inner.indexOf(",");
      let rest = v.slice(end);
      if (inner.startsWith("--rf_off")) { const m = /^\s*var\(--rf_on/.exec(rest); if (m) rest = rest.slice(close(rest, m[0].indexOf("(") + 1)); }
      v = v.slice(0, i) + (comma < 0 ? "" : inner.slice(comma + 1).trimStart()) + rest;
    }
    return v;
  };

  // A page's own variable can be a background here and a text colour there, which become different things. So each
  // one gets a twin per use: --white has --rfb-white and --rft-white beside it, made when that use is first seen.
  const wants = new Map(), holders = new Map();
  const want = (n, use) => {
    let w = wants.get(n); if (!w) wants.set(n, w = new Set());
    if (w.has(use)) return;
    w.add(use);
    for (const h of holders.get(n) || []) { const s = h.weak ? h.style.deref() : h.style; if (s) s.setProperty(twin(use, n), rewrite(h.val, use, false, true), h.prio); }
  };
  const COLOURISH = /#[0-9a-f]{3,8}\b|\b(rgb|hsl|hwb|lab|lch|oklab|oklch|color)a?\(|color-mix|light-dark|var\(|^\s*[a-z]+\s*$/i;

  const split = (text) => {
    const out = []; let i = 0, start = 0, depth = 0;
    for (; i <= text.length; i++) {
      const c = text[i];
      if (c === '"' || c === "'") { for (i++; i < text.length && text[i] !== c; i++) if (text[i] === "\\") i++; } else if (c === "(" || c === "{" || c === "[") depth++; else if (c === ")" || c === "}" || c === "]") depth--;
      else if ((c === ";" && depth <= 0) || i === text.length) {
        const d = text.slice(start, i), k = d.indexOf(":"); start = i + 1;
        if (k < 1) continue;
        const prop = d.slice(0, k).trim(); let val = d.slice(k + 1).trim(), prio = "";
        const m = /\s*!\s*important$/i.exec(val); if (m) { val = val.slice(0, m.index); prio = "important"; }
        if (val) out.push([prop, val, prio]);
      }
    }
    return out;
  };
  // An icon cut out of a background colour by a mask is drawn like text, not a surface. The colour is often in
  // another rule than the mask, so what the masked elements have as backgrounds is changed for them alone.
  const CUT = /mask(-image)?\s*:[^;]*url\(/, masks = new Set();
  // Whether any of it can be a colour. An element moved by a script gets a new transform every frame: that isn't one.
  const QUICK = /color|fill|stroke|background|border|shadow|outline|column-rule|text-(decoration|emphasis)|filter|--/;
  const style = (s, live, inElement, text = s.cssText) => {
    if (!text || !QUICK.test(text)) return;
    let list = null;
    for (const [prop, val, prio] of split(text)) {
      const use = useOf(prop);
      if (!use || prop.startsWith("--rf") || val.includes("--rf")) continue;
      const custom = prop[0] === "-" && prop[1] === "-";
      if (custom) {
        if (!COLOURISH.test(val)) continue;
        let h = holders.get(prop); if (!h) holders.set(prop, h = []);
        h.push(inElement ? { style: new WeakRef(s), weak: true, val, prio } : { style: s, val, prio });
        const w = wants.get(prop);
        if (w) for (const u of w) (list = list || []).push([twin(u, prop), rewrite(val, u, false, true), prio]);
      }
      const v = rewrite(val, use, live, custom);
      if (v !== val) (list = list || []).push([prop, v, prio]);
    }
    if (!list) return;
    // Important ones last: setting a shorthand must not undo an important part of it.
    if (list.length > 1) list.sort((a, b) => (a[2] ? 1 : 0) - (b[2] ? 1 : 0));
    for (const [p, v, prio] of list) try { s.setProperty(p, v, prio); } catch (e) {}
  };
  const unstyle = (s) => {
    const text = s.cssText;
    if (!text || !text.includes("--rf")) return;
    const twins = [];
    for (const [p, v, prio] of split(text)) if (p.startsWith("--rf")) twins.push(p); else if (v.includes("--rf")) s.setProperty(p, restore(v), prio);
    for (const p of twins) s.removeProperty(p);
  };

  // ---------------------------------------------------------------- stylesheets
  const ours = new WeakSet(), done = new WeakMap(), copies = new Map(), isCopy = new WeakSet();
  // on: anything of this is in use here. paint: the page's colours are behind variables.
  let layer = null, lightDark = false, on = false, paint = false, loaded = doc.readyState === "complete", fresh = false;
  const make = () => { const s = new Sheet(); ours.add(s); return s; };
  const vars = make(), base = make(), look = make(), own = make(), still = make();
  // Writing a sheet makes the engine work out every element's style again, so one that already says this is left alone.
  const says = new Map();
  const fill = (s, css) => { if (says.get(s) === css) return; says.set(s, css); try { replace.call(s, css); } catch (e) {} };

  function* rules(list, job) {
    for (let i = 0; i < list.length; i++) {
      const r = list[i];
      if (!r || r.type === 5) continue;
      if (r.styleSheet) { try { done.set(r.styleSheet, r.styleSheet.cssRules.length); yield* rules(r.styleSheet.cssRules, job); } catch (e) {} continue; }
      if (layer === null && job === style) {
        if (r.nameList && r.nameList.length) layer = r.nameList[0]; else if (window.CSSLayerBlockRule && r instanceof CSSLayerBlockRule && r.name) layer = r.name;
      }
      const st = r.style;
      if (st) {
        // Asking for a rule's text is most of the work here, and a big site has 25,000 of them: once is enough.
        const text = st.cssText;
        if (text && job === style) {
          if (!lightDark && text.includes("light-dark(")) lightDark = true;
          if (text.includes("color-scheme")) schemes++;
          if (masks.size < 1500 && text.includes("mask") && CUT.test(text) && r.selectorText && !r.selectorText.includes("&")) masks.add(r.selectorText);
          if (QUICK.test(text)) job(st, false, false, text);
        } else if (text) job(st);
      }
      const inside = r.cssRules;
      if (inside && inside.length) yield* rules(inside, job);
      // Every so many: stopping to ask whether time is up costs more than most rules do.
      if ((i & 15) === 15) yield;
    }
  }
  /** Runs a walk to its end, or a slice at a time on pages that are already showing. */
  const run = (it, slice) => {
    if (!slice) { while (!it.next().done); return; }
    const step = () => { const t = now(); while (now() - t < 9) if (it.next().done) { flush(); return; } later(step, 0); };
    step();
  };
  const refused = new WeakSet(); // not asked again: every refusal is an exception thrown
  const copy = (s, why) => {
    const n = s.ownerNode;
    if (why.name === "SecurityError") refused.add(s);
    if (!n || n.localName !== "link" || copies.has(n) || isCopy.has(n) || !n.href) return;
    // Another site's stylesheet can't be read. A second copy asked for openly can, when that site allows it.
    const c = n.cloneNode(false);
    isCopy.add(c); c.removeAttribute("id"); c.removeAttribute("onload"); c.setAttribute("crossorigin", "anonymous");
    copies.set(n, c);
    c.addEventListener("load", () => { if (!on) return; if (c.sheet) sheet(c.sheet); flush(); later(measureSoon, 50); });
    c.addEventListener("error", () => c.remove());
    n.after(c);
  };
  const sheet = (s, slice) => {
    if (!paint || !s || ours.has(s) || refused.has(s)) return;
    let list; try { list = s.cssRules; } catch (e) { copy(s, e); return; }
    if (done.get(s) === list.length) return;
    done.set(s, list.length); fresh = true;
    run(rules(list, style), slice);
  };
  const roots = new Set([doc]), alive = () => { for (const r of roots) if (r !== doc && !r.host.isConnected) roots.delete(r); return roots; };
  const adopted = (root) => (root === doc ? adoptedDoc : adoptedRoot).get.call(root);
  const adopt = (root, list) => {
    const page = [...list].filter(s => !ours.has(s));
    const set = !on ? page : root === doc ? [vars, base, ...page, look, own, still] : [...page, look, still];
    const cur = adopted(root);
    if (cur.length === set.length && set.every((s, i) => cur[i] === s)) return;
    (root === doc ? adoptedDoc : adoptedRoot).set.call(root, set);
  };
  const tidy = (root, slice) => {
    const a = [...adopted(root)];
    adopt(root, a);
    for (const s of [...root.styleSheets]) sheet(s, slice);
    for (const s of a) sheet(s, slice);
  };
  const settle = () => { if (fresh) { fresh = false; if (!loaded && doc.body) peekSoon(); } };
  /** Looks through everything. Some pages have a thousand shadow roots: what happens often says which to look at. */
  const sweep = (slice) => { for (const root of alive()) tidy(root, slice); settle(); };
  const sweepSome = (some) => { for (const root of some) if (roots.has(root)) tidy(root); settle(); };
  // For what no observer tells of (adoptedStyleSheets.push in a shadow root), now and then while the page changes,
  // and the rarer the longer it takes.
  let allTimer = 0, allCost = 0;
  const sweepLater = () => { if (allTimer || roots.size < 2) return; allTimer = later(() => { allTimer = 0; if (!on) return; const t = now(); sweep(); allCost = now() - t; }, Math.max(1000, allCost * 100)); };

  // ---------------------------------------------------------------- elements
  const ATTRS = ["fill", "stroke", "stop-color", "flood-color", "lighting-color"], WITH = "[style]," + ATTRS.map(a => "[" + a + "]").join(",") + ",[bgcolor],font[color]";
  const legacy = new Map();
  const element = (el, live) => {
    if (!paint || el.closest("[ark-ui]")) return;
    if (el.style && el.hasAttribute("style")) style(el.style, live, true);
    if (el.namespaceURI === "http://www.w3.org/2000/svg") {
      for (const a of ATTRS) {
        const v = el.getAttribute(a);
        if (!v || v === "none" || v.includes("--rf") || el.closest("mask")) continue;
        const n = rewrite(v, "t", live); if (n !== v) el.setAttribute(a, n);
      }
    } else for (const a of ["bgcolor", "color"]) {
      if (a === "color" && el.localName !== "font") continue;
      const v = el.getAttribute(a); if (!v) continue;
      const c = read(/^[0-9a-f]{6}$/i.test(v) ? "#" + v : v), k = a + " " + v;
      if (!c || legacy.has(k)) continue;
      const use = a === "bgcolor" ? "b" : "t", n = name(use, c);
      if (n) { legacy.set(k, `:where([${a}="${CSS.escape(v)}" i]){${use === "b" ? "background-color" : "color"}:var(${n},#${c.hex})}`); dirty(); }
    }
  };
  function* tree(root, live) {
    const all = root.querySelectorAll ? root.querySelectorAll(WITH) : [];
    if (root.nodeType === 1) element(root, live);
    for (const el of all) { element(el, live); yield; }
  }
  const shadows = (root) => { for (const el of root.querySelectorAll("*")) { const s = el.shadowRoot; if (s && !roots.has(s)) enter(s); } };
  const enter = (s) => {
    roots.add(s);
    if (!on) return;
    const page = [...adopted(s)];
    adopt(s, page); watch(s);
    for (const x of [...s.styleSheets, ...page]) sheet(x);
    run(tree(s, false)); shadows(s);
  };

  // ---------------------------------------------------------------- what the variables are now
  let map = null, isDirty = false, queued = false, stillTimer = 0, stillMost = 0, bodyPaints = false, canvasDark = false, roles = null;
  const dirty = () => { isDirty = true; if (!queued) { queued = true; soon(() => { queued = false; if (isDirty) flush(); }); } };
  const OFF = ":root{--rf_on: ;}";
  let worked = null, values = new Map();
  /** What a colour is now, worked out once for as long as [map] stays the same. */
  const value = (n, c, use) => {
    if (worked !== map) { worked = map; values = new Map(); }
    const k = use ? use + n : n; let v = values.get(k);
    if (!v) {
      const [r, g, b] = map.map(use || c.use, c.rgb, c.a);
      values.set(k, v = c.channels ? `${r} ${g} ${b}` : c.a < 1 || use ? `rgb(${r} ${g} ${b}/${c.a})` : "#" + hexOf([r, g, b]));
    }
    return v;
  };
  const matching = () => (data.filter && data.filter.match) || null;
  const mapper = () => {
    const f = data.filter;
    if (!f) return null;
    if (f.match) return R.plan(roles || R.guess(canvasDark ? "1c1b22" : "ffffff"), f.match.app, f.match);
    const t = R.tinter(f.tint);
    return { ...t, map: (use, rgb) => t.map(rgb) };
  };
  const flush = () => {
    isDirty = false;
    if (!on) return;
    if (!map) { fill(vars, OFF); fill(base, ""); fill(look, lookCss(false, false)); return; }
    let css = ":root{--rf_off: ;";
    for (const u of USES) { const f = map.formulas(u); css += `--rf_l${u}:${f.l};--rf_a${u}:${f.a};--rf_b${u}:${f.b};`; if (u === "u") css += `--rf_r:${f.r};--rf_g:${f.g};--rf_u:${f.u};`; }
    for (const [n, c] of seen) css += n + ":" + value(n, c) + ";";
    css += "}";
    if (masks.size) {
      css += [...masks].join(",") + "{";
      for (const [n, c] of seen) if (c.use === "b" && !c.channels) css += n + ":" + value(n, c, "t") + ";";
      for (const [n, w] of wants) if (w.has("b")) { want(n, "t"); css += `${twin("b", n)}:var(${twin("t", n)});`; }
      css += "}";
    }
    fill(vars, css);
    // The colours the page never wrote: its canvas, plain text and links. Any rule of the page's wins over these.
    const d = canvasDark, v = (u, h) => "#" + hexOf(map.map(u, rgbOf(h), 1));
    const plain = `:where(html){${bodyPaints ? "" : `background-color:${v("b", d ? "1c1b22" : "ffffff")};`}color:${v("t", d ? "fbfbfe" : "000000")}}` +
      `:where(a:any-link){color:${v("t", d ? "8c8cff" : "0000ee")}}:where(a:visited){color:${v("t", d ? "ffadff" : "551a8b")}}` + [...legacy.values()].join("");
    fill(base, layer ? `@layer ${layer}{${plain}}` : plain);
    const ground = roles ? roles.ground : d ? "1c1b22" : "ffffff";
    const dark = R.lab(map.map("b", rgbOf(ground), 1))[0] < 0.5;
    fill(look, lookCss(dark, R.lab(ground)[0] < 0.5 !== dark));
  };
  const STILL = "*,*::before,*::after{transition:none!important}";
  /** No transitions while colours change: hundreds of them fading at once is slow, and looks like a mistake. */
  const hush = () => { fill(still, STILL); unhush(); };
  // Having transitions back is the dearest change of all: the engine then goes through every element's. So it waits
  // for what is about to change the colours again, but not for long: some pages wait for a transition to end.
  const unhush = () => { never(stillTimer); stillTimer = later(() => { if ((measureTimer || gauging) && now() < stillMost) unhush(); else { stillMost = 0; fill(still, ""); } }, loaded ? 250 : 1000); if (!stillMost) stillMost = now() + 2500; };

  // ---------------------------------------------------------------- font, letters, focus, the user's own CSS
  let face = null;
  const NOT = `svg,svg *,code,pre,kbd,samp,[data-icon],.material-icons,[class*="material-symbols"],[class*="icon" i],[class^="fa-"],[class*=" fa-"],.fa,.fas,.far,.fab,.glyphicon`;
  const lookCss = (dark, flipped) => {
    let css = "";
    if (data.filter && !lightDark) css += `:root{color-scheme:${dark ? "dark" : "light"}!important}`;
    if (data.filter && flipped) css += `img[src$=".svg" i],img[src*=".svg?" i],img[src^="data:image/svg"]{filter:invert(1) hue-rotate(180deg)}`;
    if (data.own) {
      const t = (data.font ? `font-family:${data.font}!important;` : "") + (data.letters ? `text-transform:${data.letters}!important;` : "");
      if (t) css += `body :not(${NOT}),:host :not(${NOT}){${t}}`;
      // :is() inside :has(): the selector may name the parents of what it finds.
      for (const s of data.focus || []) {
        const at = `html:has(:is(${s})) body`;
        css += `${at} :not(:is(${s}),:is(${s}) *,:has(:is(${s}))){display:none!important}${at} :has(:is(${s})):not(:is(${s}) *){display:contents!important}${at}{display:flex!important;flex-direction:column;align-items:center;justify-content:flex-start;box-sizing:border-box;padding:15vh 16px 16px!important;min-height:100vh!important}`;
      }
    }
    return css;
  };
  const loadFace = () => {
    if (!data.own || !data.face || face === data.face.name) return;
    face = data.face.name;
    for (const f of data.face.files) try {
      const raw = atob(f.data), bytes = new Uint8Array(raw.length);
      for (let i = 0; i < raw.length; i++) bytes[i] = raw.charCodeAt(i);
      const ff = new FontFace(data.face.name, bytes, { weight: f.weight });
      doc.fonts.add(ff); ff.load().catch(() => {});
    } catch (e) {}
  };

  // ---------------------------------------------------------------- changes while the page runs
  let added = [], changed = new Set(), frame = 0, bodySeen = !!doc.body;
  const work = () => {
    frame = 0; const list = added, els = changed; added = []; changed = new Set();
    if (!on) return;
    for (const el of els) if (el.isConnected) element(el, loaded);
    for (const n of list) {
      if (!n.isConnected) continue;
      run(tree(n, loaded));
      if (n.shadowRoot && !roots.has(n.shadowRoot)) enter(n.shadowRoot);
      if (n.firstElementChild) shadows(n);
    }
    sweepSome([doc]); sweepLater();
  };
  const heard = (list) => {
    if (!on) return;
    if (paint && !locked) lock();
    let css = null;
    const at = (n) => (css = css || new Set()).add(rootOf.call(n));
    for (const m of list) {
      const t = m.target;
      if (m.type === "attributes") {
        if (t.localName === "link") { at(t); const c = copies.get(t); if (c) c.media = t.media; continue; }
        if (m.attributeName === "href" || m.attributeName === "media" || m.attributeName === "disabled") continue;
        if (m.attributeName === "style" && t.style && !QUICK.test(t.style.cssText)) continue;
        changed.add(t);
      } else if (m.type === "characterData") { if (t.parentNode && t.parentNode.localName === "style") at(t); } else {
        if (t.localName === "style") at(t);
        for (const n of m.addedNodes) if (n.nodeType === 1) { if (n.localName === "style" || n.localName === "link") at(t); else added.push(n); }
        for (const n of m.removedNodes) if (copies.has(n) && !n.isConnected) { copies.get(n).remove(); copies.delete(n); }
        if (!bodySeen && doc.body) { bodySeen = true; peekSoon(); }
      }
    }
    if (css) sweepSome(css); // before the next frame, so a new stylesheet is never seen in its own colours
    if ((added.length || changed.size) && !frame) frame = raf(work);
  };
  const mo = new MO(heard);
  const watch = (root) => mo.observe(root, { subtree: true, childList: true, characterData: true, attributes: true, attributeFilter: ["style", ...ATTRS, "bgcolor", "color", "href", "media", "disabled"] });

  const wrap = (proto, key, after) => {
    const d = desc(proto, key);
    if (!d || typeof d.value !== "function") return;
    const was = d.value, f = { [key](...a) { const r = was.apply(this, a); if (on) try { after.call(this, r, a); } catch (e) {} return r; } }[key];
    Object.defineProperty(proto, key, { ...d, value: f });
  };
  const one = function (i) {
    if (!paint) return;
    const isSheet = this instanceof Sheet;
    if (isSheet && ours.has(this)) return;
    const r = this.cssRules[i >= 0 ? i : this.cssRules.length - 1];
    if (r) run(rules([r], style));
    if (isSheet) done.set(this, this.cssRules.length);
  };
  const again = (s) => { if (!ours.has(s)) { done.delete(s); sheet(s); } };
  let wrapped = false;
  const wrapAll = () => {
    if (wrapped) return;
    wrapped = true;
    wrap(CSSStyleSheet.prototype, "insertRule", one);
    wrap(CSSStyleSheet.prototype, "addRule", function () { one.call(this, -1); });
    wrap(CSSStyleSheet.prototype, "replaceSync", function () { again(this); });
    wrap(CSSStyleSheet.prototype, "replace", function (p) { p.then(() => on && again(this), () => {}); });
    if (window.CSSGroupingRule) wrap(CSSGroupingRule.prototype, "insertRule", one);
    if (window.CSSStyleRule && desc(CSSStyleRule.prototype, "insertRule")) wrap(CSSStyleRule.prototype, "insertRule", one);
    wrap(Element.prototype, "attachShadow", function (s) { roots.add(s); watch(s); adopt(s, []); });
    for (const [proto, d] of [[Document.prototype, adoptedDoc], [ShadowRoot.prototype, adoptedRoot]]) Object.defineProperty(proto, "adoptedStyleSheets", {
      ...d, set(list) { d.set.call(this, list); if (on && roots.has(this)) { const l = [...d.get.call(this)]; for (const s of l) sheet(s); adopt(this, l); } },
    });
    const off = desc(StyleSheet.prototype, "disabled");
    if (off && off.set) Object.defineProperty(StyleSheet.prototype, "disabled", { ...off, set(v) { off.set.call(this, v); const c = this.ownerNode && copies.get(this.ownerNode); if (c && c.sheet) off.set.call(c.sheet, v); } });
    for (const k of ["pushState", "replaceState"]) wrap(History.prototype, k, () => later(measureSoon, 700));
    window.addEventListener("popstate", () => { if (on) later(measureSoon, 700); });
  };

  // ---------------------------------------------------------------- measuring what the page's colours are for (Match Ark)
  const COLOUR = /^rgba?\(([\d.]+),\s*([\d.]+),\s*([\d.]+)(?:,\s*([\d.]+))?\)$/;
  const real = (s) => { const m = COLOUR.exec(s); if (m) return { rgb: [+m[1], +m[2], +m[3]], a: m[4] === undefined ? 1 : +m[4] }; const c = read(s); return c ? { rgb: rgbOf(c.hex), a: c.a / 1000 } : null; };
  const overlay = (c, under) => c.a >= 1 ? c.rgb : c.rgb.map((v, i) => v * c.a + under[i] * (1 - c.a));
  /** Runs [job] with the page in its own colours. Nothing is drawn in between. */
  const asIs = (job) => {
    fill(still, STILL); fill(vars, OFF); fill(base, ""); fill(look, "");
    try { return job(); } finally { flush(); hush(); }
  };
  const paints = (el) => { const c = el && real(computed(el).backgroundColor); return c && c.a > 0.05 ? c : null; };
  const canvas = () => {
    const root = doc.documentElement, scheme = computed(root).colorScheme || "";
    canvasDark = /dark/.test(scheme) && (!/light/.test(scheme) || window.matchMedia("(prefers-color-scheme: dark)").matches);
    const under = rgbOf(canvasDark ? "1c1b22" : "ffffff"), h = paints(root), b = paints(doc.body);
    bodyPaints = !h && !!b;
    return hexOf(overlay(h || b || { rgb: under, a: 1 }, under));
  };
  const near = (a, b) => { const x = R.lab(a), y = R.lab(b); return Math.hypot(x[0] - y[0], x[1] - y[1], x[2] - y[2]) < 0.02; };
  const choose = (c) => {
    const pages = matching().pages || [], p = pages.find(x => near(x.canvas, c));
    if (p) roles = p;
    // Half-arrived, a page can look white for a moment: what is known about the site counts for more until then.
    else if (!loaded && pages.length) roles = roles || pages[0];
    else if (!roles || !near(roles.canvas, c)) roles = R.guess(c);
  };
  let peeks = 0, peekTimer = 0, peekAfter = 0, looked = null, schemes = 0;
  /** All that [canvas] and [choose] go by, as it is with Ark's colours on: asking for it styles nothing twice. */
  const signs = () => {
    let s = "" + schemes;
    for (const el of [doc.documentElement, doc.body]) { s += "|" + computed(el).backgroundColor; for (const a of el.attributes) s += " " + a.name + "=" + a.value; }
    const m = doc.querySelector('meta[name="color-scheme" i]');
    return m ? s + "|" + m.content : s;
  };
  const peek = () => {
    never(peekTimer); peekTimer = 0;
    if (!on || !data.filter || !doc.body) return;
    const t = now();
    // The same page, in the same colours: nothing new to see.
    if (map && looked && looked.map === map && looked.signs === signs()) {
      // Once it is all there, what it looks like counts for more than what is known about the site.
      if (loaded && !looked.whole && matching()) { const was = roles; choose(looked.canvas); if (roles !== was) { map = mapper(); flush(); hush(); } }
      looked.whole = loaded; looked.map = map;
      return;
    }
    let c; asIs(() => { c = canvas(); if (matching()) { choose(c); map = mapper(); } });
    // It styles the whole page twice. The first few come at once, so the page is right from the start; after that
    // they may take a small part of the time, however many stylesheets keep coming in.
    looked = { map, signs: signs(), canvas: c, whole: loaded };
    peekAfter = ++peeks < 4 ? 0 : now() + Math.max(150, (now() - t) * 20);
  };
  const peekSoon = () => { const left = peekAfter - now(); if (left <= 0) peek(); else if (!peekTimer) peekTimer = later(peek, left); };
  let count = 0, measureTimer = 0, gauging = false, lastSent = "", spent = 0, measured = -1e9;
  const measureSoon = () => { if (!on || !matching()) return; never(measureTimer); measureTimer = later(() => { measureTimer = 0; measure(); }, Math.max(400, measured + spent * 40 - now())); }; // the longer it takes, the rarer
  const measure = () => {
    if (!on || !matching() || !doc.body || gauging || count >= 6) return;
    if (!isTop) { peek(); return; }
    gauging = true; count++; spent = 0;
    const found = [], vh = innerHeight * 1.5, vw = innerWidth; let visited = 0;
    function* gather(root, parent) {
      for (const el of root.children) {
        if (++visited > 8000 || found.length >= 2000) return;
        if (/^(script|style|link|meta|template|noscript|head)$/.test(el.localName)) continue;
        const r = el.getBoundingClientRect();
        let me = parent;
        if (r.width > 0 && r.height > 0 && r.top < vh && r.bottom > 0 && r.left < vw && r.right > 0) {
          let chars = 0; for (const n of el.childNodes) if (n.nodeType === 3) chars += n.data.trim().length;
          me = { el, parent, chars, area: Math.max(0, Math.min(r.right, vw) - Math.max(r.left, 0)) * Math.max(0, Math.min(r.bottom, vh) - Math.max(r.top, 0)) };
          found.push(me);
        }
        if (el.localName !== "svg") { if (el.shadowRoot) yield* gather(el.shadowRoot, me); yield* gather(el, me); }
        yield;
      }
    }
    const it = gather(doc.body, null);
    const step = () => {
      const t = now(); let over = false;
      while (now() - t < 4) if (it.next().done) { over = true; break; }
      spent += now() - t;
      if (!over) { later(step, 0); return; }
      gauging = false;
      if (!on || !matching()) return;
      asIs(() => { const r = judge(found, vw * vh); roles = r; map = mapper(); tell(r); });
      measured = now(); spent += measured - t;
    };
    step();
  };
  const judge = (found, screen) => {
    const c0 = canvas(), area = new Map(), texts = new Map(), lines = new Map(), marks = new Map(), pairs = new Map(), controls = [];
    const add = (m, k, v) => m.set(k, (m.get(k) || 0) + v);
    add(area, c0, screen);
    for (const f of found) {
      const cs = computed(f.el), par = f.parent;
      f.bg = par ? par.bg : c0;
      f.gone = (par && par.gone) || +cs.opacity < 0.1;
      if (f.gone || cs.visibility !== "visible") continue;
      const bg = real(cs.backgroundColor);
      let mine = false;
      if (bg && bg.a > 0.05) {
        const h = hexOf(overlay(bg, rgbOf(f.bg)));
        if (h !== f.bg) { add(area, f.bg, -f.area); add(area, h, f.area); mine = true; }
        f.bg = h;
      }
      const n = f.el.localName, role = f.el.getAttribute("role"), button = n === "button" || role === "button" || role === "tab" || (n === "input" && /^(submit|button)$/.test(f.el.type));
      if (button && mine) add(marks, f.bg, 20 + Math.sqrt(f.area) / 4);
      if (mine && f.el.matches('[aria-selected="true"],[aria-current]:not([aria-current="false"]),[aria-pressed="true"]')) add(marks, f.bg, 20);
      if (f.chars) {
        const c = real(cs.color);
        if (c && c.a > 0.05) {
          const solid = hexOf(c.rgb), size = parseFloat(cs.fontSize), large = size >= 24 || (size >= 18.66 && +cs.fontWeight >= 700);
          add(texts, solid + " " + f.bg, f.chars);
          add(pairs, solid + (c.a < 1 ? "_" + Math.round(c.a * 1000) : "") + " " + f.bg + " " + (large ? 1 : 0), f.chars);
          if (f.el.closest("a[href]")) add(marks, solid, Math.min(f.chars, 60)); else if (button && !mine) add(marks, solid, Math.min(f.chars, 20));
        }
      }
      const side = parseFloat(cs.borderBottomWidth) > 0 && cs.borderBottomStyle !== "none" ? "Bottom" : parseFloat(cs.borderTopWidth) > 0 && cs.borderTopStyle !== "none" ? "Top" : null;
      if (side) {
        const c = real(cs["border" + side + "Color"]), under = par ? par.bg : c0;
        if (c && c.a > 0.05) {
          const h = hexOf(overlay(c, rgbOf(under))); add(lines, h, Math.sqrt(f.area));
          if (/^(input|textarea|select)$/.test(n) && c.a >= 1 && R.contrast(rgbOf(h), rgbOf(under)) >= 3) controls.push([h, under, 2]);
        }
      }
    }
    const L = (h) => R.lab(h), top = (m, f) => [...m].filter(f).sort((a, b) => b[1] - a[1])[0];
    let ground = c0;
    if ((area.get(c0) || 0) < screen * 0.15) {
      const white = [1, 0, 0], b = [...area].map(([h, v]) => [h, v * (R.colouredNear(L(h), white) > 0.5 ? 0.4 : 1)]).sort((x, y) => y[1] - x[1])[0];
      if (b) ground = b[0];
    }
    const G = L(ground), grey = (h) => R.colouredNear(L(h), G) <= 0.5, far = (h) => Math.abs(L(h)[0] - G[0]);
    const byText = new Map(); let total = 0;
    for (const [k, v] of texts) { const [t, b] = k.split(" "); if (grey(b) && far(b) < 0.25) { total += v; if (grey(t)) add(byText, t, v); } }
    const strong = [...byText].filter(([h, v]) => v >= total * 0.1 && far(h) > 0.3).sort((a, b) => far(b[0]) - far(a[0]))[0];
    const text = strong ? strong[0] : null, dark = text ? L(text)[0] > G[0] : G[0] < 0.5;
    const q = text && top(byText, ([h, v]) => v >= total * 0.03 && far(h) > 0.2 && far(h) < far(text) - 0.08 && (L(h)[0] > G[0]) === dark);
    const surfaces = [];
    for (const [h] of [...area].filter(([h, v]) => h !== ground && v >= screen * 0.004 && grey(h) && far(h) >= 0.006 && far(h) <= 0.4).sort((a, b) => b[1] - a[1])) {
      if (surfaces.length < 6 && surfaces.every(s => Math.abs(L(s)[0] - L(h)[0]) >= 0.008)) surfaces.push(h);
    }
    surfaces.sort((a, b) => far(a) - far(b));
    const line = top(lines, ([h]) => grey(h) && far(h) > 0.01);
    const hues = [...marks].filter(([h]) => !grey(h)).sort((a, b) => b[1] - a[1]), cosine = (a, b) => { const x = L(a), y = L(b); return (x[1] * y[1] + x[2] * y[2]) / (R.chroma(x) * R.chroma(y) || 1); };
    let accent = null, most = 0;
    for (const [h] of hues) { const w = hues.reduce((s, [k, v]) => s + (cosine(h, k) > 0.94 ? v : 0), 0); if (w > most + 0.001) { most = w; accent = h; } }
    const used = [...pairs].sort((a, b) => b[1] - a[1]).slice(0, 32).map(([k]) => { const [t, b, l] = k.split(" "); return [t, b, +l]; });
    const ctl = []; for (const c of controls) if (ctl.length < 4 && !ctl.some(x => x[0] === c[0] && x[1] === c[1])) ctl.push(c);
    return { canvas: c0, ground, text, quiet: q ? q[0] : null, surfaces, line: line ? line[0] : null, accent, pairs: [...used, ...ctl] };
  };
  const tell = (r) => { const s = stringify(r); if (s === lastSent || s.length > 8000) return; lastSent = s; dispatch.call(doc, new Ev(chan + "r", { detail: s })); };

  // The page's own light/dark switch: look again at what its colours are.
  let themeTimer = 0;
  const themed = new MO(() => { if (!on || !matching() || !loaded) return; never(themeTimer); themeTimer = later(() => { peekSoon(); measureSoon(); }, 60); });
  const watchTheme = () => { for (const el of [doc.documentElement, doc.body]) if (el) themed.observe(el, { attributes: true }); };

  // ---------------------------------------------------------------- start, change, stop
  let locked = null;
  const lock = () => { // Dark Reader leaves a page alone that says it looks after its own colours.
    if (!data.filter || !doc.head || (locked && locked.isConnected)) return;
    locked = doc.createElement("meta"); locked.name = "darkreader-lock"; doc.head.append(locked);
  };
  const colour = (slice) => {
    paint = true;
    if (matching()) roles = (matching().pages || [])[0] || null;
    map = mapper();
    flush(); lock();
    sweep(slice); run(tree(doc, false), slice);
    for (const r of roots) if (r !== doc) run(tree(r, false), slice);
    if (doc.body) peek();
    if (loaded) measureSoon();
  };
  /** The page's own text again, everywhere. */
  const uncolour = () => {
    paint = false; map = null;
    fill(vars, OFF); fill(base, "");
    for (const c of copies.values()) c.remove();
    copies.clear();
    for (const root of alive()) {
      for (const s of [...root.styleSheets, ...adopted(root)]) if (!ours.has(s)) { try { run(rules(s.cssRules, unstyle)); } catch (e) {} done.delete(s); }
      for (const el of root.querySelectorAll(WITH)) {
        if (el.style && el.hasAttribute("style")) unstyle(el.style);
        for (const a of ATTRS) { const v = el.getAttribute(a); if (v && v.includes("--rf")) el.setAttribute(a, restore(v)); }
      }
    }
    if (locked) locked.remove();
    locked = null;
    seen.clear(); wants.clear(); holders.clear(); legacy.clear(); masks.clear(); roles = null; count = 0; lastSent = "";
  };
  const start = (slice) => {
    on = true;
    wrapAll();
    for (const r of roots) { adopt(r, [...adopted(r)]); watch(r); }
    watchTheme(); shadows(doc);
    if (doc.body) bodySeen = true;
    if (data.filter) colour(slice); else flush();
    fill(own, (data.own && data.css) || ""); loadFace();
  };
  const stop = () => {
    hush();
    mo.disconnect(); themed.disconnect();
    if (paint) uncolour();
    for (const s of [look, own]) fill(s, "");
    on = false;
    later(() => { if (!on) for (const root of roots) adopt(root, [...adopted(root)]); }, 300);
  };
  const gist = (d) => stringify(d, (k, v) => k === "pages" ? undefined : v);
  let given = gist(data);
  const set = (d) => {
    const before = matching(), same = given === (given = gist(d)); data = unpack(d);
    if (d.off) { if (on) stop(); return; }
    if (!on) { start(true); return; }
    if (same) { lock(); return; } // Ark says it again once the page is open, in case this copy came too late
    hush();
    if (d.filter && !paint) colour(true);
    else if (!d.filter) { if (paint) uncolour(); flush(); }
    else if (matching() && !before) { roles = null; count = Math.min(count, 4); peek(); measureSoon(); } else { map = mapper(); flush(); }
    fill(own, (d.own && d.css) || ""); lock(); loadFace();
  };
  doc.addEventListener(chan, (e) => {
    e.preventDefault(); e.stopImmediatePropagation();
    try { const m = parse(e.detail); if (m.op === "set" && m.data.word === chan) set(m.data); } catch (x) {}
  }, true);

  if (!data.off) start(doc.readyState !== "loading");
  // While the page is still arriving, every frame looks for stylesheets that just came in.
  const arriving = () => {
    if (loaded) return;
    if (on && paint) { for (const s of doc.styleSheets) if (!done.has(s)) sheet(s); settle(); }
    raf(arriving);
  };
  raf(arriving);
  doc.addEventListener("load", (e) => { if (on && e.target && e.target.localName === "link") sweepSome([rootOf.call(e.target)]); }, true);
  doc.addEventListener("DOMContentLoaded", () => { if (!on) return; watchTheme(); lock(); sweep(); peek(); });
  window.addEventListener("load", () => {
    loaded = true;
    if (!on) return;
    sweep(); peek(); measureSoon();
    const n = doc.querySelectorAll("*").length;
    later(() => { if (on && doc.querySelectorAll("*").length > n * 1.3) measureSoon(); }, 3000);
  });
  window.addEventListener("pageshow", (e) => { if (e.persisted && on) { sweep(); measureSoon(); } });
})(window.__arkRestyle);
