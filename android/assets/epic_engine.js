/*
 * Epic 喜加一 — 页面内领取引擎（由 App 通过 evaluateJavascript 注入，Android WebView 使用）
 *
 * 思路与 vogler/free-games-claimer、spin311/epic-free-games-claim 两个开源项目保持一致（2026-12 时点的
 * Epic 商店页面结构）：
 *   1. 商品页出现 "Get / 获取" 按钮 -> 真实鼠标事件点击它（同时记下当时页面上有多少个 "In Library" 按钮）
 *   2. Epic 随后弹出一串对话框 / 同源结算 iframe：
 *        - "设备不受支持" -> 点 Continue
 *        - "此版本包含你已有的内容" -> 点 Yes, buy now
 *        - 结算 iframe 里只有在服务端算价为 0 时才会出现 "Add to library" 按钮 -> 点它
 *        - 欧盟账号随后会出现 "I Accept" -> 点它
 *        - 出现可见的 hCaptcha 框 -> 不点任何按钮，交给用户处理
 *   3. 成功信号：任一文档渲染文本出现 "Thanks for your order" 等，或 "In Library" 按钮数量增加
 *
 * 状态机不在页面里长跑：Android 端每隔约 0.7 秒调用一次 window.__epicTick(S)，S 为可序列化的状态对象，
 * 返回值 { e: 事件名, s: 新状态, ... } 给 Android 端记录。这样页面刷新（Cloudflare 验证会刷新一次）
 * 后重新注入脚本也能接着做。
 */
