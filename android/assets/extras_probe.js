/*
 * Epic 喜加一 — 「安卓手游喜加一」+「其他限免礼包」探测脚本
 * 由 ExtrasProbe 注入到隐藏的 store.epicgames.com 免费游戏页（同源环境），
 * 在页面里 fetch 两个接口并把结果放到 window.__efProbe：
 *   1) egs-platform-service discover/home（platform=android）→ 本周移动端免费游戏（type=freeGame）
 *   2) storefrontDiscover GraphQL（free-games 布局）→ 「Epic 加码好礼」等限时免费礼包 / 附加内容
 * 注意：直接原生 HTTP 会被 Epic 的 WAF 拦（403），在 WebView 真实页面环境里 fetch 才能通过。
 */
(function () {
  if (window.__efProbeStart) return;

  function tf(u, ms) {
    var ac = new AbortController();
    var to = setTimeout(function () { try { ac.abort(); } catch (e) {} }, ms || 12000);
    return fetch(u, { signal: ac.signal }).then(function (r) { clearTimeout(to); return r; },
      function (e) { clearTimeout(to); throw e; });
  }

  window.__efProbeStart = function () {
    if (window.__efProbe && !window.__efProbe.done) return 'running';
    var P = window.__efProbe = { done: false, mobileOk: false, extrasOk: false, mobile: [], extras: [], merr: '', eerr: '' };
    (async function () {
      try {
        // ---- 1) 安卓手游每周喜加一 ----
        try {
          var r = await tf('https://egs-platform-service.store.epicgames.com/api/v2/public/discover/home?count=10&country=CN&locale=zh-CN&platform=android&start=0&store=EGS', 12000);
          if (!r.ok) throw new Error('HTTP ' + r.status);
          var j = await r.json();
          var mods = (j && j.data) || [];
          var mseen = {};
          for (var i = 0; i < mods.length; i++) {
            var m = mods[i];
            if (!m || m.type !== 'freeGame' || !m.offers) continue;
            for (var k = 0; k < m.offers.length; k++) {
              var o = m.offers[k], c = (o && o.content) || {};
              var ps = c.purchase || [], claim = null, paid = null;
              for (var p = 0; p < ps.length; p++) {
                var pu = ps[p]; if (!pu) continue;
                var price0 = pu.price && Number(pu.price.decimalPrice) === 0;
                var disc = pu.discount && String(pu.discount.discountAmountDisplay || '') === '-100%';
                if (pu.purchaseType === 'Claim' && (price0 || disc)) { if (!claim) claim = pu; }
                if (pu.purchaseType === 'Purchase' && !paid) paid = pu;
              }
              if (!claim) continue;
              var s2 = (c.mapping && c.mapping.slug) || '';
              var oid = String(o.offerId || c.catalogItemId || s2);
              if (!s2 || mseen[oid]) continue;
              mseen[oid] = 1;
              var media = c.media || {};
              var img = (media.card16x9 && media.card16x9.imageSrc)
                || (media.card3x4 && media.card3x4.imageSrc)
                || (media.coverImage && media.coverImage.imageSrc) || '';
              var end = claim.discount && claim.discount.discountEndDate ? Date.parse(claim.discount.discountEndDate) : 0;
              var pr = paid && paid.price ? Number(paid.price.decimalPrice || 0) : 0;
              var cur = (paid && paid.price && paid.price.currencyCode) || 'CNY';
              var sandbox = String(o.sandboxId || '');
              var direct = sandbox ? ('https://store.epicgames.com/purchase?offers=1-' + sandbox + '-' + oid) : '';
              P.mobile.push({
                id: oid, title: c.title || '', slug: s2, img: img, price: pr, cur: cur,
                end: end, direct: direct, url: 'https://store.epicgames.com/zh-CN/p/' + s2
              });
            }
          }
          P.mobileOk = true;
        } catch (e) { P.merr = String((e && e.message) || e); }

        // ---- 2) 其他限免：商店免费页的「Epic 加码好礼」礼包 / 附加内容 ----
        try {
          var html = '';
          try { html = await (await tf('/zh-CN/free-games', 12000)).text(); } catch (e0) {}
          var mm = html.match(/storefrontDiscover[\s\S]{0,260}?"([a-f0-9]{64})"/);
          var hash = mm ? mm[1] : 'aed7a7d1ba0945df842b06cb8b42d5d2cad76d8b4dec51dfb294d7c18047960d';
          var vars = JSON.stringify({ country: 'CN', layoutSlug: 'free-games', layoutType: 'discover', locale: 'zh-CN' });
          var gurl = '/graphql?operationName=storefrontDiscover&variables=' + encodeURIComponent(vars)
            + '&extensions=' + encodeURIComponent(JSON.stringify({ persistedQuery: { version: 1, sha256Hash: hash } }));
          var r2 = await tf(gurl, 12000);
          if (!r2.ok) throw new Error('HTTP ' + r2.status);
          var g = await r2.json();
          var layout = g && g.data && g.data.Storefront && g.data.Storefront.discoverLayout;
          var seen = {};
          function pickImg(o2) {
            var imgs = o2.keyImages || [], want = ['OfferImageWide', 'OfferImageTall', 'Thumbnail'];
            for (var w = 0; w < want.length; w++) {
              for (var q = 0; q < imgs.length; q++) {
                if (imgs[q] && imgs[q].type === want[w] && imgs[q].url) return imgs[q].url;
              }
            }
            return '';
          }
          function addOffers(list) {
            for (var q = 0; q < (list || []).length; q++) {
              var wrap = list[q]; if (!wrap) continue;
              var o2 = wrap.offer || wrap;   // brandedList 里的元素是 {namespace,id,offer:{...}} 包装
              var maps = o2.offerMappings || [], nsm = (o2.catalogNs && o2.catalogNs.mappings) || [];
              var slug = (maps[0] && maps[0].pageSlug) || (nsm[0] && nsm[0].pageSlug) || o2.urlSlug || '';
              if (!slug || seen[o2.id]) continue;
              var cats = [], cs = o2.categories || [];
              for (var c2 = 0; c2 < cs.length; c2++) { if (cs[c2] && cs[c2].path) cats.push(cs[c2].path); }
              // 只要礼包 / DLC / 附加内容（免费本体不算限时活动）
              if (cats.join(',').indexOf('addons') < 0) continue;
              seen[o2.id] = 1;
              var bl = o2.countriesBlacklist || [];
              P.extras.push({
                id: String(o2.id), title: o2.title || '', slug: slug, img: pickImg(o2),
                blocked: bl.indexOf('CN') >= 0,
                eff: o2.effectiveDate ? Date.parse(o2.effectiveDate) : 0
              });
            }
          }
          function scan(ms) {
            for (var q = 0; q < (ms || []).length; q++) {
              var m2 = ms[q]; if (!m2) continue;
              if (m2.type === 'brandedList' && m2.offers) addOffers(m2.offers);
              if (m2.modules) scan(m2.modules);
              if (m2.content) scan(m2.content);
            }
          }
          if (layout) scan(layout.modules);
          P.extrasOk = true;
        } catch (e) { P.eerr = String((e && e.message) || e); }
      } finally { P.done = true; }
    })();
    return 'started';
  };
})();