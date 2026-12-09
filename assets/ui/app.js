/* ===== 寻地 GeoSeek · 界面层 v2 ===== */
(function (G) {
  'use strict';
  var T = G.Tools, SP = G.SystemPrompt, AG = G.Agent, I = G.Icons;

  var S = {
    imgDataUrl: '', imgB64: '', thumbDataUrl: '',
    exif: {}, lines: [], gallery: [], pins: [], running: false,
    result: null, variantIndex: 0, kwBase: '', dyPage: 0, startedAt: 0,
    round: 0, toolCount: 0, traceOpen: false, page: 'photo',
    thought: '', sessionId: ''
  };
  var CFG_KEY = 'geoseek.cfg.v1';
  var HIST_KEY = 'geoseek.history.v1';
  var cfg = loadCfg();

  function loadHistory() {
    try { var a = JSON.parse(localStorage.getItem(HIST_KEY) || '[]'); return Array.isArray(a) ? a : []; }
    catch (e) { return []; }
  }
  function saveHistory(h) {
    try { localStorage.setItem(HIST_KEY, JSON.stringify(h.slice(0, 20))); } catch (e) {}
  }
  // 把当前会话写进本地历史：图片(缩略图)+完整思考+轨迹+结论，切页/重启都还在
  function saveSession() {
    if (!S.imgB64 && !S.imgDataUrl) return;
    var h = loadHistory();
    var nm = (G.Models.list.filter(function (m) { return m.id === cfg.model; })[0] || {}).name || cfg.model;
    var rec = {
      id: S.sessionId || ('s' + Date.now()), at: S.startedAt || Date.now(),
      img: S.thumbDataUrl || S.imgDataUrl || '', model: nm,
      lines: (S.lines || []).slice(), thought: S.thought || '',
      result: S.result || null, pins: (S.pins || []).slice(),
      gallery: (S.gallery || []).slice(0, 21)
    };
    var idx = -1;
    h.forEach(function (x, k) { if (x.id === rec.id) idx = k; });
    if (idx >= 0) h[idx] = rec; else h.unshift(rec);
    saveHistory(h);
    S.sessionId = rec.id;
  }

  function $(s) { return document.querySelector(s); }
  function el(t, c, txt) {
    var e = document.createElement(t);
    if (c) e.className = c;
    if (txt !== undefined && txt !== null) e.textContent = txt;
    return e;
  }
  function icon(name, size) {
    var w = document.createElement('span');
    w.style.display = 'inline-flex';
    w.style.alignItems = 'center';
    w.innerHTML = I.svg(name, size);
    return w;
  }
  function toast(msg) {
    var t = $('#toast');
    if (!t) { t = el('div', 'toast'); t.id = 'toast'; document.body.appendChild(t); }
    t.textContent = msg; t.classList.add('on');
    clearTimeout(t._h); t._h = setTimeout(function () { t.classList.remove('on'); }, 2200);
  }
  function pad(n) { return n < 10 ? '0' + n : '' + n; }
  function esc(s) { return String(s).replace(/[<>&"]/g, function (c) { return ({ '<': '&lt;', '>': '&gt;', '&': '&amp;', '"': '&quot;' })[c]; }); }

  var DEFAULT_CFG = {
    protocol: 'xdpool', model: 'hy4std',
    maxRounds: 10, extraPrompt: '', depth: 'normal'
  };
  function loadCfg() {
    try { return Object.assign({}, DEFAULT_CFG, JSON.parse(localStorage.getItem(CFG_KEY) || '{}')); }
    catch (e) { return Object.assign({}, DEFAULT_CFG); }
  }
  function saveCfg(c) { cfg = c; try { localStorage.setItem(CFG_KEY, JSON.stringify(c)); } catch (e) {} }

  /* ================= 骨架 ================= */
  function render() {
    var app = $('#app');
    app.innerHTML = '';
    app.appendChild(header());

    var main = el('div');
    main.id = 'main';
    app.appendChild(main);

    if (S.page === 'history') { renderHistory(main); app.appendChild(tabbar()); return; }
    if (S.page === 'settings') { renderSettings(main, true); app.appendChild(tabbar()); return; }

    // 模型和思考深度始终在推理页顶部，选图后依然可调
    main.appendChild(modelBar());
    if (!S.imgDataUrl) {
      main.appendChild(uploadCard());
      main.appendChild(prefCard());
      main.appendChild(howCard());
    } else {
      main.appendChild(imageCard());
      if (S.result) {
        main.appendChild(resultCard(S.result));
        main.appendChild(actionCard());
        if (S.gallery.length) main.appendChild(galleryCard());
        if (S.lines.length) main.appendChild(streamCard());
      } else {
        main.appendChild(actionCard());
        if (S.lines.length || S.running) main.appendChild(streamCard());
        if (S.gallery.length) main.appendChild(galleryCard());
      }
      main.appendChild(prefCard());
    }
    app.appendChild(foot());
    app.appendChild(tabbar());
  }

  /* ---------- 底部三页导航 ---------- */
  var TABS = [['photo','推理','target'],['history','历史','clock'],['settings','设置','sliders']];

  function tabbar() {
    var wrap = el('div', 'tabdock');
    var b = el('div', 'tabbar');
    var ind = el('div', 'tab-ind');
    var pages = TABS.map(function (t) { return t[0]; });
    var n = TABS.length;
    var cur = Math.max(0, pages.indexOf(S.page));

    // 滑块按「导航条内部宽度」精确定位，绝不越界
    function place(i) {
      ind.style.width = 'calc((100% - 10px) / ' + n + ')';
      ind.style.left = 'calc(5px + ' + i + ' * (100% - 10px) / ' + n + ')';
    }

    TABS.forEach(function (t, i) {
      var x = el('button', 'tab' + (S.page === t[0] ? ' on' : ''));
      x.dataset.page = t[0];
      x.appendChild(icon(t[2], 19));
      x.appendChild(el('span', '', t[1]));
      x.onclick = function () { setPage(t[0]); };
      b.appendChild(x);
    });
    place(cur);
    b.appendChild(ind);
    wrap.appendChild(b);
    return wrap;
  }

  // 全局左右滑动切页（整屏都可滑，不限于导航条那一小块）
  var _sx = 0, _sy = 0, _st = 0, _swipeActive = false;
  document.addEventListener('touchstart', function (e) {
    if (document.querySelector('.sheet.on')) return; // 弹层打开时不切页
    if (e.touches.length !== 1) return;
    var t0 = e.touches[0];
    _sx = t0.clientX; _sy = t0.clientY; _st = Date.now(); _swipeActive = true;
    // 横向可滚动区（平台行等）内不触发切页
    if (t0.target && t0.target.closest && t0.target.closest('.tools')) _swipeActive = false;
  }, { passive: true });
  document.addEventListener('touchend', function (e) {
    if (!_swipeActive) return; _swipeActive = false;
    if (Date.now() - _st > 900) return; // 太长不算滑动
    var t0 = e.changedTouches[0];
    var dx = t0.clientX - _sx, dy = t0.clientY - _sy;
    if (Math.abs(dx) > 55 && Math.abs(dx) > Math.abs(dy) * 1.5) {
      var order = ['photo', 'history', 'settings'];
      var i = order.indexOf(S.page);
      if (i < 0) return;
      var nx = dx < 0 ? Math.min(order.length - 1, i + 1) : Math.max(0, i - 1);
      if (nx !== i) setPage(order[nx]);
    }
  }, { passive: true });

  function setPage(p) {
    if (S.page === p) return;
    S.page = p;
    render();
    window.scrollTo(0, 0);
  }

  // 返回键统一入口：Java 侧 onBackPressed 会调它。
  // 依次收起弹层 → 回到推理页；都没有则回 false 让 Java 走"双击退出"。
  window.__geoseekBack = function () {
    var sheets = document.querySelectorAll('.sheet.on');
    if (sheets.length) {
      sheets.forEach(function (x) { x.remove(); });
      return true;
    }
    if (S.traceOpen) { S.traceOpen = false; render(); return true; }
    if (S.page !== 'photo') { setPage('photo'); return true; }
    return false;
  };

  /* ---------- 推理页顶部的本次模型选择 ---------- */
  function modelBar() {
    var M = G.Models;
    var w = el('div', 'modelbar');
    var cur = M.list.filter(function (m) { return m.id === cfg.model; })[0] || M.list[0];

    var left = el('button', 'mb-btn');
    left.appendChild(icon('chip', 15));
    left.appendChild(el('span', '', cur.name));
    if (cur.free) left.appendChild(el('em', 'free-tag', '免费'));
    left.onclick = function () { openModelSheet(); };

    var r = el('button', 'mb-btn');
    r.appendChild(icon('ruler', 15));
    var dn = (M.depth.filter(function (d) { return d.id === cfg.depth; })[0] || M.depth[1]).name;
    r.appendChild(el('span', '', dn));
    r.onclick = function () { openDepthSheet(); };

    w.appendChild(left); w.appendChild(r);
    return w;
  }

  /* ---------- 推理页的偏好输入 ---------- */
  function prefCard() {
    var c = el('div', 'card flat fade');
    c.appendChild(el('div', 'lbl', '偏好'));
    var fx = el('input', 'field');
    fx.placeholder = '例如：优先怀疑川渝地区';
    fx.value = cfg.extraPrompt || '';
    fx.oninput = function () { cfg.extraPrompt = fx.value; saveCfg(cfg); };
    c.appendChild(fx);
    return c;
  }

  function header() {
    var h = el('div', 'head');
    var l = el('div');
    var b = el('div', 'brand');
    b.innerHTML = '寻地<em>·</em>GeoSeek';
    var s = el('div', 'sub', 'photo → place');
    l.appendChild(b); l.appendChild(s);

    h.appendChild(l);
    return h;
  }

  function uploadCard() {
    var c = el('div', 'card fade');
    var d = el('div', 'drop');
    var ico = el('div', 'ico'); ico.appendChild(icon('satellite', 44));
    d.appendChild(ico);
    d.appendChild(el('div', 't', '投入一张照片'));
    d.appendChild(el('div', 'd', '解析元数据 · 逐条比对线索 · 定位'));
    var pick = el('input');
    pick.type = 'file'; pick.accept = 'image/*'; pick.style.display = 'none';
    pick.onchange = function () { if (pick.files && pick.files[0]) readImageFile(pick.files[0]); };
    d.onclick = function () { pick.click(); };
    d.ondragover = function (e) { e.preventDefault(); d.classList.add('on'); };
    d.ondragleave = function () { d.classList.remove('on'); };
    d.ondrop = function (e) {
      e.preventDefault(); d.classList.remove('on');
      if (e.dataTransfer.files && e.dataTransfer.files[0]) readImageFile(e.dataTransfer.files[0]);
    };
    c.appendChild(d); c.appendChild(pick);

    var src = el('div', 'src');
    ['EXIF 元数据', '必应 · 360图 · 抖音', '百度地图 POI', 'OSM 地理编码', '高德底图'].forEach(function (t) {
      src.appendChild(el('i', '', t));
    });
    c.appendChild(src);
    return c;
  }

  function howCard() {
    var c = el('div', 'card flat fade');
    c.appendChild(el('div', 'lbl', '侦查方式'));
    var steps = [
      ['读元数据', '原图 GPS 命中直接锁定；截图则转画面侦查'],
      ['找唯一性线索', '店招、车牌、站台涂装、地铁标志、山形'],
      ['交叉验证', '地图 POI 与实景图比对，天气反查排除'],
      ['给出结论', '地点 + 坐标 + 证据链 + 置信度']
    ];
    steps.forEach(function (s, i) {
      var st = el('div', 'step');
      st.appendChild(el('div', 'dot'));
      var b = el('div');
      b.appendChild(el('div', 't', (i + 1) + '. ' + s[0]));
      b.appendChild(el('div', 'n', s[1]));
      st.appendChild(b);
      c.appendChild(st);
    });
    return c;
  }

  function imageCard() {
    var c = el('div', 'card fade');
    var p = el('div', 'preview');
    var img = el('img'); img.src = S.thumbDataUrl || S.imgDataUrl;
    p.appendChild(img);
    var x = el('button', 'x');
    x.appendChild(icon('cross', 13));
    x.onclick = reset;
    p.appendChild(x);
    c.appendChild(p);

    var e = S.exif || {}, chips = el('div', 'chips');
    function chip(k, v, plain) {
      var s = el('span', 'chip' + (plain ? ' plain' : ''));
      s.innerHTML = k ? ('<b>' + esc(k) + '</b>' + esc(v)) : esc(v);
      chips.appendChild(s);
    }
    if (e.GPS) {
      var q = String(e.GPS).split(',');
      chip('GPS', Number(q[0]).toFixed(5) + ', ' + Number(q[1]).toFixed(5));
    }
    var dt = e.DateTimeOriginal || e.DateTime;
    if (dt) chip('TIME', String(dt).replace(/^(\d{4}):(\d{2}):(\d{2})/, '$1-$2-$3'));
    if (e.Model) chip('CAM', (e.Make ? e.Make + ' ' : '') + e.Model);
    if (e.Lens) chip('LENS', e.Lens);
    if (e.FNumber || e.ISO) chip('EXPO', [e.FNumber, e.ExposureTime, e.ISO ? 'ISO' + e.ISO : ''].filter(Boolean).join(' '));
    if (e.Software) chip('SOFT', e.Software);
    if (!chips.children.length) chip('', '无 EXIF · 纯图像侦查', true);
    c.appendChild(chips);
    return c;
  }

  function actionCard() {
    var c = el('div', 'card flat fade');
    var head = el('div');
    head.style.display = 'flex'; head.style.alignItems = 'center'; head.style.justifyContent = 'space-between';
    head.appendChild(el('div', 'lbl', S.running ? '侦查中' : (S.result ? '已完成' : '准备就绪')));
    head.lastChild.style.flex = 'none';
    c.appendChild(head);

    if (S.result) {
      var r = el('div', 'row');
      var again = el('button', 'btn ghost', '换思路重查');
      again.onclick = function () { S.result = null; S.lines = []; S.gallery = []; S.pins = []; start(); };
      var re = el('button', 'btn', '重新定位');
      re.onclick = function () { S.result = null; S.lines = []; S.gallery = []; S.pins = []; start(); };
      r.appendChild(again); r.appendChild(re);
      c.appendChild(r);
    } else {
      var go = el('button', 'btn', S.running ? '推理中…' : '开始侦查');
      go.disabled = S.running || !S.imgDataUrl;
      go.onclick = start;
      c.appendChild(go);
      var m = el('div', 'hint mono',
        'xdpool · ' + cfg.model + ' · ' + (T.xdCount()) + ' 个账号可用');
      c.appendChild(m);
    }
    return c;
  }

  function streamCard() {
    if (S.result && !S.traceOpen) {
      var c0 = el('div', 'card flat fade');
      var tb = el('button', 'trace-toggle');
      var tl = el('span', 'tt-l', '推理轨迹');
      var tn = el('span', 'tt-n', S.lines.length + ' 步 · 展开');
      tb.appendChild(tl); tb.appendChild(tn);
      tb.appendChild(icon('chevron', 14));
      tb.onclick = function () { S.traceOpen = true; render(); };
      c0.appendChild(tb);
      return c0;
    }
    var c = el('div', 'card flat fade');
    var hd = el('div', 'lbl', '推理轨迹');
    if (S.result && S.traceOpen) {
      var fold = el('button', 'tt-min', '收起');
      fold.onclick = function () { S.traceOpen = false; render(); };
      hd.appendChild(fold);
    }
    c.appendChild(hd);
    var wrap = el('div');
    wrap.id = 'trace-wrap';
    S.lines.slice(-14).forEach(function (x) { wrap.appendChild(stepNode(x)); });
    c.appendChild(wrap);
    if (S.running) {
      var pr = el('div', 'prog');
      var bar = el('div', 'prog-bar'); bar.appendChild(el('div'));
      pr.appendChild(bar);
      var st = el('div', 'prog-stats');
      function cell(k, v, id) {
        var d = el('div', 'pc');
        d.appendChild(el('div', 'pc-v', v));
        if (id) d.firstChild.id = id;
        d.appendChild(el('div', 'pc-k', k));
        st.appendChild(d);
      }
      cell('轮次', String(S.round || 1));
      cell('工具', String(S.toolCount || 0));
      cell('用时', '0s', 'elapsed');
      pr.appendChild(st);
      c.appendChild(pr);

      // 手动结束 / 中途插话
      var ctl = el('div', 'row');
      var stop = el('button', 'btn ghost', '■ 结束推理');
      stop.onclick = function () {
        if (S.control) {
          S.control.stopped = true;
          // 真正中断底层 HTTP，不再等模型把长思考写完
          if (window.AndroidGeo && window.AndroidGeo.cancelChat && T.xdCancel) T.xdCancel();
          pushLine('你结束了推理，正在整理结论…', 'act');
          render();
        }
      };
      var say = el('button', 'btn ghost', '💬 插话');
      say.onclick = function () {
        var text = window.prompt('给推理补充一句话（会作为新线索注入下一轮）：');
        if (text && S.control) { S.control.interject = text; pushLine('插话：' + text, 'act'); render(); }
      };
      ctl.appendChild(stop); ctl.appendChild(say);
      c.appendChild(ctl);
      if (window.AndroidGeo && window.AndroidGeo.notifyStatus) window.AndroidGeo.notifyStatus('推理中 · 第 ' + (S.round || 1) + ' 轮');
    }
    return c;
  }

  function galleryCard() {
    var c = el('div', 'card flat fade');
    var head = el('div');
    head.style.display = 'flex'; head.style.alignItems = 'center'; head.style.justifyContent = 'space-between';
    var l = el('div', 'lbl', '比对素材');
    l.style.flex = 'none';
    head.appendChild(l);
    head.appendChild(el('span', 'chip plain', String(S.gallery.length)));
    c.appendChild(head);

    var g = el('div', 'gal');
    S.gallery.slice(-21).forEach(function (it) {
      var f = el('figure');
      var im = el('img'); im.loading = 'lazy';
      im.onload = function () { im.classList.add('ok'); };
      im.src = it.src;
      f.appendChild(im);
      if (it.title) f.appendChild(el('figcaption', '', it.title));
      g.appendChild(f);
    });
    c.appendChild(g);

    if (S.kwBase) {
      var more = el('button', 'btn ghost', '加载更多「' + S.kwBase + '」');
      more.onclick = function () { loadMoreGallery(more); };
      c.appendChild(more);
    }
    return c;
  }

  function resultCard(r) {
    var c = el('div', 'card fade');
    var head = el('div');
    head.style.display = 'flex'; head.style.alignItems = 'center'; head.style.justifyContent = 'space-between';
    var l = el('div', 'lbl', '判定'); l.style.flex = 'none';
    head.appendChild(l);

    var conf = Math.max(0, Math.min(1, r.confidence || 0));
    var bd = el('span', 'badge' + (conf < 0.55 ? ' b' : conf < 0.78 ? ' w' : ''));
    bd.textContent = conf >= 0.78 ? 'High' : conf >= 0.55 ? 'Medium' : 'Low';
    head.appendChild(bd);
    c.appendChild(head);

    c.appendChild(el('div', 'place', r.place || '未能确定'));
    var coords = (typeof r.lat === 'number' && typeof r.lon === 'number')
      ? Number(r.lat).toFixed(5) + '°N  ' + Number(r.lon).toFixed(5) + '°E' : '';
    if (coords) c.appendChild(el('div', 'verdict-line', coords));

    if (r.summary) {
      var p = el('div'); p.style.marginTop = '10px'; p.style.fontSize = '13.5px';
      p.style.color = 'var(--ink-2)'; p.style.lineHeight = '1.7';
      p.textContent = r.summary;
      c.appendChild(p);
    }

    var bar = el('div', 'conf');
    var fill = el('div');
    fill.style.width = Math.round(conf * 100) + '%';
    bar.appendChild(fill);
    c.appendChild(bar);
    var meta = el('div', 'confmeta');
    meta.appendChild(el('span', '', 'CONFIDENCE ' + Math.round(conf * 100) + '%'));
    meta.appendChild(el('span', '', r.level ? 'LEVEL · ' + r.level : ''));
    c.appendChild(meta);

    if (r.clues && r.clues.length) {
      c.appendChild(el('div', 'sep'));
      c.appendChild(el('div', 'lbl', '证据链'));
      r.clues.slice(0, 8).forEach(function (cl) {
        var st = el('div', 'step');
        st.appendChild(el('div', 'dot'));
        var b = el('div');
        var tt = el('div', 't', cl.clue || '');
        if (cl.weight) {
          var wcls = /强|关键|high/i.test(cl.weight) ? ' s' : (/中|medium/i.test(cl.weight) ? ' m' : '');
          tt.appendChild(el('span', 'clue-w' + wcls, String(cl.weight)));
        }
        b.appendChild(tt);
        if (cl.why) b.appendChild(el('div', 'n', '→ ' + cl.why));
        st.appendChild(b);
        c.appendChild(st);
      });
    }

    if (S.pins.length) {
      c.appendChild(el('div', 'sep'));
      c.appendChild(el('div', 'lbl', '地图'));
      S.pins.slice(-1).forEach(function (p) {
        if (!p.tile) return;
        var w = el('div', 'mapwrap');
        var im = el('img'); im.src = p.tile;
        w.appendChild(im);
        w.appendChild(el('div', 'pin'));
        w.appendChild(el('div', 'coord', Number(p.lat).toFixed(5) + ', ' + Number(p.lon).toFixed(5)));
        c.appendChild(w);
        var h = el('div', 'hint', '📍 ' + p.place + (p.note ? '　' + p.note : ''));
        c.appendChild(h);
      });
    }

    if (r.candidates && r.candidates.length) {
      c.appendChild(el('div', 'sep'));
      c.appendChild(el('div', 'lbl', '其他候选'));
      r.candidates.slice(0, 4).forEach(function (cd) {
        var row = el('div', 'kv');
        row.appendChild(el('div', 'k', cd.place || ''));
        row.appendChild(el('div', 'v', Math.round((cd.confidence || 0) * 100) + '%'));
        c.appendChild(row);
      });
    }

    if (r.nextChecks && r.nextChecks.length) {
      c.appendChild(el('div', 'sep'));
      c.appendChild(el('div', 'lbl', '如何更精确'));
      r.nextChecks.slice(0, 5).forEach(function (n) { c.appendChild(el('div', 'hint', '— ' + n)); });
    }

    // 打开百度地图看实况街景
    if (typeof r.lat === 'number' && typeof r.lon === 'number') {
      var mapBtn = el('button', 'btn ghost', '打开百度地图实况');
      mapBtn.onclick = function () {
        // 结论坐标来自百度族工具，本身就是 BD09。百度地图 URL 直接吃 BD09，
        // 不能再 +0.0065/+0.006（那是 GCJ02→BD09 的方向，加一次就偏到别的路了）。
        var bd = Number(r.lon).toFixed(6), la = Number(r.lat).toFixed(6);
        var url = 'https://map.baidu.com/@' + bd + ',' + la + ',17z';
        if (window.AndroidGeo && window.AndroidGeo.openUrl) window.AndroidGeo.openUrl(url);
        else window.open(url, '_blank');
      };
      c.appendChild(mapBtn);
    }

    var row = el('div', 'row');
    var cp = el('button', 'btn ghost');
    cp.appendChild(icon('copy', 14));
    cp.appendChild(document.createTextNode(' 复制'));
    cp.onclick = function () {
      var txt = (r.place || '') + '  ' + (r.lat || '') + ',' + (r.lon || '') + '\n' + (r.summary || '');
      if (window.AndroidGeo) window.AndroidGeo.copy(txt);
      toast('已复制');
    };
    var sv = el('button', 'btn ghost');
    sv.appendChild(icon('save', 14));
    sv.appendChild(document.createTextNode(' 存档'));
    sv.onclick = function () {
      var p = window.AndroidGeo ? window.AndroidGeo.saveText('geoseek-' + Date.now() + '.json', JSON.stringify(r, null, 2)) : '';
      toast(p ? '已保存' : '保存失败');
    };
    row.appendChild(cp); row.appendChild(sv);
    c.appendChild(row);

    var src = el('div', 'src');
    (r.clues || []).length && src.appendChild(el('i', '', (r.clues || []).length + ' 条线索'));
    src.appendChild(el('i', '', '经 ' + (S.transcript || []).length + ' 次工具调用'));
    c.appendChild(src);
    return c;
  }

  function foot() {
    var f = el('div', 'foot');
    f.innerHTML = '线索来自公开数据源 · <span>请自行核实</span>';
    return f;
  }

  function reset() {
    S.imgDataUrl = ''; S.imgB64 = ''; S.thumbDataUrl = ''; S.exif = {};
    S.lines = []; S.gallery = []; S.pins = []; S.result = null; S.kwBase = ''; S.dyPage = 0;
    render();
  }

  /* ================= 图片 ================= */
  function readImageFile(file) {
    var rd = new FileReader();
    rd.onload = function () {
      var dataUrl = String(rd.result || '');
      S.imgDataUrl = dataUrl;
      var ex = {};
      try { if (window.AndroidGeo) ex = JSON.parse(window.AndroidGeo.exifOf(dataUrl) || '{}'); } catch (e) {}
      S.exif = ex;
      var small = dataUrl;
      try {
        if (window.AndroidGeo) {
          var d = window.AndroidGeo.downscale(dataUrl, 1024);
          if (d && d.indexOf('base64,') > 0) small = d;
        }
      } catch (e) {}
      S.thumbDataUrl = small;
      S.imgB64 = small.indexOf('base64,') >= 0 ? small.split('base64,')[1] : '';
      S.lines = []; S.gallery = []; S.pins = []; S.result = null;
      render();
      if (ex.GPS) {
        var q = String(ex.GPS).split(',');
        addPin({ place: 'EXIF 坐标', lat: +q[0], lon: +q[1], note: '来自照片元数据' }, true);
        render();
      }
    };
    rd.readAsDataURL(file);
  }

  /* ================= 轨迹 ================= */
  // 单条轨迹的 DOM 结构（与 streamCard 里一致）
  function stepNode(x) {
    var st = el('div', 'step ' + (x.state || ''));
    st.appendChild(el('div', 'dot'));
    var b = el('div');
    b.appendChild(el('div', 't', x.text));
    // 思考条用独立 thought-body 承载全文：切页/后台回来 render() 后仍有同一个 id，
    // 后续 thought 事件能继续往里写，不会堆出多条空白「思考 ·」。
    if (x.state === 'dim' && String(x.text).indexOf('思考') === 0) {
      var body = el('div', 'thought-body'); body.id = 'thought-body';
      body.textContent = S.thought || x.detail || '';
      b.appendChild(body);
    } else if (x.detail) {
      b.appendChild(el('div', 'n', x.detail));
    }
    st.appendChild(b);
    return st;
  }
  // 运行中：增量追加到现有轨迹节点，不重建整页（消除闪屏）
  function appendLineNode(text, state, detail) {
    var wrap = document.getElementById('trace-wrap');
    if (!wrap) return null;
    var node = stepNode({ text: text, state: state, detail: detail });
    wrap.appendChild(node);
    while (wrap.children.length > 14 && wrap.firstChild) wrap.removeChild(wrap.firstChild);
    wrap.scrollTop = wrap.scrollHeight;
    return node;
  }
  function pushLine(text, state, detail) {
    S.lines.push({ text: text, state: state || '', detail: detail || '' });
    // 推理进行中且轨迹已渲染 → 只追加一行，整页不重建，不再闪屏
    if (S.running && !S.result && document.getElementById('trace-wrap')) {
      appendLineNode(text, state || '', detail || '');
    } else {
      render();
    }
    saveSession();
  }

  /* ================= 图片墙 ================= */
  function addImages(list, kw) {
    if (kw) S.kwBase = kw;
    var space = 21 - S.gallery.length;
    list.slice(0, Math.max(0, space)).forEach(function (it) {
      S.gallery.push({ src: it.thumb, title: it.title || '' });
    });
  }

  function loadMoreGallery(btn) {
    if (!S.kwBase) return;
    btn.disabled = true;
    btn.innerHTML = '<span class="spin"></span>加载中';
    S.dyPage++;
    Promise.all([
      T.imageSearch360(S.kwBase, S.dyPage).catch(function () { return []; }),
      T.douyin(S.kwBase, 'video').catch(function () { return []; })
    ]).then(function (r) {
      var added = (r[0] || []).map(function (x) { return { thumb: x.thumb, title: x.title }; })
        .concat((r[1] || []).map(function (x) { return { thumb: x.cover, title: x.desc }; }));
      if (!added.length) { toast('没有更多结果'); render(); return; }
      added.forEach(function (x) { S.gallery.push({ src: x.thumb, title: x.title || '' }); });
      render();
    });
  }

  /* ================= 地图 ================= */
  function addPin(a, quiet) {
    if (typeof a.lat !== 'number' || typeof a.lon !== 'number') return;
    var pin = { place: a.place || '', note: a.note || '', lat: a.lat, lon: a.lon, tile: '' };
    S.pins.push(pin);
    T.mapTile(a.lat, a.lon, 14).then(function (r) {
      if (r && r.dataUrl) { pin.tile = r.dataUrl; if (!S.running) render(); }
    }).catch(function () {});
    if (!quiet) render();
  }
  G.UI = { addPin: addPin };

  /* ================= 主流程 ================= */
  function start() {
    if (S.running) return;
    if (T.xdCount() === 0) { S.page='settings'; render(); toast('还没有账号，请先在「设置」页登录'); return; }
    if (!S.imgB64) { toast('图片读取失败'); return; }

    S.running = true; S.lines = []; S.gallery = []; S.result = null; S.dyPage = 0;
    S.round = 0; S.toolCount = 0; S.traceOpen = false;
    S.transcript = []; S.startedAt = Date.now();
    S.thought = ''; S.sessionId = 's' + Date.now();
    render();
    pushLine('读取元数据', S.exif.GPS ? 'done' : '', S.exif.GPS ? 'GPS ' + S.exif.GPS : '无 GPS，转入画面侦查');

    var meta = ['【照片元数据 EXIF】'];
    var keys = Object.keys(S.exif).filter(function (k) { return k !== '_bytes'; });
    if (keys.length) keys.forEach(function (k) { meta.push('- ' + k + ': ' + S.exif[k]); });
    else meta.push('- 无可用 EXIF（截图 / 平台压缩 / 已抹除）');
    meta.push('');
    meta.push('【任务】判断这张照片的拍摄地点，钉到地图上。');

    var onEvent = function (ev) {
      if (ev.type === 'thinking') {
        S.round = ev.round || (S.round + 1); pushLine('第 ' + S.round + ' 轮推理', 'act');
        if (window.AndroidGeo && window.AndroidGeo.notifyRound) window.AndroidGeo.notifyRound(S.round);
      }
      else if (ev.type === 'thought') {
        // 思考写进 S.thought（唯一真源），不依赖 DOM 是否在当前页。
        // 切页/后台回来 render() 会重建 DOM，但思考内容不丢，也不会堆出多条空白「思考 ·」。
        var t = String(ev.text || '').replace(/\s+/g, ' ');
        if (!t) return;
        S.thought = (S.thought || '') + t;
        var hasThought = false;
        for (var li = 0; li < S.lines.length; li++) {
          if (S.lines[li].state === 'dim' && S.lines[li].text.indexOf('思考') === 0) { hasThought = true; break; }
        }
        if (!hasThought) {
          S.lines.push({ text: '思考 ·', state: 'dim', detail: '' });
          appendLineNode('思考 ·', 'dim', ''); // stepNode 已把 thought-body（带 id）建好
        }
        var body = document.getElementById('thought-body');
        if (body) { body.textContent = S.thought; body.scrollTop = body.scrollHeight; }
        saveSession();
      }
      else if (ev.type === 'info') { pushLine(String(ev.text || ''), 'act'); }
      else if (ev.type === 'say') {
        var raw = String(ev.text || '');
        if (/```/.test(raw)) { pushLine('整理结论', 'act'); return; }
        var t = raw.replace(/\s+/g, ' ').trim().slice(0, 110);
        if (t && !/^[{\[]/.test(t) && !/"place"\s*:/.test(t)) pushLine(t);
      } else if (ev.type === 'tool') {
        var a = ev.args || {};
        var label = ({
          web_search: '网页检索 · ' + (a.query || ''),
          image_search: '图片比对 · ' + (a.query || ''),
          douyin_search: '抖音素材 · ' + (a.query || ''),
          baidu_poi: '地图 POI · ' + (a.query || ''),
          geocode: '地名编码 · ' + (a.name || ''),
          map_tile: '底图核对 · ' + a.lat + ',' + a.lon,
          weather_history: '天气反查 · ' + (a.date || ''),
          surround_16: '16向环视 · ' + a.lat + ',' + a.lon,
          read_page: '读取网页 · ' + String(a.url || '').slice(0, 40),
          pin_location: '落点 · ' + (a.place || '')
        })[ev.name] || ev.name;
        S.toolCount = (S.toolCount || 0) + 1;
        pushLine(label, 'act');

        if (ev.name === 'image_search') {
          T.imageSearch360(a.query, a.page || 0).then(function (r) {
            addImages(r.map(function (x) { return { thumb: x.thumb, title: x.title }; }), a.query);
            render();
          }).catch(function () {});
        }
        if (ev.name === 'douyin_search') {
          T.douyin(a.query, a.kind || 'video').then(function (r) {
            addImages(r.map(function (x) { return { thumb: x.cover, title: x.desc }; }), a.query);
            render();
          }).catch(function () {});
        }
      } else if (ev.type === 'toolResult') {
        pushLine(ev.name + (ev.ok ? ' 完成' : ' 无结果'), ev.ok ? 'done' : 'bad',
          ev.ok ? '' : String(ev.preview || '').slice(0, 90));
      }
    };

    var userPrompt = meta.join('\n') + (cfg.extraPrompt ? '\n\n额外要求：' + cfg.extraPrompt : '');

    // 轮次限制已移除：control 对象供「手动结束 / 中途插话」使用
    S.control = { stopped: false, interject: '' };
    AG.run({
      config: { protocol: 'xdpool', baseUrl: 'xdpool', apiKey: '', model: cfg.model },
      system: SP.build(''),
      prompt: userPrompt,
      imageB64: S.imgB64,
      onEvent: onEvent,
      control: S.control
    }).then(function (out) {
      S.running = false;
      if (window.AndroidGeo && window.AndroidGeo.stopNotify) window.AndroidGeo.stopNotify();
      S.transcript = out.transcript || [];
      var json = extractJson(out.final);
      if (!json) {
        // 兜底：模型最后一轮没吐标准 JSON 时，从它的自然语言里抠出最像地名的一句做结果
        var txt = String(out.final || '').replace(/\s+/g, ' ').trim();
        var placeGuess = (txt.match(/(?:中国·?)?[\u4e00-\u9fa5]{2,8}(?:省|市|区|县|镇)/) || [])[0] || '';
        json = {
          place: placeGuess || '未能收敛到地名',
          lat: 0, lon: 0, confidence: 0, level: '无法确定',
          summary: txt.slice(0, 160) || '本次推理没有给出结构化结论，可换思路或模型深挖。',
          clues: [], candidates: [],
          nextChecks: ['换思路重查：用 map_live 核对候选地名的城市', '换更稳的模型（deepseek-v4.1-flash / kimi-k3）', '检查画面里的出租车顶灯区号 / 车牌代码']
        };
        pushLine('结论未结构化，已生成暂定卡', 'bad', placeGuess || txt.slice(0, 60));
      } else {
        pushLine('得出判定', 'done', json.place || '');
      }
      S.result = json;
      if (typeof json.lat === 'number' && typeof json.lon === 'number' && json.lat && json.lon) {
        addPin({ place: json.place, lat: json.lat, lon: json.lon, note: '主判定' }, true);
      }
      saveSession(); saveHistory(loadHistory()); render();
    }).catch(function (e) {
      S.running = false;
      if (window.AndroidGeo && window.AndroidGeo.stopNotify) window.AndroidGeo.stopNotify();
      var msg = String(e && e.message || e);
      pushLine('中断', 'bad', msg.slice(0, 160));
      toast('侦查中断');
      render();
    });
  }

  function extractJson(text) {
    if (!text) return null;
    var s = String(text);
    var f = s.match(/```(?:json)?\s*([\s\S]*?)```/);
    if (f) s = f[1];
    // 收集所有形如 {...} 的候选（从左到右扫描花括号配对，容忍嵌套），
    // 优先取含 place/confidence/lat 的结论对象，而不是第一个假 JSON。
    var cands = [];
    var depth = 0, start = -1, inStr = false, esc = false;
    for (var k = 0; k < s.length; k++) {
      var ch = s.charAt(k);
      if (inStr) {
        if (esc) esc = false;
        else if (ch === '\\') esc = true;
        else if (ch === '"') inStr = false;
        continue;
      }
      if (ch === '"') { inStr = true; continue; }
      if (ch === '{') { if (depth === 0) start = k; depth++; }
      else if (ch === '}') {
        depth--;
        if (depth === 0 && start >= 0) { cands.push(s.slice(start, k + 1)); start = -1; }
      }
    }
    // 若有未闭合的最后一个对象（正文被 max_tokens 截断），补上右括号
    if (depth > 0 && start >= 0) cands.push(s.slice(start) + '}');
    function tryParse(raw) {
      var t = raw.replace(/,\s*([}\]])/g, '$1'); // 去尾逗号
      try { return JSON.parse(t); } catch (e) {}
      try { return JSON.parse(t.replace(/[\u201c\u201d]/g, '"')); } catch (e) {} // 中文引号
      return null;
    }
    var best = null;
    for (var n = 0; n < cands.length; n++) {
      var o = tryParse(cands[n]);
      if (!o || typeof o !== 'object') continue;
      if (!best) best = o;
      if (o.place !== undefined || o.confidence !== undefined || o.lat !== undefined) return o; // 结论对象优先
    }
    return best;
  }

  /* ================= API 页 ================= */
  function renderApi(main) {
    // ---- 登录区 ----
    var lc = el('div', 'card fade');
    lc.appendChild(el('div', 'lbl', '登录账号'));
    lc.appendChild(el('div', 'hint', '选平台后在应用内按官方协议授权，凭据存本机。'));
    var plats = [
      { id: 'personal',  name: 'WorkBuddy 个人版', ch: 'personal',  platform: 'personal' },
      { id: 'ide',       name: 'CodeBuddy IDE',    ch: 'ide',       platform: 'ide' },
      { id: 'workbuddy', name: 'WorkBuddy 国际版', ch: 'workbuddy', platform: 'workbuddy-ai' },
      { id: 'codearts',  name: 'CodeArts',         ch: 'codearts',  platform: 'codearts' },
      { id: 'lobsterai', name: 'LobsterAI',        ch: 'lobsterai', platform: 'lobsterai' },
      { id: 'qoder',     name: 'Qoder 国际版',     ch: 'qoder',     platform: 'qoder' },
      { id: 'qodercn',   name: 'Qoder 中国版',     ch: 'qodercn',   platform: 'qodercn' },
      { id: 'trae',      name: 'TRAE',             ch: 'trae',      platform: 'trae' },
      { id: 'cline',     name: 'Cline',            ch: 'cline',     platform: 'cline' },
      { id: 'loomy',     name: 'Loomy',            ch: 'loomy',     platform: 'loomy' },
      { id: 'raccoon',   name: 'Raccoon',          ch: 'raccoon',   platform: 'raccoon' },
      { id: 'minimax',   name: 'MiniMax',          ch: 'minimax',   platform: 'minimax' },
      { id: 'zcode',     name: 'ZCode (智谱)',     ch: 'zcode',     platform: 'zcode' },
      { id: 'zai',       name: 'Z.ai 国际版',      ch: 'zai',       platform: 'zai' },
      { id: 'gemini',    name: 'Gemini',           ch: 'gemini',    platform: 'gemini' },
      { id: 'opencode',  name: 'OpenCode',         ch: 'opencode',  platform: 'opencode' }
    ];
    if (!cfg.loginPlatform) cfg.loginPlatform = 'personal';
    var prow = el('div', 'tools');
    prow.style.marginTop = '10px';
    plats.forEach(function (pl) {
      var b = el('button', 'tool' + (cfg.loginPlatform === pl.id ? ' on' : ''), pl.name);
      b.onclick = function () {
        cfg.loginPlatform = pl.id; saveCfg(cfg);
        Array.prototype.forEach.call(prow.children, function (x) { x.classList.remove('on'); });
        b.classList.add('on');
      };
      prow.appendChild(b);
    });
    lc.appendChild(prow);
    var lr = el('div', 'row');
    var inApp = el('button', 'btn', '在应用内登录');
    inApp.onclick = function () {
      var pl = plats.filter(function (x) { return x.id === cfg.loginPlatform; })[0] || plats[0];
      if (!window.AndroidGeo || !window.AndroidGeo.startLogin) { toast('当前环境不支持'); return; }
      var before = T.xdCount();
      window.AndroidGeo.startLogin(pl.ch, '', '', 'desktop', pl.platform);
      toast('正在申请 ' + pl.name + ' 登录地址，请在页面完成授权');
      // 登录后自动刷新账号数量（回到本页时数量会变，这里主动轮询直到变化）
      var tries = 0;
      var timer = setInterval(function () {
        tries++;
        if (T.xdCount() > before || tries > 90) {
          clearInterval(timer);
          if (S.page === 'settings') render();
        }
      }, 2000);
    };
    lr.appendChild(inApp);
    lc.appendChild(lr);
    main.appendChild(lc);

    // ---- 账号池（本机已保存的账号，竖向列表） ----
    var c = el('div', 'card fade');
    c.appendChild(el('div', 'lbl', '账号池'));
    var n = T.xdCount();
    var acc = el('div', 'accbox');
    acc.appendChild(el('div', 'acc-n', String(n)));
    var t1 = el('div');
    t1.appendChild(el('div', 'acc-t', '本机可用账号'));
    t1.appendChild(el('div', 'acc-d', n > 0 ? '当前可用' : '还没有账号，先在上方登录'));
    acc.appendChild(t1);
    c.appendChild(acc);

    var accts = T.xdAccounts();
    if (accts.length) {
      var list = el('div', 'acct-list');
      accts.forEach(function (a) {
        var row = el('div', 'acct-row');
        var nm = el('div', 'acct-name', a.label || '账号');
        var dm = el('div', 'acct-meta', a.hasToken ? (a.domain || '可用') : '无凭据');
        row.appendChild(nm); row.appendChild(dm);
        list.appendChild(row);
      });
      c.appendChild(list);
    }

    // ---- 所有账号积分 ----
    var creditBox = el('div', 'accbox');
    creditBox.style.marginTop = '10px';
    var cv = el('div', 'acc-n', '…');
    var cl = el('div');
    var ct = el('div', 'acc-t', '账号积分');
    var cd = el('div', 'acc-d', '查询中…');
    cl.appendChild(ct); cl.appendChild(cd);
    creditBox.appendChild(cv); creditBox.appendChild(cl);
    c.appendChild(creditBox);
    var creditRows = el('div');
    c.appendChild(creditRows);
    T.xdCredits().then(function (r) {
      if (!S || S.page !== 'settings') return;
      var accts = (r && r.accounts) || [];
      cv.textContent = (r && r.ok) ? String(Math.round(r.remaining)) : '—';
      ct.textContent = '当前账号积分';
      cd.textContent = (r && r.ok)
        ? (accts.length + ' 个账号 · ' + (r.usable || 0) + ' 个有额度 · 全部合计 ' + Math.round(r.total || r.remaining))
        : ('查询失败：' + String((r && r.error) || '').slice(0, 30));
      creditRows.innerHTML = '';
      accts.forEach(function (a, idx) {
        var row = el('div', 'kv');
        var active = (r && r.activeIndex === idx) ? ' ★当前' : '';
        row.appendChild(el('span', '', (a.label || '账号') + ' · ' + (a.domain || '') + active));
        row.appendChild(el('span', 'mono', a.ok ? (a.remaining + ' 分') : String(a.error || '失效').slice(0, 18)));
        creditRows.appendChild(row);
      });
    });

    main.appendChild(c);

  }

  /* ================= 历史页 ================= */
  function fmtTime(ts) {
    try { var d = new Date(ts); return (d.getMonth()+1) + '/' + d.getDate() + ' ' + pad(d.getHours()) + ':' + pad(d.getMinutes()); }
    catch (e) { return ''; }
  }
  function renderHistory(main) {
    var top = el('div', 'card fade');
    top.appendChild(el('div', 'lbl', '历史推理'));
    top.appendChild(el('div', 'hint', '每张图的照片、AI 思考、完整轨迹和结论都存在本机。点开查看。'));
    main.appendChild(top);

    var hist = loadHistory();
    if (!hist.length) {
      var empty = el('div', 'card flat fade');
      empty.appendChild(el('div', 'hint', '还没有历史。先去「推理」页跑一张。'));
      main.appendChild(empty); return;
    }
    hist.forEach(function (rec) {
      var c = el('div', 'card flat fade');
      var hd = el('div', 'hist-head');
      hd.appendChild(el('span', '', fmtTime(rec.at) + ' · ' + (rec.model || '')));
      var del = el('button', 'hist-del', '删除');
      hd.appendChild(del); c.appendChild(hd);

      if (rec.img) {
        var im = el('img', 'hist-img'); im.src = rec.img; im.alt = '推理照片';
        c.appendChild(im);
      }
      var r = rec.result || {};
      var pl = el('div', 'hist-place', r.place || '未定论');
      c.appendChild(pl);
      var lv = el('div', 'hist-lv', (r.level || '无法确定') + ' · 置信 ' + (typeof r.confidence === 'number' ? r.confidence.toFixed(2) : '-'));
      c.appendChild(lv);
      if (r.summary) c.appendChild(el('div', 'hist-sum', r.summary));

      if (rec.thought) {
        var th = el('div', 'hist-thought');
        th.appendChild(el('div', 'lbl', 'AI 思考（完整）'));
        var tb = el('div', 'hist-thought-body', rec.thought);
        th.appendChild(tb); c.appendChild(th);
      }
      var tr = el('div', 'hist-trace');
      tr.appendChild(el('div', 'lbl', '推理轨迹'));
      (rec.lines || []).forEach(function (x) {
        var s = el('div', 'step ' + (x.state || ''));
        s.appendChild(el('div', 'dot'));
        var b = el('div');
        b.appendChild(el('div', 't', x.text));
        if (x.detail) b.appendChild(el('div', 'n', x.detail));
        s.appendChild(b); tr.appendChild(s);
      });
      c.appendChild(tr);
      if (r.clues && r.clues.length) {
        var cl = el('div', 'hist-trace'); cl.appendChild(el('div', 'lbl', '证据链'));
        r.clues.forEach(function (q) {
          cl.appendChild(el('div', 'kv-hist', (q.clue || '') + ' → ' + (q.why || '') + ' [' + (q.weight || '') + ']'));
        });
        c.appendChild(cl);
      }
      if (rec.gallery && rec.gallery.length) {
        var gw = el('div', 'hist-gallery');
        rec.gallery.slice(0, 12).forEach(function (g) {
          var gi = el('img', 'hist-gi'); gi.src = g.src; gi.alt = g.title || ''; gw.appendChild(gi);
        });
        c.appendChild(gw);
      }

      del.onclick = function () {
        var h2 = loadHistory().filter(function (x) { return x.id !== rec.id; });
        saveHistory(h2); render();
      };
      main.appendChild(c);
    });
  }

  /* ================= 设置页（含原 API 页） ================= */
  function renderSettings(main, withApi) {
    if (withApi) renderApi(main); // 登录/账号池/积分并入设置页
    // ---- 后台推理（通知栏显示轮数）----
    var cb = el('div', 'card fade');
    cb.appendChild(el('div', 'lbl', '后台推理'));
    cb.appendChild(el('div', 'hint', '开启后会在通知栏实时显示当前推理轮数。首次会申请通知权限与忽略电池优化。'));
    var bg = el('button', 'btn ghost', '开启后台推理');
    bg.style.marginTop = '10px';
    bg.onclick = function () {
      T.enableBackground();
      toast('已申请后台权限，通知栏会显示推理进度');
    };
    cb.appendChild(bg);
    main.appendChild(cb);

    var c3 = el('div', 'card flat fade');
    c3.appendChild(el('div', 'lbl', '关于'));
    c3.appendChild(el('div', 'hint', '寻地 GeoSeek v1.0 · 视觉通道移植自 dsh-xdpool (MIT)'));
    c3.appendChild(el('div', 'hint mono', '平台 ' + (window.AndroidGeo ? window.AndroidGeo.platform() : '-')));
    main.appendChild(c3);
  }

  /* ---------- 模型 / 深度选择弹层 ---------- */
  function sheetBase(title) {
    var host = el('div', 'sheet on');
    var box = el('div', 'in');
    box.appendChild(el('h2', '', title));
    host.appendChild(box);
    host.onclick = function (e) { if (e.target === host) host.remove(); };
    document.body.appendChild(host);
    return box;
  }

  function openModelSheet() {
    var box = sheetBase('选择模型');
    G.Models.list.forEach(function (m) {
      var row = el('div', 'mrow' + (cfg.model === m.id ? ' on' : ''));
      var l = el('div', 'm-info');
      var nm = el('div', 'm-name', m.name);
      if (m.free) nm.appendChild(el('em', 'free-tag', '免费'));
      l.appendChild(nm);
      l.appendChild(el('div', 'm-sub', m.ch + ' · ' + m.id));
      row.appendChild(l);
      if (cfg.model === m.id) row.appendChild(icon('check', 15));
      row.onclick = function () {
        cfg.model = m.id; saveCfg(cfg);
        document.querySelectorAll('.sheet').forEach(function (x) { x.remove(); });
        render();
      };
      box.appendChild(row);
    });
  }

  function openDepthSheet() {
    var box = sheetBase('思考深度');
    G.Models.depth.forEach(function (d) {
      var row = el('div', 'mrow' + (cfg.depth === d.id ? ' on' : ''));
      var l = el('div', 'm-info');
      l.appendChild(el('div', 'm-name', d.name));
      l.appendChild(el('div', 'm-sub', d.desc));
      row.appendChild(l);
      if (cfg.depth === d.id) row.appendChild(icon('check', 15));
      row.onclick = function () {
        cfg.depth = d.id; saveCfg(cfg);
        document.querySelectorAll('.sheet').forEach(function (x) { x.remove(); });
        render();
      };
      box.appendChild(row);
    });
  }

  /* ================= 设置 ================= */
  var PROTOCOLS = [
    ['xdpool', '免 Key（xdpool）', '-', 'hy4flash'],
    ['openai', 'OpenAI 兼容', 'https://api.openai.com/v1', 'gpt-4o'],
    ['anthropic', 'Anthropic', 'https://api.anthropic.com', 'claude-sonnet-4-5'],
    ['gemini', 'Gemini', 'https://generativelanguage.googleapis.com', 'gemini-2.5-flash']
  ];

  

  // 冷启动/后台重建时 DOMContentLoaded 可能已在脚本执行前触发，
  // 只监听事件会漏掉 → 整页空白。按 readyState 判断，已就绪就立即渲染。
  function boot() {
    try { render(); }
    catch (e) {
      var app = document.getElementById('app');
      if (app) app.innerHTML = '<div style="padding:24px;color:#e8b64c;font:14px sans-serif">界面加载出错：' +
        String(e && e.message || e) + '<br><br>请重启应用</div>';
    }
  }
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', boot);
  else boot();
})(window);
