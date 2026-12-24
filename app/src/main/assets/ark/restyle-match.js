// Customize site, "Match Ark": from what a page's colours are for (its ground, text, surfaces, accent) to what each
// becomes in Ark's theme. Pure maths, no page access: tools/restyle/test.js checks it.
((R) => {
  "use strict";
  if (!R) return;
  const { clamp, toLab, fromLab } = R;
  const c01 = (v) => clamp(v, 0, 1), mix = (a, b, t) => a.map((v, i) => v + (b[i] - v) * t);
  const rgb = (h) => [0, 2, 4].map(i => parseInt(h.substr(i, 2), 16));
  const hex = (c) => c.map(v => Math.round(v).toString(16).padStart(2, "0")).join("");
  const lab = (h) => toLab(typeof h === "string" ? rgb(h) : h);
  const chroma = (c) => Math.hypot(c[1], c[2]);
  const coloured = (L, C) => { const k = clamp(0.05 - (L - 0.8) * 0.21, 0.008, 0.05); return c01((C - k) / (0.6 * k)); };
  /** How far from grey [c] is, next to [ground]: a cream page has cream greys. */
  const colouredNear = (c, ground) => Math.min(coloured(c[0], chroma(c)), coloured(c[0], Math.hypot(c[1] - ground[1], c[2] - ground[2])));
  const lum = (c) => { const [r, g, b] = c.map(v => { v /= 255; return v <= 0.04045 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4); }); return 0.2126 * r + 0.7152 * g + 0.0722 * b; };
  const contrast = (a, b) => { const x = lum(a), y = lum(b); return (Math.max(x, y) + 0.05) / (Math.min(x, y) + 0.05); };

  /** What can be told from the page's background alone, until it has been measured. */
  const guess = (canvas) => {
    const dark = lab(canvas)[0] < 0.5;
    return { canvas, ground: canvas, text: dark ? "eeeeee" : "1c1c1c", dark, quiet: null, surfaces: [], line: null, accent: null, pairs: [] };
  };

  const plan = (roles, app, opt) => {
    const strength = opt.strength == null ? 1 : opt.strength, colours = opt.colours == null ? 1 : opt.colours;
    const ground = lab(roles.ground), G = ground[0];
    const text = roles.text ? lab(roles.text) : null;
    const dark = text ? text[0] > G : G < 0.5, way = dark ? 1 : -1;
    const turned = dark === !!app.light;
    const up = dark ? 1 - G : G, down = 1 - up;
    const dist = (h) => (lab(h)[0] - G) * way;
    const A = {
      ground: lab(app.ground), raised: app.raised.map(lab), lifted: (app.lifted.length ? app.lifted : app.raised).map(lab),
      line: app.line.map(lab), text: app.text.map(lab), accent: lab(app.accent),
    };
    const extreme = app.light ? [0, 0, 0] : [1, 0, 0];
    const beyond = mix(A.text[0], extreme, 0.4);
    const dText = Math.max(0.3, text ? dist(roles.text) : 0);
    const dQuiet = roles.quiet ? Math.max(0.02, dist(roles.quiet)) : 0.55 * dText;
    const dLine = roles.line ? Math.max(0.015, Math.abs(dist(roles.line))) : 0.1;

    const away = roles.surfaces.map(dist).filter(d => d < 0).sort((a, b) => b - a), toward = roles.surfaces.map(dist).filter(d => d >= 0).sort((a, b) => a - b);
    const spread = (n, steps) => Array.from({ length: n }, (_, i) => clamp(Math.round((i + 1) * (steps + 1) / (n + 1)) - 1, 0, steps - 1));
    const top = A.raised.length - 1;
    const surf = [[0, A.ground]];
    let dTop;
    if (toward.length) {
      const at = spread(toward.length, A.raised.length);
      toward.forEach((d, i) => surf.push([d, A.raised[at[i]]]));
      const last = toward[toward.length - 1];
      dTop = last + (at[at.length - 1] === top ? 0 : Math.max(0.06, 0.2 - last));
    } else { surf.push([0.07, A.raised[top >> 1]]); dTop = 0.22; }
    const upTop = [dTop, A.raised[top]];
    const lifts = spread(away.length, A.lifted.length);
    away.forEach((d, i) => surf.push([d, A.lifted[lifts[i]]]));
    const floor = [-down, A.lifted[away.length ? A.lifted.length - 1 : 0]];

    // Straight lines between points, in Oklab. Of two points at the same place the first wins.
    const curve = (points) => {
      const p = [];
      for (const x of points) if (!p.some(y => Math.abs(y[0] - x[0]) < 0.002)) p.push(x);
      return p.sort((a, b) => a[0] - b[0]);
    };
    const at = (p, d) => {
      if (d <= p[0][0]) return p[0][1];
      for (let i = 1; i < p.length; i++) if (d <= p[i][0]) return mix(p[i - 1][1], p[i][1], (d - p[i - 1][0]) / (p[i][0] - p[i - 1][0]));
      return p[p.length - 1][1];
    };
    const [main, muted, dim] = A.text;
    const curves = {
      b: curve([...surf, upTop, ...(turned ? [[up, mix(A.raised[top], main, 0.1)]] : [[Math.max(dText, dTop + 0.1), main], [up, beyond]]), floor]),
      t: curve([[dText, main], [dQuiet, muted], [up, beyond], ...(turned
        ? [[Math.min(0.6 * dQuiet, 0.22), dim], [0.03, main], [-down, main]]
        : [[0, A.ground], [-down, app.light ? [1, 0, 0] : [0, 0, 0]]])]),
      l: curve([[0, A.ground], [dLine, A.line[0]], [-dLine, A.line[0]], [dLine + 0.12, A.line[1]], [-dLine - 0.12, A.line[1]], [up, turned ? dim : beyond], [-down, turned ? dim : beyond]]
        .filter(x => x[0] <= up + 1e-6 && x[0] >= -down - 1e-6)),
      u: curve([...surf, upTop, [dText, main], [Math.max(dQuiet, dTop + 0.05), muted], [up, beyond], floor]),
    };
    curves.s = curves.l;

    const pa = roles.accent ? lab(roles.accent) : null, paC = pa ? chroma(pa) : 0;
    // Ark's accent as a background: in a dark theme, as light as white text on it allows.
    const whiteOn = (L) => contrast(fromLab([L, A.accent[1], A.accent[2]]), [255, 255, 255]) >= 4.5;
    const K = [...A.accent];
    if (!app.light) for (let i = 0; i < 200; i++) {
      const lo = A.accent[0] - i * 0.005, hi = A.accent[0] + i * 0.005;
      if (whiteOn(lo)) { K[0] = lo; break; }
      if (hi < 1 && whiteOn(hi)) { K[0] = hi; break; }
    }

    const ownL = (L, use) => use === "t"
      ? (!turned ? L : !app.light ? (L < 0.72 ? clamp(0.72 + (0.5 - L) * 0.35, 0.62, 0.9) : L) : (L > 0.48 ? clamp(0.48 + (0.72 - L) * 0.35, 0.3, 0.55) : L))
      : (!turned ? L : !app.light ? Math.min(L, 0.54) : Math.max(L, 0.72));

    const raw = (use, c, alpha) => {
      const o = toLab(c), C = chroma(o), col = colouredNear(o, ground), grey = col <= 0.5;
      let curveOf = use;
      if (grey && use === "s" && (o[0] < 0.4 || !turned)) return o;
      if (grey && use === "b" && alpha < 0.9) {
        if (alpha < 0.35) curveOf = "u"; else if (o[0] < 0.3) return o;
      }
      const g = at(curves[curveOf], (o[0] - G) * way);
      if (col <= 0 && strength === 1) return g;
      const S = ownL(o[0], use), v = use === "t" ? 1 : c01(C / 0.12);
      const room = S < o[0] ? S / o[0] : S > o[0] ? Math.min(1, 1.5 * (1 - S) / (1 - o[0])) : 1;
      const own = [g[0] + (S - g[0]) * v, o[1] * room * colours, o[2] * room * colours];
      let out = own;
      if (pa && paC > 0.02 && C > 0.001) {
        const kin = c01(((o[1] * pa[1] + o[2] * pa[2]) / (C * paC) - 0.7071) / 0.1992);
        if (kin > 0) {
          const pale = c01(C / Math.max(0.03, paC)), step = o[0] - pa[0];
          let that;
          if (use === "t") that = [A.accent[0] + clamp(turned ? -step : step, -0.15, 0.15), A.accent[1] * pale, A.accent[2] * pale];
          else {
            const s = c01(K[0] + clamp(step, -0.25, 0.12)), q = Math.pow(pale, 0.7);
            that = [g[0] + ((pale < 0.5 ? Math.min(s, K[0]) : s) - g[0]) * pale, K[1] * q, K[2] * q];
          }
          out = mix(own, that, kin);
        }
      }
      const full = mix(g, out, col);
      return strength === 1 ? full : mix(turned ? own : o, full, strength);
    };

    // Contrast: every measured pair must stay readable.
    const fixed = new Map(), key = (use, h, a) => use + h + (a < 1 ? "_" + Math.round(a * 1000) : "");
    const get = (use, c, a) => fixed.get(key(use, hex(c), a)) || fromLab(raw(use, c, a));
    const nearest = (c, ok) => {
      const o = toLab(c);
      for (let i = 0; i <= 200; i++) for (const s of i ? [1, -1] : [1]) {
        const L = o[0] + s * i * 0.005;
        if (L < 0 || L > 1) continue;
        const q = fromLab([L, o[1], o[2]]);
        if (ok(q)) return q;
      }
      return null;
    };
    const groups = new Map();
    for (const [t, b, type] of roles.pairs) {
      const [th, ta] = t.split("_"), k = t + (type === 2 ? "l" : "t");
      if (!groups.has(k)) groups.set(k, { use: type === 2 ? "l" : "t", h: th, a: ta ? ta / 1000 : 1, on: [] });
      groups.get(k).on.push([b, type ? 3 : 4.5]);
    }
    const over = (c, a, b) => a >= 1 ? c : c.map((v, i) => v * a + b[i] * (1 - a));
    const groundNow = rgb(app.ground);
    for (let round = 0; round < 2; round++) for (const g of groups.values()) {
      const c = rgb(g.h), now = get(g.use, c, g.a);
      const hold = g.use === "t" && (turned ? g.on.some(([b]) => b === roles.ground) : g.h === roles.text);
      const passes = (q) => g.on.every(([b, need]) => { const x = get("b", rgb(b), 1); return contrast(over(q, g.a, x), x) >= need; }) && (!hold || contrast(over(q, g.a, groundNow), groundNow) >= 4.5);
      if (passes(now)) continue;
      let q = nearest(now, passes);
      // A text colour only moves so far for the sake of a coloured background: past that the background gives way,
      // or every link would wash out for one pale badge.
      const tinted = ([b]) => colouredNear(lab(b), ground) > 0.5, far = q && toLab(q)[0] - toLab(now)[0];
      let start = now;
      if (q && Math.abs(far) > 0.045 && g.on.some(tinted)) {
        const o = toLab(now), x = fromLab([o[0] + Math.sign(far) * 0.04, o[1], o[2]]);
        const rest = (c) => g.on.every((e) => { if (tinted(e)) return true; const y = get("b", rgb(e[0]), 1); return contrast(over(c, g.a, y), y) >= e[1]; }) && (!hold || contrast(over(c, g.a, groundNow), groundNow) >= 4.5);
        if (rest(x)) { start = x; q = null; }
      }
      if (q) { fixed.set(key(g.use, g.h, g.a), q); continue; }
      // No single lightness works on all of them: move the coloured backgrounds instead, the accent last.
      const base = g.on.some(([b]) => b === roles.ground) ? nearest(start, (x) => contrast(x, get("b", rgb(roles.ground), 1)) >= 4.5) || start : start;
      fixed.set(key(g.use, g.h, g.a), base);
      for (const [b, need] of [...g.on].sort((x, y) => (x[0] === roles.accent) - (y[0] === roles.accent))) {
        const bg = rgb(b);
        if (colouredNear(toLab(bg), ground) <= 0.5) continue;
        const was = get("b", bg, 1), ok = (x) => contrast(over(base, g.a, x), x) >= need;
        if (!ok(was)) { const x = nearest(was, ok); if (x) fixed.set(key("b", b, 1), x); }
      }
    }

    const n = (v) => +v.toFixed(5);
    const css = (p, i) => {
      const d = way > 0 ? `(l - ${n(G)})` : `(${n(G)} - l)`;
      let s = `(${n(p[0][1][i])}`;
      for (let k = 1; k < p.length; k++) {
        const run = p[k][0] - p[k - 1][0], slope = (p[k][1][i] - p[k - 1][1][i]) / run;
        if (Math.abs(slope) > 1e-4) s += ` + ${n(slope)}*clamp(0,${d} - ${n(p[k - 1][0])},${n(run)})`;
      }
      return s + ")";
    };
    return {
      map: (use, c, a) => get(use, c, a == null ? 1 : a),
      formulas(use) {
        const p = curves[use], w = "clamp(0,(hypot(a,b) - .05)*25,1)";
        const S = use === "t"
          ? (!turned ? "l" : !app.light ? "max(l,clamp(.62,.72 + (.5 - l)*.35,.9))" : "min(l,clamp(.3,.48 + (.72 - l)*.35,.55))")
          : (!turned ? "l" : !app.light ? "min(l,.54)" : "max(l,.72)");
        return {
          l: `calc(${css(p, 0)}*(1 - ${w}) + ${S}*${w})`,
          a: `calc(${css(p, 1)}*(1 - ${w}) + a*${n(colours)}*${w})`,
          b: `calc(${css(p, 2)}*(1 - ${w}) + b*${n(colours)}*${w})`, r: "r", g: "g", u: "b",
        };
      },
      dark: !app.light, turned,
    };
  };

  Object.assign(R, { plan, guess, contrast, colouredNear, chroma, lab, hexOf: hex, rgbOf: rgb });
})(typeof window === "undefined" ? globalThis.__arkRestyle : window.__arkRestyle);