(function () {
  if (window.__epicTick) return;

  function arr(s) { return s.split('|'); }

  // 多语言按钮文案（取自 2026-12-17/18 Epic 商店 16 种语言实测，统一小写）
  var L_GET = arr('get|اقتناء|holen|obtener|obtenir|ottieni|入手|받기|zdobądź|obter|получить|ดาวน์โหลด|al|获取|獲取');
  var L_OWNED = arr('in library|في المكتبة|in der bibliothek|in bibliothek|en la biblioteca|en biblioteca|dans la bibliothèque|nella libreria|ライブラリに所有|라이브러리에 있음|w bibliotece|na biblioteca|в библиотеке|ในไลบรารี|kütüphanede|已在库中|在收藏庫中');
  var L_LOADING = arr('loading|جارٍ التحميل|wird geladen|cargando|chargement|caricamento in corso|ロード中|불러오는 중|ładowanie|carregando|загрузка|กำลังโหลด|yükleniyor|正在载入|正在載入');
  var L_BUYNOW = arr('buy now|اشترِ الآن|jetzt kaufen|comprar ahora|cómpralo ya|acheter|compra ora|今すぐ購入|지금 구매|kup teraz|compre agora|купить сейчас|ซื้อเลยตอนนี้|hemen kap|立即购买|立即購買');
  var L_CONTINUE = arr('continue|متابعة|weiter|continuar|continuer|continua|続ける|계속|kontynuuj|продолжить|ดำเนินการต่อ|devam et|继续|繼續');
  var L_FREEORDER = arr('add to library|أضف إلى المكتبة|zur bibliothek hinzufügen|añadir a la biblioteca|agregar a la biblioteca|ajouter à la bibliothèque|aggiungi alla libreria|ライブラリに追加|라이브러리에 추가|dodaj do biblioteki|adicionar à biblioteca|добавить в библиотеку|เพิ่มไปยังไลบรารี|kütüphaneye ekle|添加到库|新增至收藏庫');
  var L_PAID = arr('place order|place your order|complete order|pay now|purchase|complete purchase|confirm purchase');
  var L_CONSENT = arr('i accept');
  var L_DONE = arr('thanks for your order|thank you for your order|order confirmed|purchase complete|it\'s all yours|it’s all yours|has been added to your library|感谢您的订单|感谢您的购买|订单已完成|购买成功');
  var L_REGION = arr('unavailable in your platform or region|unavailable in your region|当前在您所在平台或地区不可用|此内容目前并未在你所使用的平台或你所在的地域中开放');
  var L_ERRORGATE = arr('this content is currently unavailable.|此内容当前不可用。');
  var L_DEVNS = arr('not supported|not compatible|الجهاز غير مدعوم|هذا المنتج غير متوافق مع جهازك الحالي|gerät wird nicht unterstützt|dieses produkt ist mit deinem aktuellen gerät nicht kompatibel|dispositivo no compatible|este producto no es compatible con tu dispositivo actual|appareil non compatible|ce produit n\'est pas compatible avec votre appareil|dispositivo non supportato|questo prodotto non è compatibile col dispositivo che stai utilizzando|デバイスはサポートされていません|この製品はご利用のデバイスに対応していません|지원되지 않는 기기|이 제품은 해당 기기와 호환되지 않습니다|urządzenie nie jest obsługiwane|ten produkt nie jest kompatybilny z używanym przez ciebie urządzeniem|dispositivo incompatível|este produto não é compatível com seu dispositivo atual|устройство не поддерживается|этот продукт несовместим с вашим текущим устройством|อุปกรณ์ไม่รองรับ|อุปกรณ์ปัจจุบันของคุณไม่รองรับผลิตภัณฑ์นี้|cihaz desteklenmiyor|bu ürün mevcut cihazınla uyumlu değil|设备不受支持|此产品与您当前的设备不兼容|裝置不支援|此產品與你目前的裝置不相容');
  var L_TOTAL = arr('total|order total|total:|order total:|总计|合计|订单总额|訂單總計|總計');
  var PAID_RE = /^(?:place (?:your )?order|complete order|pay(?: now| .*\d)?|(?:complete |confirm )?purchase)$/;
  // 购物车异常（常见于购物车里残留了已下架/已领过的商品）
  var L_CARTERR = arr('购物车遇到了问题|购物车遇到问题|我們無法完成購買|我们无法完成购买|your cart encountered a problem|we were unable to complete your purchase|unable to complete your purchase');
  // 需要基础游戏 / 本体才能领的 DLC、礼包：直接跳过，不等待
  var L_NEEDBASE = arr('需要基础游戏|需要基礎遊戲|需要主游戏|需要主遊戲|需要基本游戏|需要基础产品|requires base game|base game required|requires the base game|base game is required');
  // 已经拥有 / 购买仍在处理中（例如「很抱歉，您已经拥有了该物品，或购买仍在处理中。」）
  var L_OWNEDMSG = arr('您已经拥有了该物品|你已经拥有了该物品|您已拥有此物品|你已拥有此物品|您已拥有该物品|你已拥有该物品|已经拥有了该物品|已经拥有该物品|购买仍在处理中|购买仍在处理|you already own this item|you already own this game|you already own this product|already own this item|this item is already in your library|purchase is still processing|purchase still processing');
  // 地区 / 平台不可用（不仅出现在内容门槛里，商品页或弹窗也可能直接提示）
  var L_REGIONMSG = arr('unavailable in your region|unavailable in your platform or region|not available in your region|not available in your country|当前在您所在平台或地区不可用|当前在您所在的平台或地区不可用|当前在您所在的地区不可用|此内容目前并未在你所使用的平台或你所在的地域中开放|此内容目前并未在你所使用的平台或你所在地域中开放|在您所在的地区不可用|在你所在的地区不可用|该内容在您所在的地区不可用|该内容在你所在的地区不可用|您所在的地区无法使用|所在地区不可用');

  function norm(t) { return String(t == null ? '' : t).replace(/\s+/g, ' ').trim().toLowerCase(); }
  function inSet(list, txt) { return list.indexOf(norm(txt)) >= 0; }
  function containsAny(list, normalizedText) {
    for (var i = 0; i < list.length; i++) { if (normalizedText.indexOf(list[i]) >= 0) return true; }
    return false;
  }
  function isPaidLabel(label) { return L_PAID.indexOf(label) >= 0 || PAID_RE.test(label); }

  // 顶层文档 + 所有同源 iframe（Epic 的结算框是弹窗里的同源 iframe；跨域的 hCaptcha 帧会被跳过）
  function docList() {
    var list = [document];
    function add(doc, depth) {
      if (depth > 2) return;
      var fs;
      try { fs = doc.querySelectorAll('iframe'); } catch (e) { return; }
      for (var i = 0; i < fs.length; i++) {
        try {
          var d = fs[i].contentDocument;
          if (d && d.documentElement && d.location && list.indexOf(d) < 0) { list.push(d); add(d, depth + 1); }
        } catch (e) { /* cross-origin */ }
      }
    }
    add(document, 0);
    return list;
  }

  function isVisibleEl(el) {
    try {
      var r = el.getBoundingClientRect();
      if (r.width <= 0 || r.height <= 0) return false;
      var w = el.ownerDocument.defaultView;
      var s = w ? w.getComputedStyle(el) : null;
      if (s && (s.visibility === 'hidden' || s.display === 'none')) return false;
      return true;
    } catch (e) { return false; }
  }

  // 和真人点击一样派发完整鼠标事件序列（React / Epic 的监听都认）
  function realClick(el) {
    el.dispatchEvent(new MouseEvent('mousedown', { bubbles: true, cancelable: true }));
    el.dispatchEvent(new MouseEvent('mouseup', { bubbles: true, cancelable: true }));
    el.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true }));
  }

  function buyButtonsOf(doc) {
    try { return doc.querySelectorAll('[data-testid="purchase-cta-button"], button[class*="_sidebarBuyButton_"]'); }
    catch (e) { return []; }
  }

  function countOwned(docs) {
    var n = 0;
    for (var i = 0; i < docs.length; i++) {
      var bs = buyButtonsOf(docs[i]);
      for (var k = 0; k < bs.length; k++) { if (inSet(L_OWNED, bs[k].textContent)) n++; }
    }
    return n;
  }

  // 页面渲染出来的文字（不含 <script>/<style>：Epic 把 "Thanks for your order" 等翻译嵌在 script 里）
  function renderedText(doc) {
    var body = doc.body;
    if (!body) return '';
    if (typeof body.innerText === 'string') return body.innerText;
    var out = [];
    try {
      var w = doc.createTreeWalker(body, 4, null), n;
      while ((n = w.nextNode())) {
        var p = n.parentElement;
        if (p && /^(SCRIPT|STYLE|TEMPLATE|NOSCRIPT)$/.test(p.tagName)) continue;
        out.push(n.nodeValue || '');
      }
    } catch (e) { return ''; }
    return out.join(' ');
  }

  // 页面还没完成布局（比如后台不可见的 WebView 没挂到窗口上）：矩形全是 0，只能靠样式判断
  function noLayout(doc) {
    try {
      var de = doc.documentElement;
      return !de || de.clientWidth === 0 || de.clientHeight === 0;
    } catch (e) { return false; }
  }

  // 整页文本扫描（body.innerText）开销较大，单个文档 1.2 秒内只算一次并缓存归一化结果：
  // 一次 tick 里 owned/region/done/cart/EULA 多个判断复用同一份文本，避免每 0.7 秒反复触发布局。
  var TEXT_TTL = 1200;
  var PAID_TTL = 1500;
  function cachedText(doc) {
    try {
      var cache = window.__epicTextCache || (window.__epicTextCache = new WeakMap());
      var now = Date.now();
      var e = cache.get(doc);
      if (e && now - e.at < TEXT_TTL) return e.text;
      var t = norm(renderedText(doc));
      cache.set(doc, { at: now, text: t });
      return t;
    } catch (err) {
      return norm(renderedText(doc));
    }
  }
  function cachedPaidTotal(doc) {
    try {
      var cache = window.__epicPaidCache || (window.__epicPaidCache = new WeakMap());
      var now = Date.now();
      var e = cache.get(doc);
      if (e && now - e.at < PAID_TTL) return e.v;
      var v = readPaidTotal(doc);
      cache.set(doc, { at: now, v: v });
      return v;
    } catch (err) {
      return readPaidTotal(doc);
    }
  }

  // 元素内的点 (px,py) 换算成顶层视口坐标（要考虑多层同源 iframe 的偏移）
  function topPoint(el, px, py) {
    var x = px, y = py, cur = el;
    for (var guard = 0; guard < 6 && cur; guard++) {
      var r;
      try { r = cur.getBoundingClientRect(); } catch (e) { break; }
      x += r.left; y += r.top;
      var d = cur.ownerDocument, w = d && d.defaultView;
      if (!w || w === window) break;
      var fe = null;
      try { fe = w.frameElement; } catch (e) { fe = null; }
      if (!fe) break;
      try { x += fe.clientLeft || 0; y += fe.clientTop || 0; } catch (e) { /* ignore */ }
      cur = fe;
    }
    return { x: Math.round(x), y: Math.round(y) };
  }

  // 找可见的 hCaptcha / Cloudflare Turnstile 验证框（只做检测，不自动勾选；验证交给用户手动完成）
  function findCaptchaBox(docs) {
    var found = null;
    for (var i = 0; i < docs.length; i++) {
      var doc = docs[i];
      var fs;
      try { fs = doc.querySelectorAll('iframe[src*="hcaptcha.com"], iframe[src*="challenges.cloudflare.com"]'); } catch (e) { continue; }
      var idleLayout = noLayout(doc);
      for (var j = 0; j < fs.length; j++) {
        var f = fs[j];
        var r;
        try { r = f.getBoundingClientRect(); } catch (e) { continue; }
        var st = null;
        try { var w = doc.defaultView; st = w ? w.getComputedStyle(f) : null; } catch (e) { st = null; }
        if (st && (st.display === 'none' || st.visibility === 'hidden')) continue;
        var visible = r.width > 0 && r.height > 0;
        if (!visible) {
          // 页面还没布局时退而求其次：样式上没被隐藏、也不是脱离文档流的隐藏元素，就当作验证框已出现（宁可暂停也不要漏过验证码）
          if (!idleLayout) continue;
          var op = null;
          try { op = f.offsetParent; } catch (e) { op = null; }
          if (op === null && !(st && st.position === 'fixed')) continue;
        }
        var src = String(f.getAttribute('src') || f.src || '');
        var fid = String(f.id || '') + ' ' + String(f.className || '');
        var rw = visible ? r.width : (f.offsetWidth || 0);
        var rh = visible ? r.height : (f.offsetHeight || 0);
        var isChallenge = /frame=challenge/i.test(src) || /challenge/i.test(fid) || rh > 130;
        var box = { challenge: isChallenge, w: Math.round(rw), h: Math.round(rh), x: -1, y: -1 };
        if (!isChallenge && visible) {
          var cx = rw <= 60 ? rw / 2 : Math.min(30, rw - 6);
          var cy = rh / 2;
          var p = topPoint(f, cx, cy);
          box.x = p.x; box.y = p.y;
        }
        if (isChallenge) return box;
        if (!found) found = box;
      }
    }
    return found;
  }

  function findBtn(root, labels) {
    var bs;
    try { bs = root.querySelectorAll('button'); } catch (e) { return null; }
    for (var i = 0; i < bs.length; i++) {
      if (!bs[i].disabled && inSet(labels, bs[i].textContent)) return bs[i];
    }
    return null;
  }

  function findBtnIn(docs, labels) {
    for (var i = 0; i < docs.length; i++) { var b = findBtn(docs[i], labels); if (b) return b; }
    return null;
  }

  // 只在结算文档里、只从 "Total" 行读金额；读到非零金额就阻止下单（防止 Epic 把免费活动结束后仍按付费处理）
  function readPaidTotal(doc) {
    try {
      var body = doc.body; if (!body) return null;
      var els = body.querySelectorAll('*');
      for (var i = 0; i < els.length; i++) {
        var el = els[i];
        if (el.children && el.children.length) continue;
        var tag = el.tagName;
        if (tag === 'SCRIPT' || tag === 'STYLE' || tag === 'TEMPLATE' || tag === 'NOSCRIPT') continue;
        var nt = norm(el.textContent);
        if (L_TOTAL.indexOf(nt) < 0) continue;
        var raw = el.textContent || '';
        var row = el.parentElement;
        for (var d = 0; d < 3 && row; d++, row = row.parentElement) {
          var rowText = '';
          try { rowText = row.innerText || row.textContent || ''; } catch (e) { rowText = ''; }
          var rest = norm(String(rowText).split(raw).join(''));
          if (!rest) continue;
          var am = rest.match(/\d+(?:[.,'’ ]\d+)*/g) || [];
          if (am.length === 1) {
            var digits = am[0].replace(/\D/g, '');
            if (digits.length && !/^0+$/.test(digits)) return rest.slice(0, 30);
          }
          break;
        }
      }
    } catch (e) { /* ignore */ }
    return null;
  }

  window.__epicTick = function (S) {
    try {
      S = S || {};
      if (!S.clicked) S.clicked = {};
      var C = S.clicked;
      var now = Date.now();
      function res(k, extra) {
        var o = { e: k, s: S };
        if (extra) { for (var x in extra) { if (Object.prototype.hasOwnProperty.call(extra, x)) o[x] = extra[x]; } }
        return o;
      }

      // 页面还在加载（骨架屏阶段）不做全页文本扫描，等下一 tick 再看
      if (document.readyState === 'loading') return res('idle', { note: 'loading' });

      // ---- Cloudflare 安全验证页 ----
      var title = norm(document.title);
      if (/^just a moment/.test(title) || /^请稍候|^請稍候|^checking your browser/.test(title)
          || document.querySelector('.cf_challenge_container, #challenge-form, #challenge-running')) {
        return res('user', { k: 'securityCheck' });
      }

      // ---- 登录状态 ----
      var path = location.pathname || '';
      var host = location.host || '';
      if (/^\/id\//.test(path) || (host.indexOf('epicgames.com') >= 0 && /^\/login/.test(path))) {
        return res('signedout', { why: 'path:' + host + path });
      }
      if (/^\/site\//.test(path)) return res('notfound');
      var nav = document.querySelector('egs-navigation');
      var logged = nav ? nav.getAttribute('isloggedin') : null;
      if (logged === 'false') return res('signedout', { why: 'navfalse' });
      try {
        if (document.body && cachedText(document).indexOf('account id is missing') >= 0) return res('signedout', { why: 'accountidmissing' });
      } catch (e) { /* ignore */ }

      // ---- 内容门槛（年龄 / 成人内容 / 地区 / 内容不可用）----
      var gate = document.querySelector('section[data-testid="content-gate"]');
      if (gate) {
        var gtext = norm((gate.getAttribute('aria-label') || '') + ' ' + (gate.textContent || ''));
        if (containsAny(L_REGION, gtext)) return res('unavailable');
        if (containsAny(L_ERRORGATE, gtext)) return res('pageerror');
        var cont = findBtn(gate, L_CONTINUE);
        if (cont) {
          var gkey = path + '|' + norm(gate.textContent).slice(0, 60);
          if (C.gateKey !== gkey && (!C.gateTs || now - C.gateTs > 2500)) {
            C.gateTs = now; C.gateKey = gkey;
            realClick(cont);
            return res('clicked', { what: 'gateContinue' });
          }
          return res('idle', { note: 'gate-clicked' });
        }
        return res('user', { k: 'gate', msg: norm(gate.textContent).slice(0, 80) });
      }
      if (document.querySelector('[data-testid="content-gate-loading"]')) return res('idle', { note: 'gate-loading' });

      var docs = docList();

      // ---- 已经拥有 / 购买仍在处理中 / 地区不可用（页面文字或弹窗提示）----
      for (var oi = 0; oi < docs.length; oi++) {
        var ot = cachedText(docs[oi]);
        if (ot && containsAny(L_OWNEDMSG, ot)) return res('owned', { via: 'msg' });
      }
      for (var ri = 0; ri < docs.length; ri++) {
        var rtxt = cachedText(docs[ri]);
        if (rtxt && containsAny(L_REGIONMSG, rtxt)) return res('unavailable');
      }

      // ---- 成功信号 ----
      for (var i = 0; i < docs.length; i++) {
        var rt = cachedText(docs[i]);
        if (rt && containsAny(L_DONE, rt)) return res('done', { via: 'text' });
        try {
          if (docs[i].querySelector('#launcher-onboard-install-prompt-title, #launcher-onboard-rewards-intro-title, #launcher-onboard-install-retry-title')) {
            return res('done', { via: 'launcher' });
          }
        } catch (e) { /* ignore */ }
      }

      var ownedCount = countOwned(docs);
      if (C.get && S.ownedAtGet >= 0 && ownedCount > S.ownedAtGet) return res('done', { via: 'owned', owned: ownedCount });

      // ---- 购买按钮盘点 ----
      var getBtn = null, ownedBtn = null, needBase = false, buyLabel = '';
      for (var i = 0; i < docs.length; i++) {
        var bs = buyButtonsOf(docs[i]);
        for (var k = 0; k < bs.length; k++) {
          var b = bs[k];
          var lb = norm(b.textContent);
          if (!lb) continue;
          buyLabel = lb;
          if (inSet(L_OWNED, lb) && !ownedBtn) ownedBtn = b;
          if (inSet(L_NEEDBASE, lb)) needBase = true;
          if (inSet(L_GET, lb) && !b.disabled && !getBtn) getBtn = b;
        }
        // 有的页面把「需要基础游戏」放在按钮内部的 span 或按钮旁边，买按钮文案可能不含它，再扫一下整页按钮
      }
      if (!getBtn && !ownedBtn && !S.direct) {
        for (var di = 0; di < docs.length; di++) {
          var dbs;
          try { dbs = docs[di].querySelectorAll('button'); } catch (e) { dbs = []; }
          for (var dk = 0; dk < dbs.length; dk++) {
            if (inSet(L_NEEDBASE, dbs[dk].textContent)) { needBase = true; break; }
          }
          if (needBase) break;
        }
      }

      // 手游直接下单页（/purchase?offers=1-...）：没有「获取」按钮，直接进入结算处理
      if (S.direct && !C.get) {
        if (ownedBtn && !getBtn) return res('owned');
        S.ownedAtGet = ownedCount;
        C.get = now;
      }
      // 手游直接下单：下单成功后页面如果回到商品页显示「已在库中」，也算完成
      if (S.direct && C.get && ownedBtn && !getBtn) return res('done', { via: 'direct-owned' });

      if (!C.get) {
        if (getBtn) {
          S.ownedAtGet = ownedCount;
          C.get = now;
          realClick(getBtn);
          return res('clickedGet', { label: norm(getBtn.textContent) });
        }
        if (ownedBtn) return res('owned');
        if (needBase) return res('needbase');
        if (buyLabel) {
          if (inSet(L_BUYNOW, buyLabel)) return res('priced', { label: buyLabel });
          if (inSet(L_LOADING, buyLabel)) return res('idle', { note: 'loading' });
          return res('idle', { note: 'btn:' + buyLabel });
        }
        return res('idle', { note: 'nobtn' });
      }

      // ---- 点过「获取」（或手游直接下单）之后 ----
      // 购物车异常：Epic 弹「非常抱歉，您的购物车遇到了问题，我们无法完成购买…」
      for (var ei = 0; ei < docs.length; ei++) {
        var etErr = cachedText(docs[ei]);
        if (etErr && containsAny(L_CARTERR, etErr)) return res('carterror');
      }

      // 人机验证：只读判断、不点任何结算按钮；检测到就返回给 Android 端提示用户手动完成验证
      if (findCaptchaBox(docs)) return res('user', { k: 'captcha' });

      // 同源 iframe 文档
      var frames = [];
      for (var i = 0; i < docs.length; i++) {
        var d = docs[i];
        if (d === document) continue;
        try {
          var pr = d.location.protocol;
          var hasBody = false;
          try { hasBody = !!(d.body && (d.body.children.length || (d.body.textContent || '').trim())); } catch (e2) { hasBody = false; }
          if (pr === 'https:' || pr === 'http:' || (pr === 'about:' && hasBody)) frames.push(d);
        } catch (e) { /* ignore */ }
      }
      var co = [];
      for (var i = 0; i < frames.length; i++) {
        var pn = '';
        try { pn = frames[i].location.pathname || ''; } catch (e) { pn = ''; }
        if (/^\/(?:[a-z]{2}(?:-[A-Za-z]{2,4})?\/)?(?:checkout|purchase)(\/|$)/.test(pn)) co.push(frames[i]);
      }
      if (!co.length) co = frames.length ? frames : [];
      if (S.direct) co = frames.length ? frames.concat([document]) : [document];

      // ---- 弹窗处理 ----
      var dialogCount = 0, dnsBtn = null, yesBtn = null;
      for (var i = 0; i < docs.length; i++) {
        var dlgs;
        try { dlgs = docs[i].querySelectorAll('[role="dialog"]'); } catch (e) { continue; }
        dialogCount += dlgs.length;
        for (var k = 0; k < dlgs.length; k++) {
          var dlg = dlgs[k];
          var dt = norm(dlg.textContent);
          if (containsAny(L_DEVNS, dt)) { var cb = findBtn(dlg, L_CONTINUE); if (cb && !dnsBtn) dnsBtn = cb; }
          if (dt.indexOf('yes, buy now') >= 0 || dt.indexOf('是的，立即购买') >= 0 || dt.indexOf('仍要购买') >= 0) {
            var bbs;
            try { bbs = dlg.querySelectorAll('button'); } catch (e) { bbs = []; }
            for (var q = 0; q < bbs.length; q++) {
              var lt = norm(bbs[q].textContent);
              if (lt.indexOf('yes, buy now') >= 0 || lt.indexOf('是的，立即购买') >= 0 || lt.indexOf('仍要购买') >= 0) { if (!yesBtn) yesBtn = bbs[q]; }
            }
          }
        }
      }
      if (dnsBtn && !(C.dns && now - C.dns < 3000)) { C.dns = now; realClick(dnsBtn); return res('clicked', { what: 'deviceNotSupported' }); }
      if (yesBtn && !(C.yesBuy && now - C.yesBuy < 3000)) { C.yesBuy = now; realClick(yesBtn); return res('clicked', { what: 'yesBuyNow' }); }

      // ---- 最终用户许可协议（首次领取某发行商游戏时可能出现：含 EULA 文案 + Accept 按钮的弹窗）----
      if (!(C.eula && now - C.eula < 4000)) {
        for (var i = 0; i < docs.length; i++) {
          var et = cachedText(docs[i]);
          if (et.indexOf('end user license agreement') < 0 && et.indexOf('最终用户许可协议') < 0) continue;
          var eulaDlgs;
          try { eulaDlgs = docs[i].querySelectorAll('[role="dialog"]'); } catch (e) { eulaDlgs = []; }
          for (var q2 = 0; q2 < eulaDlgs.length; q2++) {
            var ed = eulaDlgs[q2];
            var eacc = null;
            try {
              var ab = ed.querySelectorAll('button');
              for (var i2 = 0; i2 < ab.length; i2++) {
                var lt2 = norm(ab[i2].textContent);
                if (lt2 === 'accept' || lt2 === '接受' || lt2 === '同意' || lt2 === 'i accept') { eacc = ab[i2]; break; }
              }
            } catch (e) { eacc = null; }
            var eagree = null;
            try { eagree = ed.querySelector('input#agree, input[type="checkbox"]'); } catch (e) { eagree = null; }
            if (eacc && eagree) {
              C.eula = now;
              try { if (!eagree.checked) eagree.click(); } catch (e) { /* ignore */ }
              realClick(eacc);
              return res('clicked', { what: 'eula' });
            }
          }
        }
      }

      // ---- 读结算框里的订单 ----
      var paidLabel = null, freeBtn = null, paidTotal = null;
      for (var i = 0; i < co.length; i++) {
        var cbs;
        try { cbs = co[i].querySelectorAll('button'); } catch (e) { continue; }
        for (var k = 0; k < cbs.length; k++) {
          var b2 = cbs[k];
          var lb2 = norm(b2.textContent);
          if (!lb2) continue;
          if (isPaidLabel(lb2)) { if (!paidLabel) paidLabel = lb2; }
          if (!b2.disabled && inSet(L_FREEORDER, lb2) && !freeBtn) freeBtn = b2;
        }
        if (frames.length > 0 || S.direct) { var pt = cachedPaidTotal(co[i]); if (pt && !paidTotal) paidTotal = pt; }
      }

      if (paidLabel) {
        if (C.order) return res('refused', { msg: paidLabel });
        return res('idle', { note: 'paidlabel:' + paidLabel, paid: true });
      }
      if (paidTotal) return res('notfree', { msg: paidTotal });

      if (freeBtn) {
        if (!C.order) {
          if (!freeBtn.isConnected || freeBtn.disabled) return res('idle', { note: 'freebtn-gone' });
          C.order = now;
          realClick(freeBtn);
          return res('clickedOrder', { label: norm(freeBtn.textContent) });
        }
        // 点了「Add to library」很久按钮还在且可点：多半那一下被验证/重绘打断了，允许再点一次
        if (freeBtn.isConnected && !freeBtn.disabled && now - C.order > 10000) {
          C.order = now;
          realClick(freeBtn);
          return res('clickedOrder', { label: norm(freeBtn.textContent), retry: true });
        }
        return res('idle', { note: 'ordered-wait' });
      }

      // 欧盟账号在免费订单后还有一步 "I Accept"
      if (C.order && !C.consent) {
        var consent = findBtnIn(docs, L_CONSENT);
        if (consent) { C.consent = now; realClick(consent); return res('clickedConsent'); }
      }

      // 点在「获取」上的那一下丢了（比如页面被刷新）：没有弹窗、没有 iframe，15 秒后允许重来
      if (getBtn && dialogCount === 0 && frames.length === 0 && now - C.get > 15000) {
        C.get = 0; C.order = 0; C.consent = 0; C.gateTs = 0; C.gateKey = ''; S.ownedAtGet = -1;
        return res('retryGet');
      }

      return res('idle', { note: 'post', dialogs: dialogCount, frames: frames.length, btn: buyLabel });
    } catch (err) {
      return { e: 'jserror', msg: String(err && err.message ? err.message : err) };
    }
  };

  // 登录状态探针（给「登录 / 商店」页用）
  window.__epicLogin = function () {
    var nav = document.querySelector('egs-navigation');
    return {
      attr: nav ? nav.getAttribute('isloggedin') : null,
      name: nav ? (nav.getAttribute('displayname') || '') : '',
      host: location.host,
      path: location.pathname
    };
  };

  // 免费游戏列表兜底：直接从商店 free-games 页抓「Free Now」卡片的链接（API 不可用时用）
  window.__epicCollectFreeLinks = function () {
    var out = [];
    var as = document.querySelectorAll('a[href]');
    for (var i = 0; i < as.length; i++) {
      var a = as[i];
      var h = a.getAttribute('href') || '';
      if (h.indexOf('/p/') < 0 && h.indexOf('/bundles/') < 0) continue;
      var spans = a.querySelectorAll('span');
      var hit = false;
      for (var j = 0; j < spans.length; j++) {
        var t = norm(spans[j].textContent);
        if (t === 'free now' || t === '现可免费' || t === '現在免費' || t === '限时免费' || t === '限時免費') { hit = true; break; }
      }
      if (hit && out.indexOf(h) < 0) out.push(h);
    }
    return out;
  };
})();