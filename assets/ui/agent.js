/* ===== 寻地 · Agent：多协议模型客户端 + 工具循环 ===== */
(function (G) {
  'use strict';

  var T = G.Tools;

  /* ---------- 工具定义（给模型看的 schema） ---------- */
  var TOOLS = [
    { name: 'web_search', desc: '必应网页搜索，查"某涂装/某标志/某车型属于哪个城市"这类唯一性问题。返回标题+摘要+链接。',
      props: { query: { type: 'string', description: '搜索词，中文为佳' } }, req: ['query'],
      run: function (a) { return T.bingSearch(a.query, 10); } },

    { name: 'image_search', desc: '图片搜索（360图+必应图），用于实景比对：公交涂装、站台、桥、地铁出口、路牌样式。前几张缩略图会作为图片附给下一轮，你必须亲自看图比对。可翻页。',
      props: { query: { type: 'string' }, page: { type: 'integer', description: '第几页，从0开始' } }, req: ['query'],
      run: function (a) {
        var p = a.page || 0;
        return Promise.all([T.imageSearch360(a.query, p).catch(function () { return []; }),
                            T.imageSearchBing(a.query, p).catch(function () { return []; })])
          .then(function (r) {
            var all = (r[0] || []).concat(r[1] || []);
            var seen = {}, out = [];
            all.forEach(function (x) { if (!seen[x.thumb]) { seen[x.thumb] = 1; out.push({ title: x.title, thumb: x.thumb, full: x.full || x.thumb, from: x.from }); } });
            var top = out.slice(0, 24);
            // 下载前 6 张缩略图，作为 imageB64 附给视觉模型真正"看到"图
            var picks = top.slice(0, 6);
            return Promise.all(picks.map(function (x, idx) {
              return T.imgData(x.thumb, 400, x.from === '360图' ? 'https://image.so.com/' : 'https://cn.bing.com/').then(function (du) {
                var b64 = String(du || '').replace(/^data:image\/[a-zA-Z0-9+.-]+;base64,/, '');
                return { idx: idx, title: x.title, from: x.from, imageB64: b64 };
              }).catch(function () { return null; });
            })).then(function (imgs) {
              var ok = imgs.filter(function (x) { return x && x.imageB64 && x.imageB64.length > 200; });
              return { query: a.query, page: p, count: out.length,
                       images: top.map(function (x, i) { return { i: i, title: x.title, from: x.from, url: x.full }; }),
                       imageB64s: ok.map(function (x) { return x.imageB64; }),
                       note: ok.length ? '已附 ' + ok.length + ' 张搜索图在下方，请逐张看图比对（车身颜色/招牌/站台/地形），不要只读标题猜。' : (out.length ? '取到 ' + out.length + ' 条结果但图片下载失败，换说法再试' : '该关键词没有取到图，换个说法再试') };
            });
          });
      } },

    { name: 'douyin_search', desc: '抖音搜索封面墙：中国人拍的POV视频/图文极多，适合比对公交、站台、地铁车头、街景。返回封面图与标题。',
      props: { query: { type: 'string' }, kind: { type: 'string', enum: ['video', 'image', 'ai'], description: 'video=视频 image=图文 ai=AI搜索' } },
      req: ['query'],
      run: function (a) { return T.douyin(a.query, a.kind || 'video'); } },

    { name: 'map_live', desc: '★百度地图实况搜索★：直接读百度地图搜索结果的真实 POI 列表（服务端直出、无验证码）。比 baidu_poi 更准，能看到「某街道/某店/某地标到底在哪个城市」。查到候选地名后用它核对是否真实存在、属于哪个城市。',
      props: { query: { type: 'string', description: '搜索词，如「广安市 出租车」「农业路大桥」' },
               city: { type: 'string', description: '可选城市限定' } }, req: ['query'],
      run: function (a) { return T.baiduMapLive(a.query, a.city); } },

    { name: 'baidu_poi', desc: '百度地图POI联想，返回地点名称+所在城市/区县。用于"店名→城市区县"的快速判定。',
      props: { query: { type: 'string' } }, req: ['query'],
      run: function (a) { return T.baiduPoi(a.query).then(function (r) { return r.slice(0, 12); }); } },

    { name: 'geocode', desc: '地名→经纬度（OSM + Open-Meteo）。返回地名、行政区、国家、lat/lon。',
      props: { name: { type: 'string' } }, req: ['name'],
      run: function (a) { return T.geocode(a.name); } },

    { name: 'reverse_geo', desc: '经纬度 → 省/市/区县/街道（免 Key，中文）。定位到街道必须用它核对，不要凭空写地名。',
      props: { lat: { type: 'number' }, lon: { type: 'number' } }, req: ['lat', 'lon'],
      run: function (a) { return T.reverseGeo(a.lat, a.lon); } },

    { name: 'poi_street', desc: '拿店名/地标名查百度 POI，返回城市+区县+精确名称。可带 city 限定词（强烈建议）：不带城市会返回全国无关结果。',
      props: { name: { type: 'string' }, city: { type: 'string', description: '可选，城市或省份限定，如「广安」「四川省」' } },
      req: ['name'],
      run: function (a) { return T.poiStreet(a.name, a.city); } },

    { name: 'map_tile', desc: '按经纬度取静态地图瓦片（高德底图），用于核对河流/主干道/铁路的相对位置。瓦片会显示给用户。',
      props: { lat: { type: 'number' }, lon: { type: 'number' }, zoom: { type: 'integer', description: '3-17，区域看7，街道看16' } },
      req: ['lat', 'lon'],
      run: function (a) { return T.mapTile(a.lat, a.lon, a.zoom || 14).then(function (r) {
        return { ok: !!r.dataUrl, zoom: r.zoom, center: r.center, note: '瓦片已显示给用户' }; }); } },

    { name: 'map_browse', desc: '★让 AI 亲自操作百度地图★：搜关键词，返回百度地图真实 POI 列表 + 实景图（图会附在下一轮，你要亲自看图核对车身颜色/招牌/街道）。用户不能操作，全由你完成。适合核对「某店在某市」「这条街长什么样」「周边地标」。',
      props: { keyword: { type: 'string', description: '搜索关键词，如「广安市 华为体验店」' },
               city: { type: 'string', description: '可选城市限定，如「广安」' } },
      req: ['keyword'],
      run: function (a) {
        // 硬通道走服务端直出 HTML（可靠、无验证码、带实景图）；失败才回退隐藏 WebView 截图
        return T.baiduMapLive(a.keyword, a.city).then(function (r) {
          if (r && r.ok && (r.count > 0 || (r.images && r.images.length))) {
            return {
              ok: true, keyword: a.keyword, city: a.city || '',
              read: (r.poi || []).join('\n') + (r.cities && r.cities.length ? '\n城市：' + r.cities.join('/') : ''),
              images: r.images || [],
              note: r.note || '百度地图 POI 与实景图已附在下一轮，请直接看图核对。'
            };
          }
          // 回退隐藏浏览器截图
          return T.mapExtract(a.keyword, a.city).then(function (m) {
            if (!m) return { ok: false, error: '百度地图无结果且地图浏览器未就绪' };
            return { ok: true, keyword: a.keyword, city: a.city || '', read: m.text || '',
                     imageB64: m.imageB64 || '', note: '地图页面图已附在下一轮，请直接看图。' };
          });
        }).catch(function () {
          return T.mapExtract(a.keyword, a.city).then(function (m) {
            return m ? { ok: true, read: m.text || '', imageB64: m.imageB64 || '' } : { ok: false, error: '地图不可用' };
          });
        });
      } },

    { name: 'verify_place', desc: '★★★最省事的验证工具★★★ 你只需给一个地名（城市/建筑/地铁站/路段名），App自动用百度搜出该地名的精确坐标，然后同时拉该点的百度实拍街景 + 卫星俯视图，两张图都附在下一轮给你亲自看。用这个把你猜到的候选地点逐个验证：对上了就收敛，对不上换下一个。参数只要 name，别填经纬度。',
      props: { name: { type: 'string', description: '画面里读到的候选地名（桥/店/站/路段），例如你辨认出的那个名字' },
               city: { type: 'string', description: '可选，城市限定词，如 郑州' } },
      req: ['name'],
      run: function (a) {
        return T.baiduGeocode(a.name, a.city || '').then(function (places) {
          if (!places || !places.length) return { ok: false, error: '没找到这个地名，换个说法或加城市名再试' };
          var cand = places.slice(0, 3); // 取前3个候选
          var jobs = [];
          cand.forEach(function (pl, i) {
            jobs.push(T.baiduStreetview(pl.lon, pl.lat, null).then(function (sv) {
              return T.baiduSatellite(pl.lon, pl.lat, 17).then(function (sa) {
                return { rank: i + 1, name: pl.name, lat: pl.lat, lon: pl.lon,
                         streetB64: sv || '', satB64: sa || '' };
              }).catch(function () { return { rank: i + 1, name: pl.name, lat: pl.lat, lon: pl.lon, streetB64: sv || '', satB64: '' }; });
            }).catch(function () { return null; }));
          });
          return Promise.all(jobs).then(function (rs) {
            var ok = rs.filter(function (x) { return x && (x.streetB64 || x.satB64); });
            if (!ok.length) return { ok: false, error: '地名找到了但街景和卫星图都拉不到，换工具试' };
            return { ok: true, query: a.name,
                     places: ok.map(function (x) { return { rank: x.rank, name: x.name, lat: x.lat, lon: x.lon }; }),
                     imageB64s: ok.reduce(function (arr, x) {
                       if (x.streetB64 && String(x.streetB64).length > 500) arr.push(x.streetB64);
                       if (x.satB64 && String(x.satB64).length > 500) arr.push(x.satB64);
                       return arr;
                     }, []),
                     note: '已附 ' + ok.length + ' 个候选地点的街景/卫星实拍图（按顺序：每个地点的街景、卫星）。请逐张看图，找出与原图建筑/道路/树木/立交桥对得上的那个，给出它的名字和坐标。' };
          });
        }).catch(function (e) { return { ok: false, error: String(e && e.message || e) }; });
      } },

    { name: 'street_view', desc: '★★百度街景全景★★ 给定经纬度，拉取该点的真实街景照片（免Key，百度采集车实拍），图会附在下一轮，你必须亲自看图与原图逐项比对：建筑外形、道路、行道树、公交站、店面。定位到候选点后用这个做最终确认，这是最强的 verification 武器。入参经纬度必须是百度BD09坐标（用geocode或poi得到的lat/lon即可）。',
      props: { lat: { type: 'number', description: 'BD09纬度' }, lon: { type: 'number', description: 'BD09经度' },
               heading: { type: 'integer', description: '可选，朝向角度0-359（0北90东180南270西）；省略则返回360度全景' } },
      req: ['lat', 'lon'],
      run: function (a) { return T.baiduStreetview(a.lon, a.lat, a.heading).then(function (b64) {
        if (!b64 || b64.length < 500) return { ok: false, error: '该点附近无百度街景采集' };
        return { ok: true, lat: a.lat, lon: a.lon, heading: a.heading === undefined ? null : a.heading,
                 imageB64: b64, note: '已附上该坐标的百度街景实拍图，请与原图逐项比对建筑/道路/树木/站台。' };
      }).catch(function (e) { return { ok: false, error: String(e && e.message || e) }; }); } },

    { name: 'surround_16', desc: '★★16向环视合成大图★★ 给定经纬度，自动在该点周围取16个方向（每22.5°）的百度街景，拼成一张4x4大图（每格标注方位角），一次看完整360°环境。用来快速比对原图周围的建筑、路口、店铺、天桥，选对方向再调用 street_view 看细图。参数是百度BD09经纬度（geocode/poi返回的lat/lon即可）。',
      props: { lat: { type: 'number', description: 'BD09纬度' }, lon: { type: 'number', description: 'BD09经度' },
               radius: { type: 'integer', description: '可选，取景半径米，默认60，范围20-300' } },
      req: ['lat', 'lon'],
      run: function (a) { return T.svRing(a.lon, a.lat, a.radius).then(function (b64) {
        if (!b64 || b64.length < 1000) return { ok: false, error: '周围无街景采集' };
        return { ok: true, lat: a.lat, lon: a.lon,
                 imageB64: b64, note: '已附该点周围16个方向的街景合成大图（4x4，每格标注方位角）。请逐格看，比对原图里拍到的方向、建筑、道路，选出最像的方位角，再用 street_view 看那一路的细图。' };
      }).catch(function (e) { return { ok: false, error: String(e && e.message || e) }; }); } },

    { name: 'satellite_view', desc: '★★百度卫星图★★ 给定经纬度拉取该点3x3卫星俯视图（768x768，免Key），图附在下一轮。用来核对建筑屋顶形状、道路走向、立交桥位置，与原图里远处地标做俯视比对。参数是百度BD09经纬度（geocode/poi返回的lat/lon即可）。',
      props: { lat: { type: 'number', description: 'BD09纬度' }, lon: { type: 'number', description: 'BD09经度' },
               z: { type: 'integer', description: '可选缩放级别15-18，越大越近，默认17' } },
      req: ['lat', 'lon'],
      run: function (a) { return T.baiduSatellite(a.lon, a.lat, a.z || 17).then(function (b64) {
        if (!b64 || b64.length < 500) return { ok: false, error: '该点无卫星图' };
        return { ok: true, lat: a.lat, lon: a.lon, z: a.z || 17, imageB64: b64,
                 note: '已附该坐标卫星俯视图，请与原图远处建筑/立交桥/道路走向比对。' };
      }).catch(function (e) { return { ok: false, error: String(e && e.message || e) }; }); } },

    { name: 'weather_history', desc: '查某地某天的实况天气（是否有雨/雪）。用来验证"图里在下雨+有日期"的假设。',
      props: { lat: { type: 'number' }, lon: { type: 'number' }, date: { type: 'string', description: 'YYYY-MM-DD' } },
      req: ['lat', 'lon', 'date'],
      run: function (a) { return T.weatherOn(a.lat, a.lon, a.date); } },

    { name: 'read_page', desc: '抓取网页正文（纯文本，最多6000字），读百科/贴吧/新闻里的细节。',
      props: { url: { type: 'string' } }, req: ['url'],
      run: function (a) { return T.readPage(a.url); } },

    { name: 'area_code', desc: '★突破口工具★ 出租车顶灯/座机上的区号数字反查城市。输入能看清的几位数字（如 26 / 826 / 0826），返回所有「去0区号包含该串」的城市。例：26→四川广安(0826)；28→成都(028)/潜江·天门·仙桃(0728)；29→西安(029)/葫芦岛(0429)。看清两三位就能大幅缩小范围。',
      props: { digits: { type: 'string', description: '顶灯或号码上能辨认的数字串，如 "26" 或 "0826"' } },
      req: ['digits'],
      run: function (a) { return Promise.resolve(G.GeoTables ? G.GeoTables.areaCode(a.digits) : []); } },

    { name: 'plate_code', desc: '★突破口工具★ 车牌反查城市。画面里车牌首字（省简称）被挡但第二个字母能看清时，用 省简称+字母 查地市。例：川X→四川广安；鄂A→武汉。也可只给省简称看该省全部字母对应城市。',
      props: { province: { type: 'string', description: '省份简称，如 "川" "鄂"；也可直接写 "川X"' },
               letter: { type: 'string', description: '车牌第二个字母，如 "X"（可省略，省略则返回该省全部）' } },
      req: ['province'],
      run: function (a) {
        if (!G.GeoTables) return Promise.resolve([]);
        if (!a.letter) return Promise.resolve({ province: a.province, cities: G.GeoTables.plateProvince(a.province) });
        return Promise.resolve(G.GeoTables.plateCode(a.province, a.letter));
      } },

    { name: 'pin_location', desc: '把当前结论钉到地图上并展示给用户。推理出候选地点后就调用，可多次。',
      props: { place: { type: 'string' }, lat: { type: 'number' }, lon: { type: 'number' },
               note: { type: 'string', description: '一句话说明依据' } },
      req: ['place', 'lat', 'lon'],
      run: function (a) { G.UI && G.UI.addPin && G.UI.addPin(a); return { pinned: a.place, at: [a.lat, a.lon] }; } }
  ];

  function toolSpecs() {
    return TOOLS.map(function (t) {
      var properties = {};
      Object.keys(t.props).forEach(function (k) { properties[k] = t.props[k]; });
      return { type: 'function', function: { name: t.name, description: t.desc, parameters: { type: 'object', properties: properties, required: t.req } } };
    });
  }

  function runTool(name, args) {
    for (var i = 0; i < TOOLS.length; i++) {
      if (TOOLS[i].name === name) {
        return Promise.resolve().then(function () { return TOOLS[i].run(args || {}); })
          .then(function (r) { return { ok: true, data: r }; })
          .catch(function (e) { return { ok: false, error: String(e && e.message || e) }; });
      }
    }
    return Promise.resolve({ ok: false, error: '未知工具 ' + name });
  }

  function compact(v, max) {
    if (v === null || v === undefined) return '';
    var s = typeof v === 'string' ? v : JSON.stringify(v);
    if (s.length > (max || 4000)) s = s.slice(0, max || 4000) + '…[已截断]';
    return s;
  }

  /* ---------- 协议适配 ---------- */
  function chatOpenAI(cfg, body) {
    var url = (cfg.baseUrl || '').replace(/\/+$/, '');
    if (!/\/chat\/completions$/.test(url)) url += '/chat/completions';
    return T.getText(url, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + cfg.apiKey },
      body: JSON.stringify(body), timeout: 120000
    }).then(function (t) {
      var r;
      try { r = JSON.parse(t); } catch (e) { throw new Error('模型返回不是JSON：' + t.slice(0, 160)); }
      if (r.error) throw new Error(r.error.message || JSON.stringify(r.error));
      var m = ((r.choices || [])[0] || {}).message || {};
      return { text: m.content || '', calls: (m.tool_calls || []).map(function (c) {
        var args = {};
        try { args = JSON.parse((c.function || {}).arguments || '{}'); } catch (e) {}
        return { id: c.id, name: (c.function || {}).name, args: args };
      }) };
    });
  }

  function chatAnthropic(cfg, sys, msgs, tools) {
    var url = (cfg.baseUrl || 'https://api.anthropic.com').replace(/\/+$/, '');
    url = /\/v1\/messages$/.test(url) ? url : url + '/v1/messages';
    var body = {
      model: cfg.model, max_tokens: 2048, system: sys, messages: msgs,
      tools: tools.map(function (t) {
        return { name: t.function.name, description: t.function.description, input_schema: t.function.parameters };
      })
    };
    return T.getText(url, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'x-api-key': cfg.apiKey, 'anthropic-version': '2023-06-01' },
      body: JSON.stringify(body), timeout: 120000
    }).then(function (t) {
      var r;
      try { r = JSON.parse(t); } catch (e) { throw new Error('模型返回异常：' + t.slice(0, 160)); }
      if (r.error) throw new Error(r.error.message || 'anthropic error');
      var text = '', calls = [];
      (r.content || []).forEach(function (b) {
        if (b.type === 'text') text += b.text;
        else if (b.type === 'tool_use') calls.push({ id: b.id, name: b.name, args: b.input || {} });
      });
      return { text: text, calls: calls, raw: r.content };
    });
  }

  function chatGemini(cfg, sys, msgs, tools) {
    var base = (cfg.baseUrl || 'https://generativelanguage.googleapis.com').replace(/\/+$/, '');
    var url = base + '/v1beta/models/' + encodeURIComponent(cfg.model) + ':generateContent?key=' + encodeURIComponent(cfg.apiKey);
    var contents = msgs.map(function (m) {
      return { role: m.role === 'assistant' ? 'model' : 'user', parts: m.parts };
    });
    var body = {
      systemInstruction: { parts: [{ text: sys }] },
      contents: contents,
      tools: [{ functionDeclarations: tools.map(function (t) {
        return { name: t.function.name, description: t.function.description, parameters: t.function.parameters };
      }) }]
    };
    return T.getText(url, { method: 'POST', headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(body), timeout: 120000 }).then(function (t) {
      var r;
      try { r = JSON.parse(t); } catch (e) { throw new Error('模型返回异常：' + t.slice(0, 160)); }
      if (r.error) throw new Error(r.error.message || 'gemini error');
      var cand = ((r.candidates || [])[0] || {}), parts = ((cand.content || {}).parts) || [];
      var text = '', calls = [];
      parts.forEach(function (p) {
        if (p.text) text += p.text;
        if (p.functionCall) calls.push({ id: 'g' + Math.random().toString(36).slice(2, 9), name: p.functionCall.name, args: p.functionCall.args || {} });
      });
      return { text: text, calls: calls, parts: parts };
    });
  }

  /* ---------- xdpool（免 Key，移植自 dsh-xdpool） ---------- */
  function chatXdPool(cfg, sys, msgs, tools, forceFinal, onThought) {
    // 把统一消息压成单轮文本 + 一张图；网关只吃 stream
    var userText = '', images = [];
    msgs.forEach(function (m) {
      if (m.role === 'user' && m.content) {
        m.content.forEach(function (part) {
          if (part.type === 'text') userText += part.text + '\n';
          if (part.type === 'image_url' && part.image_url && part.image_url.url) {
            var u = String(part.image_url.url);
            var i = u.indexOf('base64,');
            if (i > 0) images.push(u.slice(i + 7));
          }
        });
      }
      if (m.role === 'tool') userText += '\n[工具返回] ' + String(m.content || '').slice(0, 3000) + '\n';
      if (m.role === 'assistant' && m.tool_calls) {
        userText += '\n[你调用了工具：' + m.tool_calls.map(function (c) { return c.function.name; }).join(', ') + ']\n';
      }
    });

    // 让模型按 JSON 决策下一步（网关不一定支持原生 tool_calls）
    var proto = [
      '你可以调用下列工具。允许先简短思考，但每轮最后必须给出一个 JSON 作为本轮决定：',
      JSON.stringify(tools.map(function (t) { return { name: t.function.name, desc: t.function.description, params: t.function.parameters }; })),
      '',
      '【怎么验证地点——照抄这个例子，别自己编经纬度】',
      '你从画面里读到或推断出某个候选地名（店名/桥名/站名/路段）→ 直接给：{"tool":"verify_place","args":{"name":"你读到的那个名字","city":"你推断的城市"}}；想看某类设施长相就用 map_browse(keyword="画面特征词", city="推断城市")。',
      '拿到候选点的经纬度后，先调用 surround_16(lat,lon) 看周围16向合成大图，选出与原图方向一致的方位角，再决定用 street_view 看哪个方向——别一上来就盲选一个朝向。',
      'App 会自动搜坐标、附街景和卫星图给你看。名字必须来自画面线索，绝不许凭空编；也别瞎填 lat/lon/附近定位/query 这种编造的参数。',
      '',
      '要查证就输出：{"tool":"工具名","args":{…}}（参数必须按上面 params 里写的字段名填，不能留空）',
      '能定论就输出最终结论 JSON（含 place/lat/lon/confidence 等字段）。',
      '系统只认最后一个 JSON；思考文字和 JSON 示例不算答案，别停在「我需要…」这种话上。'
    ].join('\n');
    if (forceFinal) {
      proto += '\n\n【这是最后一轮，禁止再调用任何工具。必须立刻输出最终结论 JSON：哪怕证据不足，也要把你目前能达到的最精确判断写进 place，并如实标注 confidence 和 level，同时用 nextChecks 列出还缺什么。绝对不要再输出 {"tool":...}。】';
    }

    // images 是 base64 数组：第 1 张是用户原图，后面是工具回灌的地图截图等。
    // 用 JSON 数组字符串传给原生桥，Java 端展开成多个 image_url content part。
    // 【关键修复】推理模型（hy4flash/kimi-k3 等）把绝大部分 token 花在 reasoning_content，
    // 实测 max_tokens=2000 时正文 content 完全为空 → App 判为 [THINKING] 丢弃 → 永远没答案。
    // 必须给足 token（实测 8000 时 hy4flash/kimi-k3 都能正常输出正文且结论正确）。
    var maxTok = forceFinal ? 5000 : 8000;
    // 本地也收集一份思考：手动结束取消 HTTP 后，用它兜底出结论
    var localThought = '';
    function collectThought(t) { localThought += t || ''; if (onThought) onThought(t); }
    return T.xdChat(cfg.model, sys + '\n\n' + proto, userText, JSON.stringify(images), maxTok, collectThought).then(function (r) {
      // 手动结束中断了 HTTP：把已收集到的思考/正文作为结果返回，让收敛轮出结论，不抛错
      if (r && r.error === '__CANCELLED__') {
        return { text: localThought || '', calls: [], cancelled: true };
      }
      if (!r || !r.ok) throw new Error((r && r.error) || 'xdpool 调用失败');
      var text = String(r.text || '');
      // Java 端把 reasoning 与正文分开了：[THINKING] 前缀=模型只思考没出正文
      if (text.indexOf('[THINKING]') === 0) {
        if (forceFinal) return { text: '推理模型把 token 全花在思考上，没能输出结论 JSON。换个更稳的模型（如 deepseek-v4.1-flash / kimi-k3）再试。', calls: [] };
        return { text: '', calls: [], needRetry: true };
      }
      var j = null;
      var f = text.match(/```(?:json)?\s*([\s\S]*?)```/);
      var raw = f ? f[1] : text;
      var i = raw.indexOf('{'), k = raw.lastIndexOf('}');
      if (i >= 0 && k > i) { try { j = JSON.parse(raw.slice(i, k + 1)); } catch (e) {} }
      if (j && j.tool) {
        return { text: '', calls: [{ id: 'xd' + Math.random().toString(36).slice(2, 8), name: j.tool, args: j.args || {} }] };
      }
      if (j && (j.place !== undefined || j.level !== undefined)) {
        return { text: text, calls: [] };
      }
      // 模型输出了说明文字却没有可执行 JSON（"我需要调用…先做…"）：非最后一轮时逼它重试
      if (!forceFinal) return { text: text, calls: [], needRetry: true };
      // 最后一轮仍无 JSON：把说明文字截断当正文，不让卡片显示整段思考
      return { text: text.slice(0, 200), calls: [] };
    });
  }

  /* ---------- 主循环 ---------- */
  function run(opts) {
    var cfg = opts.config, onEvent = opts.onEvent || function () {};
    // 轮次限制已移除：999 只是防死循环的安全阀，正常推理永不触及
    var maxRounds = opts.maxRounds || 999;
    var control = opts.control || {}; // { stopped:bool, interject:string } 手动结束 / 中途插话
    var transcript = [];
    var useAnthropic = cfg.protocol === 'anthropic';
    var useGemini = cfg.protocol === 'gemini';
    var useXdPool = cfg.protocol === 'xdpool';
    var tools = toolSpecs();

    // 统一消息
    var msgs = [];
    var firstUserText = opts.prompt;
    if (useXdPool) {
      msgs.push({ role: 'user', content: [
        { type: 'text', text: firstUserText },
        { type: 'image_url', image_url: { url: 'data:image/jpeg;base64,' + opts.imageB64 } }
      ] });
    } else if (useAnthropic) {
      msgs.push({ role: 'user', content: [
        { type: 'text', text: firstUserText },
        { type: 'image', source: { type: 'base64', media_type: 'image/jpeg', data: opts.imageB64 } }
      ] });
    } else if (useGemini) {
      msgs.push({ role: 'user', parts: [
        { text: firstUserText },
        { inlineData: { mimeType: 'image/jpeg', data: opts.imageB64 } }
      ] });
    } else {
      msgs.push({ role: 'user', content: [
        { type: 'text', text: firstUserText },
        { type: 'image_url', image_url: { url: 'data:image/jpeg;base64,' + opts.imageB64 } }
      ] });
    }

    var round = 0;
    var retryCount = 0;
    var lastThought = ''; // 本轮思考全文，供手动结束时兜底出结论

    // 思考实时回传：每个 reasoning delta 立刻送出，不节流、不截断，
    // 由 UI 侧追加到同一个 DOM 节点，连续显示完整思考过程。
    function onThought(t) {
      if (!t) return;
      lastThought += t;
      onEvent({ type: 'thought', text: t, delta: true });
    }

    function step(forceFinal) {
      // 手动结束：立刻转强制收敛轮，不再调用工具
      if (control.stopped && !forceFinal) { onEvent({ type: 'info', text: '你结束了推理，正在收敛结论…' }); forceFinal = true; }
      if (round >= maxRounds && !forceFinal) return Promise.resolve({ done: true, text: '', reason: '轮次用尽' });
      if (!forceFinal) round++;
      lastThought = '';
      onEvent({ type: 'thinking', round: round });

      // 中途插话：把用户的话作为一条 user 消息注入下一轮
      if (!forceFinal && control.interject) {
        var inj = String(control.interject); control.interject = '';
        msgs.push({ role: 'user', content: [{ type: 'text', text: '【用户中途补充，请据此调整推理方向】' + inj }] });
        onEvent({ type: 'info', text: '已收到你的插话：' + inj.slice(0, 40) });
      }

      var p;
      if (useXdPool) p = chatXdPool(cfg, opts.system, msgs, tools, !!forceFinal, onThought);
      else if (useAnthropic) p = chatAnthropic(cfg, opts.system, msgs, tools);
      else if (useGemini) p = chatGemini(cfg, opts.system, msgs, tools);
      else p = chatOpenAI(cfg, { model: cfg.model, messages: [{ role: 'system', content: opts.system + (forceFinal ? '\n\n这是最后一轮，禁止调用工具，直接输出最终结论 JSON。' : '') }].concat(msgs),
                                 tools: tools, tool_choice: forceFinal ? 'none' : 'auto', temperature: 0.25 });

      return p.then(function (res) {
        if (res.text) onEvent({ type: 'say', text: res.text });
        if (!res.calls || !res.calls.length) {
          // 模型只说了"我需要调用…"却没输出可执行 JSON：追加命令重发，最多 2 次
          if (res.needRetry && !forceFinal && retryCount < 2) {
            retryCount++;
            msgs.push({ role: 'user', content: [{ type: 'text',
              text: '你上一步只描述了打算做什么，没有输出可执行的 JSON。这不是答案。现在立刻二选一：' +
                    '①要查证就只输出 {"tool":"工具名","args":{…}}；' +
                    '②能定论就输出含 place/lat/lon/confidence/level/summary 的结论 JSON。' +
                    '不要再说"我需要""先做"，直接给 JSON。' }] });
            return step(false);
          }
          return { done: true, text: res.text };
        }
        retryCount = 0;
        // 强制收敛轮里模型仍想调工具：丢弃工具调用，把文本当结论用
        if (forceFinal) {
          // 手动结束 / 安全阀触发：文本空就用本轮思考兜底，避免 0% 空结论
          var finalText = res.text || lastThought || '';
          return { done: true, text: finalText, forced: true };
        }

        if (useXdPool) {
          msgs.push({ role: 'assistant', content: res.text });
        } else if (useAnthropic) {
          msgs.push({ role: 'assistant', content: res.raw });
        } else if (useGemini) {
          msgs.push({ role: 'assistant', parts: res.parts });
        } else {
          msgs.push({ role: 'assistant', content: res.text || null,
            tool_calls: res.calls.map(function (c) {
              return { id: c.id, type: 'function', function: { name: c.name, arguments: JSON.stringify(c.args) } };
            }) });
        }

        var results = [];
        var chain = Promise.resolve();
        res.calls.forEach(function (c) {
          chain = chain.then(function () {
            onEvent({ type: 'tool', name: c.name, args: c.args });
            return runTool(c.name, c.args).then(function (r) {
              onEvent({ type: 'toolResult', name: c.name, ok: r.ok, preview: compact(r.ok ? r.data : r.error, 220) });
              transcript.push({ tool: c.name, args: c.args, ok: r.ok });
              results.push({ call: c, result: r });
            });
          });
        });

        return chain.then(function () {
          // 收集所有工具返回的图片（imageB64 单张 / imageB64s 数组 / images[].imageB64 百度实景），
          // 从文本里剥离后统一附到下一轮，让视觉模型真正看到图。
          var collected = [];
          function takeImages(d, tag) {
            if (!d) return d;
            var clean = {};
            try { clean = JSON.parse(JSON.stringify(d)); } catch (e) { clean = d; }
            if (clean.imageB64) {
              if (String(clean.imageB64).length > 200) collected.push({ tag: tag, b64: clean.imageB64 });
              delete clean.imageB64;
            }
            if (clean.imageB64s && clean.imageB64s.length) {
              clean.imageB64s.forEach(function (b, i) {
                if (String(b).length > 200) collected.push({ tag: tag + '#' + i, b64: b });
              });
              delete clean.imageB64s;
            }
            if (clean.images && clean.images.length) {
              clean.images = clean.images.map(function (im) {
                if (im && im.imageB64) {
                  if (String(im.imageB64).length > 200) collected.push({ tag: (im.name || tag), b64: im.imageB64 });
                  var c = {}; for (var k in im) c[k] = im[k]; delete c.imageB64; return c;
                }
                return im;
              });
            }
            return clean;
          }
          var textParts = results.map(function (x) {
            var d = x.result.ok ? x.result.data : ('错误：' + x.result.error);
            var clean = takeImages(d, x.call.name);
            return x.call.name + ' => ' + compact(clean, 2500);
          });
          var attach = collected.slice(0, 6); // 最多附 6 张，控制体积
          if (useXdPool) {
            var parts = [{ type: 'text', text: '工具结果：\n' + textParts.join('\n') +
              (attach.length ? '\n（下方附了 ' + attach.length + ' 张工具实拍/搜索图，务必逐张看图核对，不要只读文字猜）'
                             : '\n（本轮工具未返回可看的图）') }];
            attach.forEach(function (im) {
              parts.push({ type: 'image_url', image_url: { url: 'data:image/jpeg;base64,' + im.b64 } });
            });
            msgs.push({ role: 'user', content: parts });
          } else if (useAnthropic) {
            msgs.push({ role: 'user', content: results.map(function (x) {
              return { type: 'tool_result', tool_use_id: x.call.id, content: compact(x.result.ok ? x.result.data : ('错误：' + x.result.error)) };
            }) });
          } else if (useGemini) {
            var parts = results.map(function (x) {
              return { functionResponse: { name: x.call.name, response: { result: compact(x.result.ok ? x.result.data : ('错误：' + x.result.error)) } } };
            });
            msgs.push({ role: 'user', parts: parts });
          } else {
            results.forEach(function (x) {
              msgs.push({ role: 'tool', tool_call_id: x.call.id,
                content: compact(x.result.ok ? x.result.data : ('错误：' + x.result.error)) });
            });
          }
          // 无轮次上限：继续推理，直到模型自己给结论；仅 999 安全阀或手动结束才强制收敛
          return step(round >= maxRounds || control.stopped);
        });
      });
    }

    return step().then(function (r) {
      return { final: r.text || '', rounds: round, transcript: transcript, forced: !!r.forced };
    });
  }

  G.Agent = { run: run, TOOLS: TOOLS, toolSpecs: toolSpecs };
})(window);
