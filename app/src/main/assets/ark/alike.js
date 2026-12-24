/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

// Customize site › Hide something: how alike two elements are, for hiding "all like this one". Derived from Zen Browser
// (https://github.com/zen-browser/desktop, MPL 2.0) by way of the restyle code of meowarex (https://git.cafe/meowarex).
// Seven steps from "its parent" to "anything with its first class". Null where a step has nothing to go by.
var arkGenerated = (c) => /\d{4,}|^(css|sc|jsx|emotion|svelte)-/i.test(c) || /^(is-|has-)?(active|open|opened|hover|hovered|focus|focused|selected|current|visible|hidden|show|shown|expanded|collapsed|disabled|loading|loaded)$/i.test(c);
var arkKind = (el) => el.localName + [...el.classList].filter(c => !arkGenerated(c)).slice(0, 3).map(c => "." + CSS.escape(c)).join("");
var arkAlike = (el, exact) => {
  const p = el.parentElement, root = (x) => !x || x === document.body || x === document.documentElement;
  const first = [...el.classList].find(c => !arkGenerated(c)), k = arkKind(el), up = root(p) ? null : p;
  return [
    up && exact(up),
    up ? exact(up) + " > " + k : "body > " + k,
    up && arkKind(up) + " > " + k,
    k,
    up && arkKind(up),
    up && exact(up) + " > *",
    first ? "." + CSS.escape(first) : null,
  ];
};
