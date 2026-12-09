/* ===== 寻地 GeoSeek · 工具层 =====
   全部走原生桥（无 CORS 限制），不依赖任何 Key。 */
(function (G) {
  'use strict';

  var seq = 0;
  var waiters = {};
  var imgWaiters = {};

  window.__netDone = function (id, payload) {
    var f = waiters[id]; delete waiters[id];
    if (f) f(payload);
  };
  window.__imgDone = function (id, dataUrl) {
    var f = imgWaiters[id]; delete imgWaiters[id];
    if (f) f(dataUrl);
  };

  function bridge() { return (typeof window.AndroidGeo !== 'undefined') ? window.AndroidGeo : null; }

  function fetchRaw(url, opt) {
    opt = opt || {};
    return new Promise(function (res, rej) {
      var b = bridge();
      if (!b) { rej(new Error('原生桥不可用')); return; }
      var id = 'n' + (++seq);
      waiters[id] = function (p) {
        if (!p || p.ok === false) { rej(new Error((p && (p.error || ('HTTP ' + p.status))) || 'network')); return; }
        res(p);
      };
      try {
        b.fetch(id, url, opt.method || 'GET', JSON.stringify(opt.headers || {}), opt.body || '', opt.timeout || 20000);
      } catch (e) { delete waiters[id]; rej(e); }
    });
  }

  function getText(url, opt) {
    return fetchRaw(url, opt).then(function (p) { return p.body || ''; });
  }

  /* ---------- 0. 免 Key 视觉通道（xdpool 移植） ---------- */
  var xdSeq = 0, xdWaiters = {};
  var xdActiveId = ''; // 当前进行中的 xdChat id，供取消
  function xdCancel() {
    if (!xdActiveId) return;
    try { var b = bridge(); if (b && b.cancelChat) b.cancelChat(xdActiveId); } catch (e) {}
    // 立刻给等待者回一个中断结果，避免永远挂着
    var f = xdWaiters[xdActiveId];
    if (f) { delete xdWaiters[xdActiveId]; f({ ok: false, error: '__CANCELLED__' }); }
    xdActiveId = '';
  }
  window.__xdDone = function (id, payload) {
    var f = xdWaiters[id]; if (!f) return;
    // 增量思考/正文先回调，再等最终结果
    if (payload && payload.__delta) { f(payload); return; }
    delete xdWaiters[id]; f(payload);
  };

  function xdCount() {
    try { var b = bridge(); return b && b.xdCount ? b.xdCount() : 0; } catch (e) { return 0; }
  }

  function xdAccounts() {
    try {
      var b = bridge();
      if (!b || !b.xdAccounts) return [];
      return JSON.parse(b.xdAccounts() || '[]');
    } catch (e) { return []; }
  }

  /** 查询当前账号积分：返回 Promise<{ok, remaining, label}> */
  function xdCredits() {
    return new Promise(function (res) {
      var b = bridge();
      if (!b || !b.xdCredits) { res({ ok: false, error: '原生桥不可用' }); return; }
      var id = 'cr' + (++xdSeq);
      window.__creditsDone = function (cid, payload) {
        if (cid !== id) return;
        res(payload || { ok: false, error: 'empty' });
      };
      try { b.xdCredits(id); } catch (e) { res({ ok: false, error: String(e) }); }
    });
  }

  /** 请求忽略电池优化 + 通知权限（后台推理用） */
  function enableBackground() {
    try {
      var b = bridge();
      if (!b) return;
      if (b.enableBackground) b.enableBackground();
      else {
        if (b.requestNoBatteryOpt) b.requestNoBatteryOpt();
        if (b.notifyStatus) b.notifyStatus('后台推理已就绪');
      }
    } catch (e) {}
  }

  /** 免 Key 视觉对话；返回 {ok, text} 或 {ok:false, error}
   *  onThought(text) 可选：流式回调模型的思考过程（reasoning/thinking）。 */
  function xdChat(model, system, user, imageB64, maxTokens, onThought) {
    return new Promise(function (res) {
      var b = bridge();
      if (!b || !b.xdChat) { res({ ok: false, error: '原生桥不可用' }); return; }
      var id = 'xd' + (++xdSeq);
      xdActiveId = id;
      xdWaiters[id] = function (p) {
        if (p && p.__delta) {
          if (p.kind === 'thought' && onThought) onThought(p.text);
          return; // 增量不结束 Promise
        }
        if (xdActiveId === id) xdActiveId = '';
        res(p || { ok: false, error: 'empty' });
      };
      try { b.xdChat(id, model || 'hy4flash', system || '', user || '', imageB64 || '', maxTokens || 1200); }
      catch (e) { delete xdWaiters[id]; res({ ok: false, error: String(e && e.message || e) }); }
    });
  }

  function imgData(url, maxSide, referer) {
    return new Promise(function (res) {
      var b = bridge();
      if (!b) { res(''); return; }
      var id = 'i' + (++seq);
      imgWaiters[id] = function (d) { res(d || ''); };
      try { b.image(id, url, maxSide || 320, referer || ''); }
      catch (e) { delete imgWaiters[id]; res(''); }
    });
  }

  function decode(s) {
    return String(s || '')
      .replace(/\\u0026/g, '&').replace(/\\u002F/gi, '/')
      .replace(/&quot;/g, '"').replace(/&amp;/g, '&')
      .replace(/&lt;/g, '<').replace(/&gt;/g, '>')
      .replace(/&#(\d+);/g, function (_, d) { return String.fromCharCode(+d); });
  }

  function stripTags(s) {
    return decode(String(s || '').replace(/<[^>]*>/g, '')).replace(/\s+/g, ' ').trim();
  }

  function sliceAround(text, key, span) {
    var out = [], i = -1;
    while ((i = text.indexOf(key, i + 1)) >= 0) {
      out.push(text.slice(Math.max(0, i - 40), i + span));
      if (out.length > 400) break;
    }
    return out;
  }

  /* ---------- 1. 网页搜索（必应，可聚合 360） ---------- */
  function bingSearch(q, count) {
    var n = count || 12;
    var url = 'https://cn.bing.com/search?q=' + encodeURIComponent(q) + '&count=' + n + '&setlang=zh-CN&ensearch=0';
    return getText(url, { headers: { Referer: 'https://cn.bing.com/' }, timeout: 22000 }).then(function (html) {
      var items = [];
      var re = /<li class="b_algo"[\s\S]*?<h2[^>]*>([\s\S]*?)<\/h2>([\s\S]*?)(?=<li class="b_algo"|<\/ol>|$)/g;
      var m;
      while ((m = re.exec(html)) && items.length < n) {
        var head = m[1], body = m[2];
        var href = (head.match(/href="([^"]+)"/) || [])[1] || '';
        var title = stripTags(head.replace(/<a[^>]*>/g, '').replace(/<\/a>/g, ''));
        var cap = (body.match(/<p[^>]*>([\s\S]*?)<\/p>/) || [])[1] || '';
        var url2 = (body.match(/class="b_attribution"[^>]*>([^<]*)</) || [])[1] || '';
        if (title) items.push({ title: title, url: decode(href), site: decode(url2), snippet: stripTags(cap).slice(0, 260) });
      }
      return items;
    }).catch(function () { return []; }).then(function (items) {
      // 必应对长尾中文词常返回"没有与此相关的结果"，用 360 搜索兜底
      if (items.length) return items;
      return so360Search(q, n);
    });
  }

  /** 360 搜索网页兜底（必应无结果时用），解析 data-mdurl 拿真实链接。 */
  function so360Search(q, count) {
    var url = 'https://www.so.com/s?q=' + encodeURIComponent(q);
    return getText(url, { headers: { Referer: 'https://www.so.com/' }, timeout: 22000 }).then(function (html) {
      var out = [], re = /<h3 class="res-title[^"]*"[^>]*>[\s\S]*?href="([^"]+)"[^>]*data-mdurl="([^"]*)"[^>]*>([\s\S]*?)<\/a>/g, m;
      while ((m = re.exec(html)) && out.length < (count || 12)) {
        var real = decode(m[2] || m[1]);
        var title = stripTags(m[3].replace(/<[^>]*>/g, ''));
        if (title) out.push({ title: title, url: real, site: (real.match(/\/\/([^\/]+)/) || [])[1] || '', snippet: '' });
      }
      return out;
    }).catch(function () { return []; });
  }

  /* ---------- 2. 图片搜索（360 图 + 必应图，原生可翻页） ---------- */
  function imageSearch360(q, page) {
    var pn = 20, sn = (page || 0) * pn;
    var url = 'https://image.so.com/j?q=' + encodeURIComponent(q) + '&src=srp&sn=' + sn + '&pn=' + pn;
    return getText(url, { headers: { Referer: 'https://image.so.com/' } }).then(function (txt) {
      var d;
      try { d = JSON.parse(txt); } catch (e) { return []; }
      var list = (d && d.list) || [];
      return list.map(function (it) {
        return {
          title: decode(it.title || it.lgt || '').replace(/<[^>]*>/g, '').slice(0, 90),
          thumb: 'https:' + String(it.thumb || '').replace(/^https?:/, ''),
          full: 'https:' + String(it.img || it.thumb || '').replace(/^https?:/, ''),
          from: '360图',
          page: page || 0
        };
      }).filter(function (x) { return x.thumb; });
    });
  }

  function imageSearchBing(q, page) {
    var first = (page || 0) * 35;
    var url = 'https://cn.bing.com/images/async?q=' + encodeURIComponent(q) + '&first=' + first + '&count=12&mmasync=1';
    return getText(url, { headers: { Referer: 'https://cn.bing.com/images/search?q=' + encodeURIComponent(q) } }).then(function (html) {
      var out = [];
      var re = /murl&quot;:&quot;([^&]+?)&quot;[\s\S]{0,400}?t&quot;:&quot;([^&]{0,160})/g;
      var m;
      while ((m = re.exec(html)) && out.length < 14) {
        out.push({ title: decode(m[2]).slice(0, 90), thumb: decode(m[1]), full: decode(m[1]), from: '必应图', page: page || 0 });
      }
      return out;
    });
  }

  /* ---------- 3. 抖音封面墙（SSR 直取，可变体翻页） ---------- */
  function matchObject(text, start) {
    var depth = 0, inStr = false, esc = false, limit = Math.min(text.length, start + 140000);
    for (var i = start; i < limit; i++) {
      var c = text.charAt(i);
      if (inStr) {
        if (esc) esc = false;
        else if (c === '\\') esc = true;
        else if (c === '"') inStr = false;
        continue;
      }
      if (c === '"') { inStr = true; continue; }
      if (c === '{') depth++;
      else if (c === '}') { depth--; if (depth === 0) return text.slice(start, i + 1); }
    }
    return null;
  }

  function firstUrl(v) {
    if (!v) return '';
    var u = v.url_list || v.urlList;
    return (u && u.length) ? decode(u[0]) : '';
  }

  function pickCover(aw) {
    var v = aw.video || {};
    var cands = [v.cover, v.origin_cover, v.dynamic_cover, v.animated_cover];
    for (var i = 0; i < cands.length; i++) {
      var u = firstUrl(cands[i]);
      if (u) return u;
    }
    var imgs = aw.images;
    if (imgs && imgs.length) {
      for (var j = 0; j < imgs.length; j++) {
        var uu = firstUrl(imgs[j]);
        if (uu) return uu;
      }
    }
    if (aw.image_list && aw.image_list.length) {
      var k = firstUrl(aw.image_list[0]);
      if (k) return k;
    }
    return '';
  }

  function douyin(q, kind, variant) {
    var kw = q + (variant ? ' ' + variant : '');
    var pd = kind === 'image' ? 'image' : (kind === 'ai' ? 'ai_search' : 'video');
    var url = 'https://so.douyin.com/s?keyword=' + encodeURIComponent(kw) +
      '&query_correct_type=1&traffic_source=CS1111&original_source=6&in_tfs=XM&in_ogs=6' +
      '&search_entrance=xiaomi&enter_method=switch_tab&app_theme=light&pd=' + pd +
      '&innerWidth=360&innerHeight=667';
    return getText(url, {
      headers: { Referer: 'https://so.douyin.com/', 'Accept-Language': 'zh-CN,zh;q=0.9' },
      timeout: 32000
    }).then(function (html) {
      var items = [], seen = {}, re = /"aweme_info":\{/g, m, guard = 0;
      while ((m = re.exec(html)) && guard++ < 60) {
        var brace = m.index + m[0].length - 1;
        var raw = matchObject(html, brace);
        if (!raw) continue;
        var aw = null;
        try { aw = JSON.parse(raw); } catch (e) { continue; }
        var id = String(aw.aweme_id || '');
        if (!id || seen[id]) continue;
        seen[id] = 1;
        var cover = pickCover(aw);
        if (!cover) continue;
        items.push({
          id: id,
          desc: decode(String(aw.desc || '')).slice(0, 90),
          cover: cover,
          author: (aw.author && (aw.author.nickname || aw.author.unique_id)) || '',
          city: aw.city || (aw.poi_patch_info && aw.poi_patch_info.city) || '',
          page: 'https://www.douyin.com/search/' + encodeURIComponent(kw) + '?type=' + (kind === 'image' ? 'img' : 'video')
        });
        if (items.length >= 24) break;
      }
      return items;
    });
  }

  /* ---------- 4. 百度地图 POI 联想（免 Key） ---------- */
  function baiduPoi(kw) {
    // 实测：qt=s 搜索要验证码、瓦片返回空白、静态图需 AK；
    // 只有 su 联想是稳定可用的，返回「城市$区县$$名称$类型$」可直接读街道级归属。
    var url = 'https://map.baidu.com/su?wd=' + encodeURIComponent(kw) +
      '&cid=1&type=0&newmap=1&ie=utf-8&oue=1&fromproduct=jsapi&res=api';
    return getText(url, { headers: { Referer: 'https://map.baidu.com/' } }).then(function (txt) {
      var d;
      try { d = JSON.parse(txt); } catch (e) { return []; }
      var s = (d && d.s) || [];
      return s.map(function (row) {
        // 格式：城市$区县$$名称$类型$城市$区县$
        var p = String(row).split('$');
        return { city: p[0] || '', district: p[1] || '', name: p[3] || (p[0] + p[1]), raw: row };
      }).filter(function (x) { return x.name; });
    });
  }

  /* ---------- 5. 地理编码 / 反查（OSM 生态，免 Key） ---------- */
  function geocode(name) {
    var u1 = 'https://geocoding-api.open-meteo.com/v1/search?name=' + encodeURIComponent(name) + '&count=5&language=zh&format=json';
    var u2 = 'https://photon.komoot.io/api/?q=' + encodeURIComponent(name) + '&limit=5&lang=zh';
    return Promise.all([getText(u1).catch(function () { return '{}'; }), getText(u2).catch(function () { return '{}'; })])
      .then(function (r) {
        var out = [];
        try {
          var a = JSON.parse(r[0]);
          (a.results || []).forEach(function (x) {
            out.push({ name: x.name, admin: [x.admin1, x.admin2].filter(Boolean).join(' / '), country: x.country,
              lat: x.latitude, lon: x.longitude, src: 'open-meteo' });
          });
        } catch (e) {}
        try {
          var b = JSON.parse(r[1]);
          ((b && b.features) || []).forEach(function (f) {
            var p = f.properties || {}, c = (f.geometry && f.geometry.coordinates) || [];
            out.push({ name: p.name || p.street || '', admin: [p.state, p.city, p.district].filter(Boolean).join(' / '),
              country: p.country, lat: c[1], lon: c[0], src: 'osm' });
          });
        } catch (e) {}
        return out.filter(function (x) { return x.name; });
      });
  }

  /* ---------- 6. 静态地图瓦片（高德，免 Key） → 交给视觉模型看 ---------- */
  // BD09(百度) -> GCJ02(高德/腾讯)：AI 结论坐标来自百度族工具，高德瓦片要 GCJ02，不转会偏 600~700 米
  function bd09ToGcj02(lng, lat) {
    var xPi = Math.PI * 3000.0 / 180.0;
    var x = lng - 0.0065, y = lat - 0.006;
    var z = Math.sqrt(x * x + y * y) - 0.00002 * Math.sin(y * xPi);
    var th = Math.atan2(y, x) - 0.000003 * Math.cos(x * xPi);
    return { lng: z * Math.cos(th), lat: z * Math.sin(th) };
  }
  function mapTile(lat, lon, zoom, fromBd) {
    zoom = Math.max(3, Math.min(17, zoom || 14));
    // 默认把入参当 BD09（verify_place/baiduGeocode 等百度工具产出的坐标），转成 GCJ02 再切高德瓦片
    if (fromBd !== false) {
      var g = bd09ToGcj02(Number(lon), Number(lat));
      lon = g.lng; lat = g.lat;
    }
    var n = Math.pow(2, zoom);
    var x = Math.floor((lon + 180) / 360 * n);
    var latR = lat * Math.PI / 180;
    var y = Math.floor((1 - Math.log(Math.tan(latR) + 1 / Math.cos(latR)) / Math.PI) / 2 * n);
    var url = 'https://webrd01.is.autonavi.com/appmaptile?lang=zh_cn&size=1&scale=1&style=8&x=' + x + '&y=' + y + '&z=' + zoom;
    return imgData(url, 512, 'https://www.amap.com/').then(function (d) {
      return { dataUrl: d, url: url, center: { lat: lat, lon: lon }, zoom: zoom };
    });
  }

  /* ---------- 7. 历史天气（判断下雨/季节，免 Key） ---------- */
  function weatherOn(lat, lon, date) {
    var d = String(date || '').slice(0, 10);
    var url = 'https://archive-api.open-meteo.com/v1/archive?latitude=' + lat + '&longitude=' + lon +
      '&start_date=' + d + '&end_date=' + d + '&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_sum&timezone=Asia%2FShanghai';
    return getText(url).then(function (t) {
      var r = JSON.parse(t), dl = (r && r.daily) || {};
      if (!dl.time || !dl.time.length) return null;
      var code = (dl.weather_code || [])[0];
      return {
        date: d, weatherCode: code, weather: wmoText(code),
        tMax: (dl.temperature_2m_max || [])[0], tMin: (dl.temperature_2m_min || [])[0],
        rain: (dl.precipitation_sum || [])[0]
      };
    });
  }

  function wmoText(c) {
    var map = { 0: '晴', 1: '大体晴', 2: '多云', 3: '阴', 45: '雾', 48: '雾凇', 51: '小毛毛雨', 53: '毛毛雨',
      55: '大毛毛雨', 56: '冻毛毛雨', 57: '强冻毛毛雨', 61: '小雨', 63: '中雨', 65: '大雨', 66: '冻雨', 67: '强冻雨',
      71: '小雪', 73: '中雪', 75: '大雪', 77: '雪粒', 80: '阵雨', 81: '中阵雨', 82: '强阵雨', 85: '阵雪', 86: '强阵雪',
      95: '雷阵雨', 96: '雷阵雨伴冰雹', 99: '强雷暴冰雹' };
    return map[c] || ('天气码 ' + c);
  }

  /* ---------- 7b. 坐标反查地址（把经纬度变成街道） ---------- */
  function reverseGeo(lat, lon) {
    // BigDataCloud 反向地理编码（免 Key），中文返回
    var u = 'https://api.bigdatacloud.net/data/reverse-geocode-client?latitude=' +
            lat + '&longitude=' + lon + '&localityLanguage=zh';
    return getText(u).then(function (t) {
      var d = JSON.parse(t);
      return {
        city: d.city || d.locality || '',
        district: d.localityInfo && d.localityInfo.administrative
          ? (d.localityInfo.administrative.filter(function (x) { return x.adminLevel >= 6; })
              .map(function (x) { return x.name; }).join(' / ')) : '',
        country: d.countryName || '',
        raw: d
      };
    }).catch(function () { return null; });
  }

  /* ---------- 7c. 百度实况：POI 精确到街道 ---------- */
  function poiStreet(name, city) {
    // 实测：不带地名会返回全国无关结果，必须可带城市限定词
    var q = city ? (city + ' ' + name) : name;
    return baiduPoi(q).then(function (rows) {
      var exact = rows.filter(function (r) {
        var n = String(r.name || '');
        return n === name || n.indexOf(name) >= 0;
      });
      var pick = exact.length ? exact : rows;
      // 只要候选里出现过的城市，就说明该组合成立；按出现次数排序（交集即答案）
      var tally = {};
      rows.forEach(function (r) {
        var k = (r.city || '') + '|' + (r.district || '');
        if (!k || k === '|') return;
        tally[k] = (tally[k] || 0) + 1;
      });
      var ranked = Object.keys(tally).sort(function (a, b) { return tally[b] - tally[a]; });
      return pick.slice(0, 6).map(function (r) {
        return { city: r.city, district: r.district, name: r.name,
                 addr: [r.city, r.district, r.name].filter(Boolean).join(' ') };
      }).concat([{ _ranked: ranked.slice(0, 5), _note: '按候选城市出现频次排序，最高者最可能' }]);
    });
  }

  /* ---------- 7d. AI 操作隐藏百度地图浏览器（用户不能操作，交给 AI 搜） ---------- */
  var mapSeq = 0;
  window.__mapJsDone = function (id, v) {
    var f = (window.__mapWaiters || {})[id]; if (f) { delete window.__mapWaiters[id]; f(v); }
  };
  window.__mapShotDone = function (id, d) {
    var f = (window.__mapWaiters || {})[id]; if (f) { delete window.__mapWaiters[id]; f(d); }
  };
  function mapWait(id) {
    window.__mapWaiters = window.__mapWaiters || {};
    return new Promise(function (res) {
      window.__mapWaiters[id] = res;
      setTimeout(function () { if (window.__mapWaiters[id]) { delete window.__mapWaiters[id]; res(null); } }, 12000);
    });
  }

  /** 让隐藏浏览器加载百度地图搜索页。keyword 如「广安市 出租车」。
   *  百度地图网页版搜索 URL：https://map.baidu.com/search/<关键词>/@<城市中心> */
  function mapLoadBaidu(keyword, city) {
    var b = bridge();
    if (!b || !b.mapLoad) return Promise.resolve(false);
    var q = String(keyword || '');
    // 关键：PC 版 search/<q>?qt=s 有验证码墙(need_recaptcha)，AI 搜不到任何东西。
    // 移动版 /mobile/webapp/search/... 服务端直出真实 POI，无验证码，Webview 加载即有内容。
    var wd = q + (city && q.indexOf(String(city)) < 0 ? ' ' + city : '');
    var url = 'https://map.baidu.com/mobile/webapp/search/search/qt=s&wd=' + encodeURIComponent(wd);
    b.mapLoad(url);
    return new Promise(function (res) { setTimeout(function () { res(true); }, 3000); });
  }

  /** 在隐藏地图里执行 JS（高级：滚动、点搜索按钮、读 DOM 文本）。 */
  function mapJs(code) {
    var b = bridge();
    if (!b || !b.mapJs) return Promise.resolve(null);
    var id = 'mj' + (++mapSeq);
    var p = mapWait(id);
    b.mapJs(id, code);
    return p;
  }

  /** 截隐藏地图当前画面 → data URL（JPEG），交给视觉模型读。 */
  function mapShot() {
    var b = bridge();
    if (!b || !b.mapShot) return Promise.resolve('');
    var id = 'ms' + (++mapSeq);
    var p = mapWait(id);
    b.mapShot(id);
    return p;
  }

  /** 加载百度地图并截图，返回 {dataUrl, url} —— 供 AI 直接看图判断。 */
  function mapSearchShot(keyword, city) {
    return mapLoadBaidu(keyword, city).then(function () {
      return new Promise(function (res) { setTimeout(function () { res(); }, 2000); });
    }).then(function () { return mapShot(); }).then(function (d) {
      return { dataUrl: d || '', keyword: keyword, city: city || '' };
    });
  }

  /** charlotte 式：加载百度地图 → 注入脚本读 DOM 文本 → 截图。
   *  返回 {text, imageB64}，文本是真页面字，图片附给视觉模型继续推理。 */
  var BAIDU_MAP_EXTRACT = [
    '(function(){',
    '  var out=[], seen={};',
    '  function add(s){ s=(s||"").trim(); if(s && s.length<80 && !seen[s]){ seen[s]=1; out.push(s);} }',
    '  try{',
    '    var sels=["[data-poiname]","[class*=poi-name]","[class*=poiName]","[class*=name]","h3","h4",',
    '      ".poi-name","[class*=title]","[class*=address]","[class*=addr]","[class*=label]"];',
    '    // 移动版把地名放在 data-poiname 属性里，属性优先读',
    '    var pn=document.querySelectorAll("[data-poiname]");',
    '    for(var p=0;p<pn.length && out.length<60;p++){ add(pn[p].getAttribute("data-poiname")); }',
    '    for(var i=0;i<sels.length;i++){',
    '      var ns=document.querySelectorAll(sels[i]);',
    '      for(var j=0;j<ns.length && out.length<80;j++){ add(ns[j].innerText||ns[j].textContent); }',
    '    }',
    '    var body=(document.body&&document.body.innerText)||"";',
    '    var lines=body.split("\\n").map(function(s){return s.trim();}).filter(function(s){return s.length>0;});',
    '    var JUNK={"地图":1,"百度":1,"搜索":1,"登录":1,"全屏":1,"路况":1,"卫星":1,"公交":1,',
    '      "驾车":1,"步行":1,"骑行":1,"更多":1,"下一页":1,"确定":1,"取消":1};',
    '    for(var k=0;k<lines.length && out.length<120;k++){',
    '      var L=lines[k]; if(JUNK[L]||L.length<2||L.length>40) continue;',
    '      if(/[市区县镇街道路街巷号小区大厦广场公园医院学校车站]/.test(L)) add(L);',
    '    }',
    '  }catch(e){ out.push("提取异常:"+e.message); }',
    '  return JSON.stringify({text:out.join("\\n"), url:location.href, count:out.length});',
    '})()'
  ].join(' ');

  function mapExtract(keyword, city) {
    return mapLoadBaidu(keyword, city).then(function () {
      // 百度地图是重 JS 应用，多等几秒让 POI 列表渲染出来
      return new Promise(function (res) { setTimeout(function () { res(); }, 4500); });
    }).then(function () {
      return mapJs(BAIDU_MAP_EXTRACT).catch(function () { return null; });
    }).then(function (j) {
      var text = '';
      if (j) {
        try { var o = JSON.parse(j); text = o.text || ''; } catch (e) { text = String(j); }
      }
      return mapShot().then(function (d) {
        var b64 = String(d || '').replace(/^data:image\/[a-zA-Z0-9+.-]+;base64,/, '');
        return { text: text, imageB64: b64 };
      });
    });
  }

  /** 百度地图实况硬通道：直接抓移动版搜索页 HTML，抠出真实 POI 列表。
   *  不依赖 WebView 截图（截图可能空白），服务端直出、无验证码。 */
  function baiduMapLive(keyword, city) {
    var wd = String(keyword || '') + (city && String(keyword).indexOf(String(city)) < 0 ? ' ' + city : '');
    var url = 'https://map.baidu.com/mobile/webapp/search/search/qt=s&wd=' + encodeURIComponent(wd);
    return getText(url, { headers: { Referer: 'https://map.baidu.com/', 'User-Agent': 'Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 Chrome/120.0 Mobile Safari/537.36' }, timeout: 25000 })
      .then(function (html) {
        var s = String(html || '');
        var names = [], seen = {}, pois = [];
        // 结构化 POI：名称 + 地址 + 实景图原图 URL（img 的 src 属性，%3A%2F%2F 编码的直链）
        var lis = s.split('<li class="place-withimg-list-item"').slice(1);
        lis.forEach(function (raw) {
          var blk = raw.split('</li>')[0];
          var nm = (blk.match(/data-poiname="([^"]*)"/) || [])[1];
          // 主 POI 的 data-poiname 常为空串，真实名字在 da_adtitle=xxx（无引号）
          if (!nm || !nm.trim()) {
            var dm = blk.match(/da_adtitle=([^&;"]+)/);
            nm = dm ? dm[1] : '';
          }
          if (!nm || !nm.trim()) return;
          nm = decode(nm);
          if (seen[nm]) return;
          seen[nm] = 1; names.push(nm);
          var uid = (blk.match(/data-uid="([^"]*)"/) || [])[1] || '';
          var addr = '';
          var am = blk.match(/place-withimg-position"([\s\S]*?)<\/div>/);
          if (am) { var cn = stripTags(am[1]).match(/[\u4e00-\u9fa5]{2,20}/g); addr = cn ? cn.join(' ').slice(0, 50) : ''; }
          var src = '', sm = blk.match(/src=(https%3A[^&"\\]+)/);
          if (sm) { try { src = decodeURIComponent(sm[1]); } catch (e) { src = ''; } }
          // 默认占位图标（huanzi* / rec/search/default）不是实景，丢掉，
          // 否则前 4 张 picks 全是图标，AI 看不到任何真实街景。
          if (/huanzi|rec\/search\/default|default\/icon/.test(src)) src = '';
          // 抠该 POI 的百度墨卡托坐标（嵌在 HTML 内 json：uid24位 ... "x":...,"y":...）
          var mx = 0, my = 0;
          var xm = s.match(new RegExp('"uid":"' + uid + '"[^}]{0,500}?"x":(\\d{7,12}),"y":(\\d{7,12})'));
          if (xm) { mx = Number(xm[1]) / 100; my = Number(xm[2]) / 100; }
          pois.push({ name: nm, addr: addr, uid: uid, img: src, mx: mx, my: my });
        });
        // 兜底：无 data-poiname 时从 da_adtitle 抠
        if (!names.length) {
          var re2 = /da_adtitle=([^&";]+)/g, m2;
          while ((m2 = re2.exec(s)) !== null) {
            var n2 = decode(m2[1]);
            if (n2 && !seen[n2]) { seen[n2] = 1; names.push(n2); pois.push({ name: n2, addr: '', uid: '', img: '' }); }
          }
        }
        var cities = [], cs = {}, m3;
        var re3 = /"city_name":"([^"]+)"/g;
        while ((m3 = re3.exec(s)) !== null) { if (!cs[m3[1]]) { cs[m3[1]] = 1; cities.push(m3[1]); } }
        var base = {
          ok: names.length > 0, keyword: keyword, city: city || '',
          poi: pois.slice(0, 20).map(function (p) { return p.name + (p.addr ? ' · ' + p.addr : ''); }),
          cities: cities.slice(0, 10), count: names.length
        };
        // 把前 4 张 POI 实景图下载成 imageB64，附给视觉模型直接看图（车身颜色/招牌/街道）
        var picks = pois.filter(function (p) { return p.img; }).slice(0, 4);
        // POI 实景图可能只是门面照；再对前 2 个有坐标的 POI 拉百度街景全景（采集车实拍），
        // 这才是「天桥/道路/树木」原图比对的真正证据。
        var svPicks = pois.filter(function (p) { return p.mx && p.my; }).slice(0, 2);
        var jobs = picks.map(function (p) {
          return imgData(p.img, 420, 'https://map.baidu.com/').then(function (du) {
            var b64 = String(du || '').replace(/^data:image\/[a-zA-Z0-9+.-]+;base64,/, '');
            return { name: p.name, addr: p.addr, imageB64: b64 };
          }).catch(function () { return null; });
        });
        svPicks.forEach(function (p) {
          jobs.push(svByMc(p.mx, p.my, null).then(function (b64) {
            return b64 ? { name: p.name + '（街景）', addr: p.addr, imageB64: b64 } : null;
          }).catch(function () { return null; }));
        });
        if (!jobs.length) {
          base.images = [];
          base.note = names.length ? '百度地图命中 ' + names.length + ' 个 POI（无实景图/街景），逐条核对城市' : '百度地图没有返回 POI，换个说法再试';
          return base;
        }
        return Promise.all(jobs).then(function (imgs) {
          base.images = imgs.filter(function (x) { return x && x.imageB64 && x.imageB64.length > 200; });
          base.note = '百度地图命中 ' + names.length + ' 个 POI；' + base.images.length + ' 张实景/街景图已附在下方，请直接看图核对桥型/道路/行道树/招牌，别凭文字猜。';
          return base;
        });
      }).catch(function (e) { return { ok: false, keyword: keyword, error: String(e && e.message || e) }; });
  }

// BD09LL -> BD09MC（百度墨卡托，bd09convertor 官方分段多项式，JS 版）
function ll2mc(lng, lat) {
  var BAND = [75,60,45,30,15,0];
  var MC = [
    [-0.0015702102444,111320.7020616939,1704480524535203,-10338987376042340,26112667856603880,-35149669176653700,26595700718403920,-10725012454188240,1800819912950474,82.5],
    [0.0008277824516172526,111320.7020463578,647795574.6671607,-4082003173.641316,10774905663.51142,-15171875531.51559,12053065338.62167,-5124939663.577472,913311935.9512032,67.5],
    [0.00337398766765,111320.7020202162,4481351.045890365,-23393751.19931662,79682215.47186455,-115964993.2797253,97236711.15602145,-43661946.33752821,8477230.501135234,52.5],
    [0.00220636496208,111320.7020209128,51751.86112841131,3796837.749470245,992013.7397791013,-1221952.21711287,1340652.697009075,-620943.6990984312,144416.9293806241,37.5],
    [-0.0003441963504368392,111320.7020576856,278.2353980772752,2485758.690035394,6070.750963243378,54821.18345352118,9540.606633304236,-2710.55326746645,1405.483844121726,22.5],
    [-0.0003218135878613132,111320.7020701615,0.00369383431289,823725.6402795718,0.46104986909093,2351.343141331292,1.58060784298199,8.77738589078284,0.37238884252424,7.45]
  ];
  var c = MC[MC.length - 1];
  for (var bi = 0; bi < BAND.length; bi++) { if (lat >= BAND[bi]) { c = MC[bi]; break; } }
  var Tm = c[0] + c[1] * Math.abs(lng);
  var Cc = Math.abs(lat) / c[9], C2 = Cc*Cc, C3 = C2*Cc, C4 = C2*C2, C5 = C4*Cc, C6 = C3*C3;
  var Fm = c[2] + c[3]*Cc + c[4]*C2 + c[5]*C3 + c[6]*C4 + c[7]*C5 + c[8]*C6;
  return [Tm * (lng < 0 ? -1 : 1), Fm * (lat < 0 ? -1 : 1)];
}

function baiduStreetview(lng, lat, heading) {
  var mc = ll2mc(lng, lat), mx = mc[0], my = mc[1];
  return svByMc(mx, my, heading);
}

 /** 直接吃百度墨卡托坐标(mx,my)的街景抓取。POI 搜索 HTML 里已带墨卡托坐标，
  *  不用再从经纬度转一次。qsdata→sdata→pdata 瓦片拼全景。 */
 function svByMc(mx, my, heading) {
   var H = { 'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/122.0.0.0 Safari/537.36', 'Referer': 'https://map.baidu.com/' };
   function jget(u) { return getText(u, { headers: H, timeout: 20000 }).then(function (t) { return JSON.parse(t); }); }
   function loadImg(dataUrl) {
     return new Promise(function (res, rej) {
       var im = new Image();
       im.onload = function () { res(im); };
       im.onerror = function () { rej(new Error('tile decode failed')); };
       im.src = dataUrl;
     });
   }
   var qsUrl = 'https://mapsv0.bdimg.com/?qt=qsdata&x=' + mx.toFixed(6) + '&y=' + my.toFixed(6);
   return jget(qsUrl).then(function (q) {
    if (!q || !q.content || !q.content.id) throw new Error('qsdata 无街景: ' + JSON.stringify((q && q.result) || {}));
    var sid = q.content.id;
    return jget('https://mapsv0.bdimg.com/?qt=sdata&sid=' + sid).then(function (sd) {
      var c0 = (sd && sd.content && (Array.isArray(sd.content) ? sd.content[0] : sd.content)) || {};
      var layers = c0.ImgLayer || [{ ImgLevel: 2 }];
      var best = layers.reduce(function (a, b) { return (b.ImgLevel > a.ImgLevel) ? b : a; }, layers[0]);
      var level = Math.min(best.ImgLevel, 2);              // 2 级 = 4×2 瓦片 = 2048×1024，够用且省请求
      var layout = { 1:[2,1], 2:[4,2], 3:[8,4], 4:[16,8] }[level] || [4,2];
      var cols = layout[0], rows = layout[1], z = level + 1; // z = ImgLevel + 1（关键）
      var tasks = [];
      for (var r = 0; r < rows; r++) for (var cc = 0; cc < cols; cc++) {
        tasks.push(imgData('https://mapsv0.bdimg.com/?qt=pdata&sid=' + sid + '&pos=' + r + '_' + cc + '&z=' + z, 512, 'https://map.baidu.com/'));
      }
      return Promise.all(tasks).then(function (urls) {
        if (urls.length !== cols * rows) throw new Error('瓦片数不足 ' + urls.length);
        return Promise.all(urls.map(loadImg));
      }).then(function (imgs) {
        var W = cols*512, Hh = rows*512;
        var pano = document.createElement('canvas'); pano.width = W; pano.height = Hh;
        var pc = pano.getContext('2d');
        imgs.forEach(function (im, k) { pc.drawImage(im, (k%cols)*512, Math.floor(k/cols)*512, 512, 512); });
        if (heading === null || heading === undefined || heading === '') {
          // 全景原图 2048×1024 太大，缩到 1280×640 省 token，细节仍够比对建筑轮廓
          var small = document.createElement('canvas'); small.width = 1280; small.height = 640;
          small.getContext('2d').drawImage(pano, 0, 0, 1280, 640);
          return small.toDataURL('image/jpeg', 0.85);
        }
        // 透视切片：全景第 0 列 = 采集车 Heading 的左侧，偏移 (90 - Heading)
        var car = Number(c0.Heading) || 0, off = (90 - car) % 360;
        var cx = (((Number(heading) + off) % 360) + 360) % 360 / 360 * W;
        var half = W/8, y0 = Math.round(Hh*0.36), y1 = Math.round(Hh*0.86);
        var out = document.createElement('canvas'); out.width = Math.round(half*2); out.height = y1-y0;
        var oc = out.getContext('2d');
        var x0 = ((cx - half) % W + W) % W;
        var s1 = Math.min(half*2, W - x0);
        oc.drawImage(pano, x0, y0, s1, y1-y0, 0, 0, s1, y1-y0);
        if (s1 < half*2) oc.drawImage(pano, 0, y0, half*2 - s1, y1-y0, s1, 0, half*2 - s1, y1-y0);
        return out.toDataURL('image/jpeg', 0.92);
      }).then(function (du) { return String(du).replace(/^data:image\/[a-zA-Z0-9+.-]+;base64,/, ''); });
    });
  });
}

/** 16 向环视合成大图：以某点为中心，等距取 16 个方向的街景透视图，
 *  拼成 4x4 一张大图（每格标注方位角），一次附给模型，看完整 360° 环境。
 *  radius 米（默认 60）；heading 省略表示取各方向各自朝向。 */
function svRing(lng, lat, radius) {
  var mc = ll2mc(lng, lat), mx = mc[0], my = mc[1];
  var R = Math.max(20, Math.min(300, Number(radius) || 60)); // 墨卡托近似米
  var HEADS = [0,45,90,135,180,225,270,315, 20,65,110,155,200,245,290,335];
  var jobs = HEADS.map(function (hd) {
    var rad = hd * Math.PI / 180;
    var px = mx + Math.sin(rad) * R, py = my + Math.cos(rad) * R; // 北=+y，东=+x
    return svByMc(px, py, hd).then(function (b64) { return { hd: hd, b64: b64 }; })
      .catch(function () { return { hd: hd, b64: '' }; });
  });
  return Promise.all(jobs).then(function (rs) {
    var good = rs.filter(function (x) { return x.b64 && x.b64.length > 500; });
    if (!good.length) throw new Error('周围 16 向均无街景采集');
    var cellW = 480, cellH = 300, cols = 4, rows = 4;
    var out = document.createElement('canvas');
    out.width = cellW * cols; out.height = cellH * rows;
    var ctx = out.getContext('2d');
    ctx.fillStyle = '#111'; ctx.fillRect(0, 0, out.width, out.height);
    function load(b64) { return new Promise(function (res) { var im = new Image(); im.onload=function(){res(im);}; im.onerror=function(){res(null);}; im.src='data:image/jpeg;base64,'+b64; }); }
    return Promise.all(good.map(function (x) { return load(x.b64); })).then(function (imgs) {
      imgs.forEach(function (im, k) {
        var col = k % cols, row = Math.floor(k / cols);
        var x = col * cellW, y = row * cellH;
        if (im) {
          var iw = im.width, ih = im.height, s = Math.min(cellW / iw, cellH / ih);
          var dw = iw * s, dh = ih * s;
          ctx.drawImage(im, x + (cellW - dw) / 2, y + (cellH - dh) / 2, dw, dh);
        }
        ctx.fillStyle = 'rgba(0,0,0,.6)'; ctx.fillRect(x, y, 64, 22);
        ctx.fillStyle = '#ffd479'; ctx.font = '14px sans-serif';
        ctx.fillText(String(good[k].hd).replace(/^(\d)$/, '00$1').replace(/^(\d\d)$/, '0$1') + '°', x + 6, y + 16);
      });
      return String(out.toDataURL('image/jpeg', 0.82)).replace(/^data:image\/[a-zA-Z0-9+.-]+;base64,/, '');
    });
  });
}

function baiduMcToLL(x, y) {
  var MCBAND = [12890594.86, 8362377.87, 5591021, 3481989.83, 1678043.12, 0];
  var MC2LL = [
    [1.410526172116255e-8,8.98305509648872e-6,-1.9939833816331,200.9824383106796,-187.2403703815547,91.6087516669843,-23.38765649603339,2.57121317296198,-0.03801003308653,17337981.2],
    [-7.435856389565537e-9,8.983055097726239e-6,-0.78625201886289,96.32687599759846,-1.85204757529826,-59.36935905485877,47.40033549296737,-16.50741931063887,2.28786674699375,10260144.86],
    [-3.030883460898826e-8,8.98305509983578e-6,0.30071316287616,59.74293618442277,7.357984074871,-25.38371002664745,13.45380521110908,-3.29883767235584,0.32710905363475,6856817.37],
    [-1.981981304930552e-8,8.983055099779535e-6,0.03278182852591,40.31678527705744,0.65659298677277,-4.44255534477492,0.85341911805263,0.12923347998204,-0.04625736007561,4482777.06],
    [3.09191371068437e-9,8.983055096812155e-6,0.00006995724062,23.10934304144901,-0.00023663490511,-0.6321817810242,-0.00663494467273,0.03430082397953,-0.00466043876332,2555164.4],
    [2.890871144776878e-9,8.983055095805407e-6,-3.068298e-8,7.47137025468032,-0.00000353937994,-0.02145144861037,-0.00001234426596,0.00010322952773,-0.00000323890364,826088.5]
  ];
  var mx = x / 100, my = y / 100, band = 5, i, j;
  for (j = 0; j < MCBAND.length; j++) { if (my >= MCBAND[j]) { band = j; break; } }
  var c = MC2LL[band];
  var e = c[0] + c[1] * Math.abs(mx);
  if (mx < 0) e = -e;
  i = Math.abs(my) / c[9];
  var aw = c[2]+c[3]*i+c[4]*i*i+c[5]*i*i*i+c[6]*i*i*i*i+c[7]*i*i*i*i*i+c[8]*i*i*i*i*i*i;
  if (my < 0) aw = -aw;
  return { lng: e, lat: aw };
}

// BD09 经纬度 -> 百度墨卡托米制坐标（牛顿反解，返回 {mx,my}）
function _bd09ToMcMeters(lng, lat) {
  var MCBAND = [12890594.86, 8362377.87, 5591021, 3481989.83, 1678043.12, 0];
  var MC2LL = [
    [1.410526172116255e-8,8.98305509648872e-6,-1.9939833816331,200.9824383106796,-187.2403703815547,91.6087516669843,-23.38765649603339,2.57121317296198,-0.03801003308653,17337981.2],
    [-7.435856389565537e-9,8.983055097726239e-6,-0.78625201886289,96.32687599759846,-1.85204757529826,-59.36935905485877,47.40033549296737,-16.50741931063887,2.28786674699375,10260144.86],
    [-3.030883460898826e-8,8.98305509983578e-6,0.30071316287616,59.74293618442277,7.357984074871,-25.38371002664745,13.45380521110908,-3.29883767235584,0.32710905363475,6856817.37],
    [-1.981981304930552e-8,8.983055099779535e-6,0.03278182852591,40.31678527705744,0.65659298677277,-4.44255534477492,0.85341911805263,0.12923347998204,-0.04625736007561,4482777.06],
    [3.09191371068437e-9,8.983055096812155e-6,0.00006995724062,23.10934304144901,-0.00023663490511,-0.6321817810242,-0.00663494467273,0.03430082397953,-0.00466043876332,2555164.4],
    [2.890871144776878e-9,8.983055095805407e-6,-3.068298e-8,7.47137025468032,-0.00000353937994,-0.02145144861037,-0.00001234426596,0.00010322952773,-0.00000323890364,826088.5]
  ];
  var rad = lat * Math.PI / 180;
  var my = Math.log(Math.tan(Math.PI/4 + rad/2)) * 20037508.34 / Math.PI;
  var k, j, band, c, t, f, fp, d, t2,t3,t4,t5, yn;
  for (k = 0; k < 24; k++) {
    band = 5;
    for (j = 0; j < MCBAND.length; j++) { if (my >= MCBAND[j]) { band = j; break; } }
    c = MC2LL[band];
    t = Math.abs(my) / c[9];
    for (j = 0; j < 24; j++) {
      t2=t*t; t3=t2*t; t4=t2*t2; t5=t4*t;
      f = c[2]+c[3]*t+c[4]*t2+c[5]*t3+c[6]*t4+c[7]*t5+c[8]*t3*t3-Math.abs(lat);
      fp = c[3]+2*c[4]*t+3*c[5]*t2+4*c[6]*t3+5*c[7]*t4+6*c[8]*t5;
      if (Math.abs(fp) < 1e-12) break;
      d = f/fp; t -= d;
      if (Math.abs(d) < 1e-12) break;
    }
    yn = t * c[9];
    if (lat < 0) yn = -yn;
    if (Math.abs(yn-my) < 1e-7) { my = yn; break; }
    my = yn;
  }
  band = 5;
  for (j = 0; j < MCBAND.length; j++) { if (my >= MCBAND[j]) { band = j; break; } }
  c = MC2LL[band];
  var mx = (Math.abs(lng)-c[0])/c[1];
  if (lng < 0) mx = -mx;
  return { mx: mx, my: my };
}

// 3x3 百度卫星瓦片拼接 -> Promise<base64 JPEG>（不含 data: 前缀）
// 依赖当前 tools.js 作用域里的 T.imgData(url, maxSide, referer) -> Promise<dataUrl>
function baiduSatellite(lng, lat, z) {
  z = z || 17;
  var mc = _bd09ToMcMeters(lng, lat);
  var res = 256 * Math.pow(2, 18 - z);
  var tx = Math.floor(mc.mx / res), ty = Math.floor(mc.my / res);
  var jobs = [], r, c;
  // 百度 my 向北增大、图像 y 向下增大：canvas 顶行=ty+1(更北)，底行=ty-1(更南)
  for (r = 1; r >= -1; r--) {
    for (c = -1; c <= 1; c++) {
      (function (tyi, txi) {
        var s = (Math.abs(txi) + Math.abs(tyi)) % 10;
        var url = 'https://shangetu' + s + '.map.bdimg.com/it/u=x=' + txi +
                  ';y=' + tyi + ';z=' + z + ';v=009;type=sate&fm=46';
        jobs.push(imgData(url, 0, 'https://map.baidu.com/'));
      })(ty + r, tx + c);
    }
  }
  return Promise.all(jobs).then(function (dataUrls) {
    return new Promise(function (resolve, reject) {
      var cv = document.createElement('canvas');
      cv.width = 768; cv.height = 768;
      var ctx = cv.getContext('2d');
      var pending = 9, idx = 0;
      dataUrls.forEach(function (du, i) {
        var im = new Image();
        im.onload = function () {
          ctx.drawImage(im, (i % 3) * 256, Math.floor(i / 3) * 256, 256, 256);
          if (--pending === 0) {
            var data = cv.toDataURL('image/jpeg', 0.9);
            resolve(data.slice(data.indexOf(',') + 1)); // 纯 base64
          }
        };
        im.onerror = function () { reject(new Error('tile image load failed #' + i)); };
        im.src = du;
      });
    });
  });
}


  /** 百度地名→BD09坐标（移动端搜索页，免AK），专供街景/卫星验证用。 */
  function baiduGeocode(name, city) {
    var kw = String(name || '');
    var u = 'https://map.baidu.com/mobile/webapp/search/search/qt=s&wd=' + encodeURIComponent(kw) +
            '&newmap=1&ie=utf-8';
    return getText(u, { headers: { Referer: 'https://map.baidu.com/' }, timeout: 20000 }).then(function (txt) {
      var t = String(txt || ''), out = [], seen = {};
      // 每个 POI 块：从 "name":"..." 往后找 "x":mcX,"y":mcY；MC 是米*100
      var re = /"name":"((?:\\.|[^"\\]){1,40})"[\s\S]{0,900}?"x":(\d{9,11}),"y":(\d{8,11})/g, m, n = 0;
      while ((m = re.exec(t)) && n < 8) {
        var raw = m[1].replace(/\\u([0-9a-fA-F]{4})/g, function (_, h) { return String.fromCharCode(parseInt(h, 16)); });
        // 过滤掉行政区类等噪声
        if (!raw || /^(郑州市|金水区|二七区|郑东新区|河南省|中国)$/.test(raw)) continue;
        // 注意：baiduMcToLL 内部已做 /100（移动端 POI 的 x,y 是 MC 米×100），这里传原始整数
        var ll = baiduMcToLL(Number(m[2]), Number(m[3]));
        var key = raw + '@' + ll.lng.toFixed(4);
        if (seen[key] || !ll.lng) continue;
        seen[key] = 1;
        out.push({ name: raw, lat: ll.lat, lon: ll.lng,
                   mcX: Number(m[2]), mcY: Number(m[3]), src: 'baidu-mobile' });
        n++;
      }
      return out;
    }).catch(function () { return []; });
  }

  /* ---------- 8. 网页正文抓取（给 AI 读） ---------- */
  function readPage(url) {
    return getText(url, { headers: { Referer: url } , timeout: 25000 }).then(function (html) {
      var t = String(html);
      t = t.replace(/<script[\s\S]*?<\/script>/gi, ' ').replace(/<style[\s\S]*?<\/style>/gi, ' ');
      t = t.replace(/<!--[\s\S]*?-->/g, ' ');
      t = t.replace(/<\/(p|div|li|h[1-6]|tr|br)>/gi, '\n');
      t = stripTags(t.replace(/\n{2,}/g, '\n'));
      return t.slice(0, 6000);
    });
  }

  G.Tools = {
    xdChat: xdChat, xdCancel: xdCancel, xdCount: xdCount, xdAccounts: xdAccounts, xdCredits: xdCredits, enableBackground: enableBackground,
    reverseGeo: reverseGeo, poiStreet: poiStreet,
    bingSearch: bingSearch, imageSearch360: imageSearch360, imageSearchBing: imageSearchBing,
    douyin: douyin, baiduPoi: baiduPoi, geocode: geocode, mapTile: mapTile,
    weatherOn: weatherOn, imgData: imgData, getText: getText, readPage: readPage,
    mapLoadBaidu: mapLoadBaidu, mapJs: mapJs, mapShot: mapShot, mapSearchShot: mapSearchShot, mapExtract: mapExtract,
    baiduMapLive: baiduMapLive, baiduStreetview: baiduStreetview, svByMc: svByMc, svRing: svRing, ll2mc: ll2mc,
    baiduMcToLL: baiduMcToLL, baiduSatellite: baiduSatellite, baiduGeocode: baiduGeocode,
    decode: decode, stripTags: stripTags
  };
})(window);
