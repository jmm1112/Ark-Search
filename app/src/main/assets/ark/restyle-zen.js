/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

// Customize site: the tint and brightness-inversion maths. Derived from Zen Browser (https://github.com/zen-browser/desktop, MPL 2.0) by way of the restyle
// code of meowarex (https://git.cafe/meowarex).
((R) => {
  "use strict";
  if (!R) return;
  const clamp = (v, a, b) => Math.min(b, Math.max(a, v));
  const lin = (c) => { c /= 255; return c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4); };
  const gam = (c) => 255 * (c <= 0.0031308 ? 12.92 * c : 1.055 * Math.pow(c, 1 / 2.4) - 0.055);
  const toLab = ([r, g, b]) => {
    r = lin(r); g = lin(g); b = lin(b);
    const l = Math.cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b);
    const m = Math.cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b);
    const s = Math.cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b);
    return [0.2104542553 * l + 0.793617785 * m - 0.0040720468 * s, 1.9779984951 * l - 2.428592205 * m + 0.4505937099 * s, 0.0259040371 * l + 0.7827717662 * m - 0.808675766 * s];
  };
  const fromLab = ([L, a, b]) => {
    const l = (L + 0.3963377774 * a + 0.2158037573 * b) ** 3, m = (L - 0.1055613458 * a - 0.0638541728 * b) ** 3, s = (L - 0.0894841775 * a - 1.291485548 * b) ** 3;
    return [4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s, -1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s, -0.0041960863 * l - 0.7034186147 * m + 1.707614701 * s]
      .map(c => clamp(Math.round(gam(c)), 0, 255));
  };
  const hsl = (h, s, l) => {
    h = ((h % 360) + 360) % 360; s = clamp(s, 0, 1); l = clamp(l, 0, 1);
    const f = (n) => { const k = (n + h / 30) % 12; return 255 * (l - s * Math.min(l, 1 - l) * Math.max(-1, Math.min(k - 3, 9 - k, 1))); };
    return [f(0), f(8), f(4)].map(Math.round);
  };

  // m: { hue, delta, saturation, brightness, strength, tint, invert }
  const tinter = (m) => {
    const f = clamp(m.strength, 0, 1);
    const s = 1 - m.saturation, l = 0.1 + 0.9 * m.brightness;
    const A1 = toLab(hsl(m.hue, s, l)), A2 = toLab(hsl(m.hue + m.delta, s, l));
    const hw = clamp(0.5 - 0.45 * f, 0.05, 0.5), ang = f * f / 4, cos = Math.cos(ang), sin = Math.sin(ang);
    const n = (v) => +v.toFixed(5);
    return {
      map(rgb) {
        let out = rgb;
        if (m.tint) {
          const [L, a, b] = toLab(rgb);
          let t = clamp((L - (0.5 - hw)) / (2 * hw), 0, 1); t = t * t * (3 - 2 * t);
          const x = a + ((A1[1] + (A2[1] - A1[1]) * t) - a) * f, y = b + ((A1[2] + (A2[2] - A1[2]) * t) - b) * f;
          const d = A1[0] - L, sg = d > 0 ? -sin : sin;
          out = fromLab([L + d * f * f / 2, x * cos - y * sg, x * sg + y * cos]);
        }
        if (m.invert) {
          const sum = 255 - Math.max(...out) - Math.min(...out);
          out = out.map(c => c + sum);
          if (0.2126 * out[0] + 0.7152 * out[1] + 0.0722 * out[2] <= 127) out = out.map(c => 15 + c * 240 / 255);
          out = out.map(c => clamp(Math.round(c), 0, 255));
        }
        return out;
      },
      // The same maths for the engine to do itself, on colours no script can read.
      formulas() {
        const o = { l: "l", a: "a", b: "b", r: "r", g: "g", u: "b" };
        if (m.tint) {
          const q = `clamp(0,(l - ${n(0.5 - hw)})/${n(2 * hw)},1)`, t = `(${q}*${q}*(3 - 2*${q}))`;
          const x = `(a*${n(1 - f)} + ${n(f)}*(${n(A1[1])} + ${n(A2[1] - A1[1])}*${t}))`;
          const y = `(b*${n(1 - f)} + ${n(f)}*(${n(A1[2])} + ${n(A2[2] - A1[2])}*${t}))`;
          const sg = `(${n(sin)}*clamp(-1,(l - ${n(A1[0])})*1000,1))`;
          o.l = `calc(l + (${n(A1[0])} - l)*${n(f * f / 2)})`;
          o.a = `calc(${x}*${n(cos)} - ${y}*${sg})`; o.b = `calc(${x}*${sg} + ${y}*${n(cos)})`;
        }
        if (m.invert) {
          const inv = (c) => `(255 - max(r,g,b) - min(r,g,b) + ${c})`;
          const low = `clamp(0,(127.5 - 0.2126*${inv("r")} - 0.7152*${inv("g")} - 0.0722*${inv("b")})*1000,1)`;
          const ch = (c) => `calc(${inv(c)} + ${low}*(15 - ${inv(c)}*${n(15 / 255)}))`;
          o.r = ch("r"); o.g = ch("g"); o.u = ch("b");
        }
        return o;
      },
      dark: null,
    };
  };

  Object.assign(R, { clamp, toLab, fromLab, hsl, tinter });
})(typeof window === "undefined" ? globalThis.__arkRestyle : window.__arkRestyle);
