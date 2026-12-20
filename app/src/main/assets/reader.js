/* Archivitos reader: runs inside the book's page (WebView). Everything is local; nothing here talks to the network. */
(function () {
  var R = window.__R = { page: 0, pages: 1, cfg: null, ready: false };
  var W = function () { return window.innerWidth; };
  var H = function () { return window.innerHeight; };
  var style = null, wrapTimer = null, autoRaf = 0, autoSpeed = 0, busy = false;

  var FONTS = {
    serif: "Georgia, 'Noto Serif', 'Droid Serif', serif",
    sans: "Roboto, 'Noto Sans', Arial, sans-serif",
    mono: "'Droid Sans Mono', 'Courier New', monospace",
    casual: "'Comic Neue', 'Comic Sans MS', casual, cursive",
    book: ""
  };

  function css(c) {
    var mh = c.mh, mv = c.mv, ff = FONTS[c.font] || "";
    var s = "";
    s += "html{background:transparent !important;-webkit-text-size-adjust:100% !important;}";
    s += "body{margin:0 !important;padding:" + mv + "px " + mh + "px !important;box-sizing:border-box !important;max-width:none !important;background:transparent !important;font-size:" + c.size + "px !important;" + (ff ? "font-family:" + ff + " !important;" : "") + "line-height:" + c.lh + " !important;word-wrap:break-word;overflow-wrap:break-word;}";
    s += "body,body *:not(img):not(svg):not(sup):not(sub){color:" + c.fg + " !important;background-color:transparent !important;}";
    s += "body p,body li,body div,body span,body td,body th,body blockquote,body dd,body dt,body a,body i,body b,body em,body strong,body pre{font-size:inherit !important;" + (ff ? "font-family:inherit !important;" : "") + "line-height:inherit !important;}";
    s += "body h1{font-size:1.7em !important;line-height:1.25 !important}body h2{font-size:1.4em !important;line-height:1.25 !important}body h3{font-size:1.2em !important;line-height:1.3 !important}body h4,body h5,body h6{font-size:1.05em !important}";
    s += "body p{margin-top:0 !important;margin-bottom:" + c.para + "em !important;" + (c.justify ? "text-align:justify !important;-webkit-hyphens:auto;hyphens:auto;" : "") + "}";
    s += "body a,body a *{color:" + c.link + " !important;text-decoration:underline}";
    s += "body img,body svg,body video{max-width:100% !important;max-height:" + (H() - 2 * mv) + "px !important;height:auto !important;width:auto;object-fit:contain;break-inside:avoid;-webkit-column-break-inside:avoid;}";
    s += "body table{max-width:100% !important;table-layout:auto;border-color:" + c.fg + " !important}body td,body th{border-color:" + c.fg + " !important;padding:2px 4px}";
    s += "body pre{white-space:pre-wrap !important}";
    s += "body span.__hl{border-radius:2px;-webkit-box-decoration-break:clone;box-decoration-break:clone}";
    s += "::selection{background:rgba(74,155,255,.45) !important}";
    if (c.mode === "paged") {
      s += "html{overflow:hidden !important;height:100% !important;}";
      s += "body{height:" + H() + "px !important;-webkit-column-width:" + (W() - 2 * mh) + "px !important;column-width:" + (W() - 2 * mh) + "px !important;-webkit-column-gap:" + (2 * mh) + "px !important;column-gap:" + (2 * mh) + "px !important;-webkit-column-fill:auto !important;column-fill:auto !important;overflow:visible !important;will-change:transform;}";
      s += "body h1,body h2,body h3,body h4{break-after:avoid;-webkit-column-break-after:avoid}";
    } else {
      s += "html{overflow-y:auto !important;overflow-x:hidden !important;}body{height:auto !important;}";
    }
    return s;
  }

  function ensureStyle() {
    if (!style) { style = document.createElement("style"); style.id = "__rs"; (document.head || document.documentElement).appendChild(style); }
    if (!document.querySelector('meta[name=viewport][data-r]')) {
      var m = document.createElement("meta"); m.name = "viewport"; m.content = "width=device-width,initial-scale=1"; m.setAttribute("data-r", "1");
      (document.head || document.documentElement).appendChild(m);
    }
  }

  function scrollEl() { return document.scrollingElement || document.documentElement; }

  function measure() {
    var b = document.body;
    if (R.cfg.mode === "paged") {
      b.style.transform = "none"; b.style.transition = "none"; b.style.opacity = "1";
      var sw = Math.max(b.scrollWidth, document.documentElement.scrollWidth);
      R.pages = Math.max(1, Math.ceil((sw - 2) / W()));
    } else {
      R.pages = 1;
    }
  }

  function place(p, anim) {
    var b = document.body, c = R.cfg;
    p = Math.max(0, Math.min(R.pages - 1, p));
    var prev = R.page; R.page = p;
    if (c.mode !== "paged") return;
    var tr = "translateX(" + (-p * W()) + "px)";
    if (!anim || anim === "none" || prev === p) { b.style.transition = "none"; b.style.transform = tr; b.style.opacity = "1"; return; }
    if (anim === "fade") {
      b.style.transition = "opacity .12s"; b.style.opacity = "0";
      setTimeout(function () { b.style.transition = "none"; b.style.transform = tr; void b.offsetWidth; b.style.transition = "opacity .16s"; b.style.opacity = "1"; }, 120);
    } else if (anim === "soft") {
      b.style.transition = "opacity .1s"; b.style.opacity = "0";
      var dir = p > prev ? 1 : -1;
      setTimeout(function () { b.style.transition = "none"; b.style.transform = "translateX(" + (-p * W() + dir * 24) + "px)"; void b.offsetWidth; b.style.transition = "transform .2s ease-out, opacity .2s"; b.style.transform = tr; b.style.opacity = "1"; }, 100);
    } else {
      b.style.transition = "transform .24s cubic-bezier(.2,.8,.2,1)"; b.style.transform = tr;
    }
  }

  R.fraction = function () {
    if (R.cfg.mode === "paged") return R.pages <= 1 ? 0 : R.page / (R.pages - 1);
    var s = scrollEl(), max = s.scrollHeight - H();
    return max <= 0 ? 0 : s.scrollTop / max;
  };

  R.setFraction = function (f, anim) {
    f = Math.max(0, Math.min(1, f));
    if (R.cfg.mode === "paged") place(Math.round(f * (R.pages - 1)), anim);
    else { var s = scrollEl(); s.scrollTop = f * Math.max(0, s.scrollHeight - H()); }
  };

  R.state = function () {
    return JSON.stringify({ page: R.page, pages: R.pages, frac: R.fraction(), mode: R.cfg.mode, h: scrollEl().scrollHeight, vh: H() });
  };

  R.apply = function (cfg, keep) {
    var f = R.ready && keep ? R.fraction() : 0;
    R.cfg = cfg;
    ensureStyle();
    style.textContent = css(cfg);
    if (cfg.mode !== "paged") { document.body.style.transform = ""; document.body.style.transition = ""; }
    measure();
    if (keep) R.setFraction(f, "none"); else { R.page = 0; if (cfg.mode === "paged") place(0, "none"); }
    R.ready = true;
    return R.state();
  };

  var relayoutTimer = 0;
  function relayout() {
    if (!R.cfg) return;
    var f = R.fraction();
    measure();
    R.setFraction(f, "none");
  }
  function lazyRelayout() { clearTimeout(relayoutTimer); relayoutTimer = setTimeout(relayout, 120); }

  R.init = function (cfg, start) {
    R.page = 0;
    R.apply(cfg, false);
    // images change the layout when they finish loading
    var imgs = document.images;
    for (var i = 0; i < imgs.length; i++) if (!imgs[i].complete) { imgs[i].addEventListener("load", lazyRelayout); imgs[i].addEventListener("error", lazyRelayout); }
    window.addEventListener("load", lazyRelayout);
    if (document.fonts && document.fonts.ready) document.fonts.ready.then(lazyRelayout);
    R.start(start);
    return R.state();
  };

  R.start = function (s) {
    if (!s) { R.setFraction(0, "none"); return; }
    if (s.anchor) { if (R.anchor(s.anchor, "none")) return; }
    if (s.frac !== undefined) R.setFraction(s.frac, "none");
  };

  R.anchor = function (id, anim) {
    var el = document.getElementById(id) || document.getElementsByName(id)[0];
    if (!el) return false;
    var r = el.getBoundingClientRect();
    if (R.cfg.mode === "paged") place(Math.floor((r.left + R.page * W() + 2) / W()), anim);
    else scrollEl().scrollTop = r.top + scrollEl().scrollTop - 8;
    return true;
  };

  // returns "ok", or "end"/"start" when the chapter has no more pages that way
  R.step = function (d) {
    if (R.cfg.mode === "paged") {
      var n = R.page + d;
      if (n < 0) return "start";
      if (n >= R.pages) return "end";
      place(n, R.cfg.anim);
      return "ok";
    }
    var s = scrollEl(), step = H() * 0.9;
    if (d > 0 && s.scrollTop + H() >= s.scrollHeight - 2) return "end";
    if (d < 0 && s.scrollTop <= 0) return "start";
    s.scrollTop = Math.max(0, s.scrollTop + d * step);
    return "ok";
  };

  // ----- text offsets, highlights -----
  function bodyLen(node, off) {
    var r = document.createRange();
    r.setStart(document.body, 0);
    r.setEnd(node, off);
    return r.toString().length;
  }

  function locate(pos) {
    var w = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT, null), n, acc = 0;
    while ((n = w.nextNode())) {
      var l = n.nodeValue.length;
      if (pos <= acc + l) return { node: n, off: pos - acc };
      acc += l;
    }
    return null;
  }

  function rangeOf(start, end) {
    var a = locate(start), b = locate(end);
    if (!a || !b) return null;
    var r = document.createRange();
    r.setStart(a.node, a.off); r.setEnd(b.node, b.off);
    return r;
  }

  R.selection = function () {
    var s = window.getSelection();
    if (!s || s.rangeCount === 0 || s.isCollapsed) return "";
    var r = s.getRangeAt(0);
    var text = s.toString();
    var st = bodyLen(r.startContainer, r.startOffset);
    return JSON.stringify({ text: text, start: st, end: st + r.toString().length });
  };

  R.clearSelection = function () { var s = window.getSelection(); if (s) s.removeAllRanges(); };

  function wrap(range, id, color) {
    // wrap each text node piece separately so that elements are never broken
    var nodes = [], w = document.createTreeWalker(range.commonAncestorContainer.nodeType === 3 ? range.commonAncestorContainer.parentNode : range.commonAncestorContainer, NodeFilter.SHOW_TEXT, null), n;
    while ((n = w.nextNode())) { if (range.intersectsNode(n)) nodes.push(n); }
    for (var i = 0; i < nodes.length; i++) {
      var node = nodes[i], so = node === range.startContainer ? range.startOffset : 0, eo = node === range.endContainer ? range.endOffset : node.nodeValue.length;
      if (eo <= so) continue;
      if (!node.nodeValue.slice(so, eo).trim() && node.parentNode.closest && node.parentNode.closest("table,tr,ul,ol")) continue;
      var rr = document.createRange(); rr.setStart(node, so); rr.setEnd(node, eo);
      var sp = document.createElement("span");
      sp.className = "__hl"; sp.setAttribute("data-id", id);
      sp.style.setProperty("background-color", color, "important");
      rr.surroundContents(sp);
    }
  }

  R.addHl = function (list) {
    for (var i = 0; i < list.length; i++) {
      var h = list[i], r = rangeOf(h.start, h.end);
      if (r) wrap(r, h.id, h.color);
    }
    relayout();
  };

  R.removeHl = function (id) {
    var els = document.querySelectorAll('span.__hl[data-id="' + id + '"]');
    for (var i = 0; i < els.length; i++) {
      var e = els[i], p = e.parentNode;
      while (e.firstChild) p.insertBefore(e.firstChild, e);
      p.removeChild(e); p.normalize();
    }
    relayout();
  };

  R.colorHl = function (id, color) {
    var els = document.querySelectorAll('span.__hl[data-id="' + id + '"]');
    for (var i = 0; i < els.length; i++) els[i].style.setProperty("background-color", color, "important");
  };

  R.hit = function (x, y) {
    var el = document.elementFromPoint(x, y);
    if (!el) return "";
    var h = el.closest ? el.closest("span.__hl") : null;
    if (h) return "H:" + h.getAttribute("data-id");
    if (el.closest && el.closest("a[href]")) return "L";
    return "";
  };

  // ----- search -----
  function rx(q) {
    var words = q.trim().split(/\s+/).map(function (w) { return w.replace(/[.*+?^${}()|[\]\\]/g, "\\$&"); });
    return new RegExp(words.join("\\s+"), "gi");
  }

  R.find = function (q, nth) {
    var text = document.body.textContent, re = rx(q), m, i = 0, first = null, hit = null;
    while ((m = re.exec(text))) {
      if (!first) first = m;
      if (i === nth) { hit = m; break; }
      i++;
      if (m[0].length === 0) re.lastIndex++;
    }
    hit = hit || first;
    if (!hit) return false;
    var r = rangeOf(hit.index, hit.index + hit[0].length);
    if (!r) return false;
    var rect = r.getClientRects()[0] || r.getBoundingClientRect();
    if (R.cfg.mode === "paged") place(Math.floor((rect.left + R.page * W() + 2) / W()), "none");
    else scrollEl().scrollTop = rect.top + scrollEl().scrollTop - H() / 3;
    var s = window.getSelection(); s.removeAllRanges(); s.addRange(r);
    return true;
  };

  function reveal(el) {
    var r = el.getBoundingClientRect();
    if (R.cfg.mode === "paged") place(Math.floor((r.left + R.page * W() + 2) / W()), "none");
    else scrollEl().scrollTop = r.top + scrollEl().scrollTop - H() / 3;
  }
  R.showHl = function (id) { var e = document.querySelector('span.__hl[data-id="' + id + '"]'); if (!e) return false; reveal(e); return true; };
  R.show = function (page, y) { if (R.cfg.mode === "paged") place(page, "none"); else scrollEl().scrollTop = Math.max(0, y - 20); };

  R.count = function (q) { var m = document.body.textContent.match(rx(q)); return m ? m.length : 0; };

  // ----- reading aloud: paragraphs with the page where each starts -----
  R.tts = function () {
    var out = [], w = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT, null), n, block = null, buf = "", first = null;
    function flush() {
      var t = buf.replace(/\s+/g, " ").trim();
      if (t.length > 0 && first) {
        var r = document.createRange(); r.selectNodeContents(first);
        var rect = r.getClientRects()[0] || r.getBoundingClientRect();
        var pg = R.cfg.mode === "paged" ? Math.floor((rect.left + R.page * W() + 2) / W()) : Math.max(0, Math.round((rect.top + scrollEl().scrollTop) / Math.max(1, H())));
        out.push([pg, t, R.cfg.mode === "paged" ? 0 : rect.top + scrollEl().scrollTop]);
      }
      buf = ""; first = null;
    }
    function blockOf(node) {
      var e = node.parentNode;
      while (e && e !== document.body) {
        var d = window.getComputedStyle(e).display;
        if (d === "block" || d === "list-item" || d === "table-cell" || d === "flex") return e;
        e = e.parentNode;
      }
      return document.body;
    }
    while ((n = w.nextNode())) {
      var pe = n.parentNode.nodeName;
      if (pe === "SCRIPT" || pe === "STYLE") continue;
      var b = blockOf(n);
      if (b !== block) { flush(); block = b; }
      if (!first && n.nodeValue.trim()) first = n;
      buf += n.nodeValue;
    }
    flush();
    return JSON.stringify(out);
  };

  R.headings = function () {
    var hs = document.querySelectorAll("h1,h2,h3"), out = [];
    for (var i = 0; i < hs.length; i++) {
      var h = hs[i], t = h.textContent.replace(/\s+/g, " ").trim();
      if (!t) continue;
      if (!h.id) h.id = "__h" + i;
      out.push({ t: t, id: h.id, l: parseInt(h.tagName.charAt(1), 10) - 1 });
    }
    return JSON.stringify(out);
  };

  // text at the start of the visible area (bookmarks)
  R.excerpt = function () {
    var w = document.createTreeWalker(document.body, NodeFilter.SHOW_TEXT, null), n;
    while ((n = w.nextNode())) {
      if (!n.nodeValue.trim()) continue;
      var r = document.createRange(); r.selectNodeContents(n);
      var rc = r.getClientRects();
      for (var i = 0; i < rc.length; i++) {
        var x = rc[i];
        if (x.width > 0 && x.right > 0 && x.left < W() && x.bottom > 0 && x.top < H()) {
          var t = n.nodeValue.replace(/\s+/g, " ").trim();
          if (t.length < 25) { var nx = w.nextNode(); if (nx) t += " " + nx.nodeValue.replace(/\s+/g, " ").trim(); }
          return t.substring(0, 110);
        }
      }
    }
    return "";
  };

  R.auto = function (pxPerSec) {
    autoSpeed = pxPerSec;
    cancelAnimationFrame(autoRaf);
    if (!pxPerSec || R.cfg.mode === "paged") return;
    var last = 0, acc = 0;
    function tick(t) {
      if (!autoSpeed) return;
      if (last) { acc += (t - last) / 1000 * autoSpeed; var d = Math.floor(acc); if (d >= 1) { scrollEl().scrollTop += d; acc -= d; } }
      last = t;
      autoRaf = requestAnimationFrame(tick);
    }
    autoRaf = requestAnimationFrame(tick);
  };
  R.atEnd = function () { var s = scrollEl(); return R.cfg.mode === "paged" ? R.page >= R.pages - 1 : s.scrollTop + H() >= s.scrollHeight - 2; };

  window.addEventListener("resize", function () { clearTimeout(relayoutTimer); relayoutTimer = setTimeout(function () { if (R.cfg) R.apply(R.cfg, true); }, 150); });
})();
