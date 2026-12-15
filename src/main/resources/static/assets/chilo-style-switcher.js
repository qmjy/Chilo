/*
 * Chilo 矢量样式切换器
 * ---------------------------------------------------------------------------
 * 目标：让统一的 MapLibre 矢量预览页在工程内置样式与 GitHub 开源的
 *       OpenMapTiles 样式（OSM Bright / Positron / Dark Matter / Klokantech
 *       Basic / Fiord Color / Toner / OSM Liberty）之间自由切换。
 *
 * 设计要点：
 *  1. 上游 style.json 原样落地在 /static/styles/vendor/，不改动，便于升级与溯源；
 *     所有适配在运行时完成，避免把 tileset 相关的 URL 写死到样式文件里。
 *  2. 上游样式带的是「MapTiler Cloud 的 tiles.json + 带 key 的 glyphs + GitHub
 *     Pages sprite」。这里统一替换成：
 *       sources -> 本地 /api/tilesets/{name}/{z}/{x}/{y}.{format}（source id 固定 osm-tiles，
 *                  与工程自带 blue.json / VersaTiles.json 图层片段一致）
 *       sprite  -> /static/sprites/<id>/sprite
 *       glyphs  -> /api/fonts/{fontstack}/{range}.pbf
 *     并剔除上游额外的栅格源（OSM Liberty 的 natural earth 晕渲）及其图层。
 *  3. 上游样式的 text-font 是 Metropolis / Noto Sans / Roboto / Nunito 等多字体栈，
 *     而本机 /api/fonts 只按「单个字体名」取 pbf，多字体栈会 404 导致标注消失。
 *     因此按 /api/fonts 实际可用字体做一次字体栈归一（保留粗体语义，其余回退到
 *     工程自带的 Arial Unicode MS Regular）。
 *  4. MapLibre GL JS 5.0.1 实测仍支持这些样式里的 legacy filter、{token} 文本字段
 *     与 {stops} 相机函数，所以不做语法转换，只做资源与元数据适配。
 *  5. schema 兼容判定：7 款开源样式全部是 OpenMapTiles schema，VersaTiles.json
 *     是 Shortbread schema。根据 tiles.json 的 name / vector_layers 自动判定，
 *     默认只列出兼容样式，可勾选「显示全部」强制切换（会标注不兼容）。
 *  6. setStyle 会清空自定义 source / layer / image，因此通过 style.load 事件回调
 *     让页面重新挂载行政边界叠加层与 window 图标；相机由 setStyle 保留。
 *  7. 控件 UI 遵循 MapLibre 原生按钮规范（29x29 按钮组、白底外描边、data-URI
 *     SVG 图标），挂载在 bottom-right：默认只有一个图层图标，点击后在按钮上方展开
 *     卡片式缩略图面板；署名 / 来源 / LICENSE 默认收起，由 info 图标按需展开。
 *  8. catalog.json 只登记「真实样式」：原先的 auto 卡片永远解析成 blue /
 *     versatiles / debug 之一，与另一张卡片渲染结果完全相同，已移除。
 *     'auto' 降级为控件内的历史 localStorage 别名，由 resolveStyleId() 解析到
 *     当前数据源的默认样式；内置调试图层仍作为加载失败时的兜底。
 *
 * 依赖：MapLibre GL JS >= 5，fetch，localStorage（不可用时自动降级）。
 * 可在 Node 中 require 本文件做纯逻辑单测（不触碰 DOM 的部分）。
 */
(function (global, factory) {
    'use strict';
    var api = factory();
    if (typeof module === 'object' && module.exports) {
        module.exports = api;
    }
    global.ChiloStyleSwitcher = api;
})(typeof globalThis !== 'undefined' ? globalThis : this, function () {
    'use strict';

    var SOURCE_ID = 'osm-tiles';
    var CSS_URL = '/static/assets/chilo-style-switcher.css';
    var CATALOG_URL = '/static/styles/catalog.json';
    var STYLE_BASE = '/static/styles/';
    var SPRITE_BASE = '/static/sprites/';
    var FONT_ENDPOINT = '/api/fonts';
    var DEFAULT_GLYPHS = '/api/fonts/{fontstack}/{range}.pbf';
    var BUILTIN_FONTS = ['Arial Unicode MS Regular', 'Open Sans Regular'];
    var DEFAULT_FONT = 'Arial Unicode MS Regular';
    var STORAGE_PREFIX = 'chilo.style.';
    var SHOW_ALL_KEY = STORAGE_PREFIX + 'showAll';
    var DEBUG_ID = 'debug';
    // 'auto' 不再是 catalog 条目，只用于兼容历史 localStorage 值与内部「回到默认」调用
    var AUTO_ID = 'auto';
    // factory 与外层 IIFE 不共享作用域，这里单独取一次宿主全局对象
    var host = typeof globalThis !== 'undefined' ? globalThis : {};

    /* 原 maplibre-pbf.html 的内置调试图层，作为任何样式加载失败时的兜底。 */
    var DEBUG_LAYERS = [
        {id: 'background', type: 'background', layout: {visibility: 'visible'},
            paint: {'background-color': 'hsl(200, 98%, 24%)'}},
        {id: 'boundaries', type: 'line', source: SOURCE_ID, 'source-layer': 'boundaries',
            paint: {'line-color': '#00ffff'}},
        {id: 'transportation', type: 'line', source: SOURCE_ID, 'source-layer': 'transportation',
            paint: {'line-color': '#f2934a', 'line-opacity': 1, 'line-width': 1}},
        {id: 'buildings', type: 'fill', source: SOURCE_ID, 'source-layer': 'buildings',
            paint: {'fill-color': '#eeeeee'}}
    ];

    /* OpenMapTiles v3 与 Shortbread 的判别用图层名（互不重叠）。 */
    var OMT_HINTS = ['aerodrome_label', 'aeroway', 'boundary', 'building', 'housenumber',
        'landcover', 'landuse', 'mountain_peak', 'park', 'place', 'poi',
        'transportation', 'transportation_name', 'water', 'water_name', 'waterway'];
    var SHORTBREAD_HINTS = ['addresses', 'boundaries', 'boundary_labels', 'street_labels',
        'street_labels_points', 'street_polygons', 'streets', 'buildings', 'water_polygons',
        'water_lines', 'ocean', 'land', 'sites', 'pois', 'place_labels', 'public_transport'];

    /* text-font 里可能出现的表达式操作符；命中时不能把整个数组当成字体名栈。 */
    var FONT_EXPR_OPS = ['case', 'match', 'step', 'interpolate', 'concat', 'get', 'literal',
        'coalesce', 'let', 'var', '==', '!=', '>', '<', '>=', '<=', 'all', 'any', '!',
        'to-string', 'number', 'string', 'boolean', 'object', 'array', 'at', 'in', 'has',
        'length', 'zoom', 'format', 'image', 'geometry-type', 'id', 'properties',
        'line-progress', 'distance', 'within', 'min', 'max', '+', '-', '*', '/', '%', '^'];

    function clone(value) {
        return value === undefined ? value : JSON.parse(JSON.stringify(value));
    }

    /**
     * 把样式 id 归一为 catalog 中确实存在的条目 id（纯函数，可在 Node 中单测）。
     *   - 有效 id           -> 原样返回
     *   - 'auto' / 空 / 失效的历史 id -> 当前数据源的默认样式
     *   - 默认样式不存在    -> 内置调试图层 -> 第一条样式
     * 两个切换器（MapLibre / OpenLayers）共用，避免各自的兜底逻辑出现分歧。
     */
    function resolveStyleId(id, entries, defaultStyleId) {
        var list = Array.isArray(entries) ? entries : [];
        function has(candidate) {
            for (var i = 0; i < list.length; i++) {
                if (list[i] && list[i].id === candidate) return true;
            }
            return false;
        }
        if (id && id !== AUTO_ID && has(id)) return id;
        if (has(defaultStyleId)) return defaultStyleId;
        if (has(DEBUG_ID)) return DEBUG_ID;
        return list.length ? list[0].id : null;
    }

    /**
     * 首屏样式：localStorage 记住的样式只有在与当前数据 schema 兼容时才能沿用。
     * Esri vtpk 的 source-layer 全是包内自有图层名，OpenMapTiles / Shortbread
     * 样式对它渲染不出任何要素（只剩背景色，看起来就是「底图不显示」）；
     * 这类历史选择必须回到 defaultStyleId（vtpk 即包内原生样式）。
     * 用户主动勾选「显示全部」后手工切换不受此限制，apply() 不做兼容校验。
     */
    function resolveInitialStyleId(saved, entries, defaultStyleId, schema) {
        var list = Array.isArray(entries) ? entries : [];
        for (var i = 0; i < list.length; i++) {
            var entry = list[i];
            if (saved && entry && entry.id === saved &&
                (entry.schema === 'any' || schema === 'unknown' || entry.schema === schema)) {
                return saved;
            }
        }
        return resolveStyleId(AUTO_ID, entries, defaultStyleId);
    }

    /**
     * MapLibre GL JS 5 对「直接以 JSON 对象传给 setStyle」的样式要求 sprite / glyphs
     * 是绝对 URL；相对路径会抛 "Invalid sprite URL ... must be absolute" 并丢图标。
     * 这里统一补齐 origin（Node 单测环境没有 location，保持原值便于断言）。
     */
    function absolutize(url) {
        if (!url || typeof url !== 'string' || url.charAt(0) !== '/') return url;
        if (typeof location === 'undefined' || !location.origin) return url;
        return location.origin + url;
    }

    /**
     * 依据 tiles.json 判定瓦片 schema。
     * @returns {'openmaptiles'|'shortbread'|'unknown'}
     */
    function detectSchema(data) {
        var name = (data && data.name) || '';
        if (/shortbread/i.test(name)) return 'shortbread';
        if (/openmaptiles/i.test(name)) return 'openmaptiles';
        var layers = (data && Array.isArray(data.vector_layers)) ? data.vector_layers : [];
        var shortbread = 0, omt = 0;
        layers.forEach(function (item) {
            var id = typeof item === 'string' ? item : (item && (item.id || item.name));
            if (!id) return;
            if (SHORTBREAD_HINTS.indexOf(id) >= 0) shortbread++;
            if (OMT_HINTS.indexOf(id) >= 0) omt++;
        });
        if (shortbread > 0 && omt === 0) return 'shortbread';
        if (omt > 0 && shortbread === 0) return 'openmaptiles';
        return 'unknown';
    }

    /**
     * 构造字体解析器：把上游多字体栈规约成 /api/fonts 能识别的「单个字体名」。
     * /api/fonts 返回数据目录里的字体，static/fonts 里还有两份内置字体。
     */
    function buildFontResolver(availableFonts) {
        var names = [];
        (availableFonts || []).forEach(function (n) {
            if (typeof n === 'string' && n && names.indexOf(n) < 0) names.push(n);
        });
        BUILTIN_FONTS.forEach(function (n) {
            if (names.indexOf(n) < 0) names.push(n);
        });
        var byLower = {};
        names.forEach(function (n) { byLower[n.toLowerCase()] = n; });
        var bold = names.filter(function (n) { return /bold/i.test(n); })[0] || null;

        function resolve(stack) {
            if (!Array.isArray(stack) || stack.length === 0) return [DEFAULT_FONT];
            for (var i = 0; i < stack.length; i++) {
                var n = stack[i];
                if (typeof n === 'string' && byLower[n.toLowerCase()]) {
                    return [byLower[n.toLowerCase()]];
                }
            }
            if (bold && /bold/i.test(stack.join(' '))) return [bold];
            return [DEFAULT_FONT];
        }
        return {names: names, resolve: resolve};
    }

    /** 递归处理 text-font：字体名数组、legacy {stops} 函数、表达式三种形态。 */
    function normalizeFontValue(value, resolve) {
        if (Array.isArray(value)) {
            if (typeof value[0] === 'string' && FONT_EXPR_OPS.indexOf(value[0]) >= 0) {
                return value.map(function (v) {
                    return (v && typeof v === 'object') ? normalizeFontValue(v, resolve) : v;
                });
            }
            if (value.every(function (v) { return typeof v === 'string'; })) {
                return resolve(value);
            }
            return value.map(function (v) {
                return (v && typeof v === 'object') ? normalizeFontValue(v, resolve) : v;
            });
        }
        if (value && typeof value === 'object') {
            var out = {};
            Object.keys(value).forEach(function (key) {
                out[key] = normalizeFontValue(value[key], resolve);
            });
            return out;
        }
        return value;
    }

    function normalizeLayout(layout, resolve) {
        if (!layout || typeof layout !== 'object') return layout;
        var out = Object.assign({}, layout);
        if (out['text-font'] !== undefined) {
            out['text-font'] = normalizeFontValue(out['text-font'], resolve);
        }
        return out;
    }

    /**
     * 把「上游完整 style.json」或「工程自带的图层数组片段」适配成本地可用的完整样式。
     * 适配结果里不存在任何外部资源 URL（sprite / glyphs / sources 全部本地化）。
     *
     * @param {Object|Array} raw 上游样式
     * @param {Object} ctx {source, sprite, glyphs, resolve}
     */
    function adaptStyle(raw, ctx) {
        var style = Array.isArray(raw)
            ? {version: 8, name: 'Chilo Style', layers: clone(raw)}
            : clone(raw);

        style.version = 8;
        // 不带上样式自带的相机参数，保证 setStyle 前后视图（含 hash）不变
        ['center', 'zoom', 'bearing', 'pitch', 'light', 'terrain', 'sky', 'fog', 'projection']
            .forEach(function (key) { delete style[key]; });

        var originalSources = (style.sources && typeof style.sources === 'object') ? style.sources : {};
        var vectorIds = Object.keys(originalSources).filter(function (key) {
            return originalSources[key] && originalSources[key].type === 'vector';
        });

        style.sources = {};
        style.sources[SOURCE_ID] = clone(ctx.source);
        style.sprite = absolutize(ctx.sprite);
        style.glyphs = absolutize(ctx.glyphs);

        style.layers = (Array.isArray(style.layers) ? style.layers : [])
            .filter(function (layer) {
                var sid = layer.source;
                if (!sid) return true;                       // background 等无源图层
                return sid === SOURCE_ID || vectorIds.indexOf(sid) >= 0;
            })
            .map(function (layer) {
                var next = clone(layer);
                if (next.source) next.source = SOURCE_ID;    // 统一 source id
                if (next.layout) next.layout = normalizeLayout(next.layout, ctx.resolve);
                delete next.ref;                             // Mapbox 专有 layer ref
                return next;
            });

        return style;
    }

    function fetchJson(url) {
        return fetch(url, {cache: 'no-cache'}).then(function (response) {
            if (!response.ok) throw new Error('HTTP ' + response.status + ' ' + url);
            return response.json();
        });
    }

    /**
     * 控件样式独立成 CSS 文件，模板中已静态引入以避免闪烁；这里只做「漏引」兜底，
     * 保证单独引入本 JS 的页面也不会出现无样式面板。
     */
    function injectCss() {
        if (typeof document === 'undefined' || document.getElementById('chilo-style-switcher-css')) return;
        var link = document.createElement('link');
        link.id = 'chilo-style-switcher-css';
        link.rel = 'stylesheet';
        link.href = CSS_URL;
        document.head.appendChild(link);
    }

    function readStore(key) {
        try { return host.localStorage ? host.localStorage.getItem(key) : null; } catch (e) { return null; }
    }

    function writeStore(key, value) {
        try { if (host.localStorage) host.localStorage.setItem(key, value); } catch (e) { /* 忽略隐私模式 */ }
    }

    function schemaLabel(schema) {
        if (schema === 'openmaptiles') return 'OpenMapTiles';
        if (schema === 'shortbread') return 'Shortbread';
        if (schema === 'esri') return 'Esri VTPK';
        return '未知 schema';
    }

    /* 面板图标：内联 SVG，与 MapLibre 的 data-URI 图标一样不产生额外网络请求 */
    var ICON_INFO = '<svg viewBox="0 0 20 20" aria-hidden="true">' +
        '<circle cx="10" cy="10" r="8" fill="none" stroke="currentColor" stroke-width="1.6"/>' +
        '<path d="M10 9v5" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round"/>' +
        '<circle cx="10" cy="6.3" r="1.05" fill="currentColor"/></svg>';
    var ICON_CLOSE = '<svg viewBox="0 0 20 20" aria-hidden="true">' +
        '<path d="M5 5l10 10M15 5L5 15" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round"/></svg>';
    var ICON_CHECK = '<svg viewBox="0 0 16 16" aria-hidden="true">' +
        '<path d="M3.5 8.2l3 3 6-6" fill="none" stroke="currentColor" stroke-width="2" ' +
        'stroke-linecap="round" stroke-linejoin="round"/></svg>';

    function escapeHtml(value) {
        // 用数字实体，避免在模板 / 传输环节被二次解码
        return String(value == null ? '' : value).replace(/[&<>"']/g, function (c) {
            return '&#' + c.charCodeAt(0) + ';';
        });
    }

    /**
     * 创建并挂载样式切换控件。
     *
     * @param {Object} options
     *   map            {maplibregl.Map} 必填
     *   tilesetName    {string}         必填，用于 localStorage 记忆
     *   data           {Object}         tiles.json 响应
     *   profile        {Object}         getTileSourceProfile 的结果（scheme/format/...）
     *   source         {Object}         本地 vector source 定义
     *   defaultStyleId {string}         首屏默认样式 id（由页面按数据源 schema 计算）
     *   schema         {string}         可选，显式的数据 schema（vtpk 传 'esri'），
     *                                   缺省时由 detectSchema(data) 推断
     *   onStyleLoad    {Function}       每次 style.load 触发，用于重建自定义叠加层
     *   glyphs         {string}         可选，默认 /api/fonts/{fontstack}/{range}.pbf
     * @returns {Promise<Object>} {apply, getActiveStyle, getCatalog, getSchema}
     */
    function create(options) {
        var map = options.map;
        var catalog, resolver, schema, entries, activeEntry = null, busy = false;
        var showAll = readStore(SHOW_ALL_KEY) === '1';
        var selectedId = null;
        var aboutOpen = false;
        var lastInfoEntry = null;
        var ui = {};

        // 必须在任何 await 之前注册：初始占位样式的 style.load 也会触发叠加层挂载。
        map.on('style.load', function () {
            if (typeof options.onStyleLoad === 'function') options.onStyleLoad(activeEntry);
        });

        function find(id) {
            for (var i = 0; i < entries.length; i++) {
                if (entries[i].id === id) return entries[i];
            }
            return null;
        }

        function isCompatible(entry) {
            return entry.schema === 'any' || schema === 'unknown' || entry.schema === schema;
        }

        function spriteUrl(entry) {
            // vtpk 包内样式卡自带绝对雪碧图地址（/api/tilesets/{name}/sprites/sprite）
            return entry.spriteUrl ? absolutize(entry.spriteUrl)
                : SPRITE_BASE + (entry.sprite || 'streets') + '/sprite';
        }

        function setPanelOpen(open) {
            if (!ui.panel) return;
            ui.panel.hidden = !open;
            ui.toggle.setAttribute('aria-expanded', String(open));
            // 每次重新打开都回到「不展示署名」的默认状态
            if (!open && aboutOpen) {
                aboutOpen = false;
                ui.about.hidden = true;
                ui.info.setAttribute('aria-expanded', 'false');
            }
        }

        function onDocumentClick(e) {
            if (ui.root && !ui.root.contains(e.target)) setPanelOpen(false);
        }

        function onDocumentKeydown(e) {
            if (e.key === 'Escape' && ui.panel && !ui.panel.hidden) {
                setPanelOpen(false);
                ui.toggle.focus();
            }
        }

        function createControl() {
            return {
                onAdd: buildUiElement,
                onRemove: function () {
                    document.removeEventListener('click', onDocumentClick);
                    document.removeEventListener('keydown', onDocumentKeydown);
                }
            };
        }

        function buildUiElement() {
            var root = document.createElement('div');
            root.className = 'maplibregl-ctrl chilo-style-root';
            root.innerHTML =
                '<div class="maplibregl-ctrl-group chilo-style-group">' +
                '  <button type="button" class="chilo-style-toggle" id="chilo-style-toggle"' +
                '          title="地图样式" aria-label="地图样式" aria-expanded="false"' +
                '          aria-controls="chilo-style-panel">' +
                '    <span class="maplibregl-ctrl-icon"></span>' +
                '  </button>' +
                '</div>' +
                '<div class="chilo-style-panel" id="chilo-style-panel" hidden>' +
                '  <div class="chilo-style-head">' +
                '    <span class="chilo-style-title">底图样式</span>' +
                '    <span class="chilo-style-badge" id="chilo-style-schema"></span>' +
                '    <span class="chilo-style-actions">' +
                '      <button type="button" class="chilo-style-icon-btn" id="chilo-style-info"' +
                '              title="关于与署名" aria-label="关于与署名" aria-expanded="false">' + ICON_INFO + '</button>' +
                '      <button type="button" class="chilo-style-icon-btn" id="chilo-style-close"' +
                '              title="关闭" aria-label="关闭">' + ICON_CLOSE + '</button>' +
                '    </span>' +
                '  </div>' +
                '  <div class="chilo-style-grid" id="chilo-style-grid" role="listbox" aria-label="候选地图样式"></div>' +
                '  <div class="chilo-style-foot">' +
                '    <label><input type="checkbox" id="chilo-style-show-all"> 显示全部</label>' +
                '    <span class="chilo-style-status" id="chilo-style-status"></span>' +
                '  </div>' +
                '  <div class="chilo-style-about" id="chilo-style-about" hidden></div>' +
                '</div>';

            ui.root = root;
            ui.toggle = root.querySelector('#chilo-style-toggle');
            ui.panel = root.querySelector('#chilo-style-panel');
            ui.grid = root.querySelector('#chilo-style-grid');
            ui.showAll = root.querySelector('#chilo-style-show-all');
            ui.schema = root.querySelector('#chilo-style-schema');
            ui.status = root.querySelector('#chilo-style-status');
            ui.info = root.querySelector('#chilo-style-info');
            ui.close = root.querySelector('#chilo-style-close');
            ui.about = root.querySelector('#chilo-style-about');
            ui.showAll.checked = showAll;
            ui.schema.textContent = schemaLabel(schema) + ' · ' + options.profile.scheme + ' · ' + options.profile.format;

            ui.toggle.addEventListener('click', function (e) {
                e.stopPropagation();
                setPanelOpen(ui.panel.hidden);
            });
            ui.close.addEventListener('click', function (e) {
                e.stopPropagation();
                setPanelOpen(false);
                ui.toggle.focus();
            });
            ui.info.addEventListener('click', function (e) {
                e.stopPropagation();
                aboutOpen = !aboutOpen;
                ui.about.hidden = !aboutOpen;
                ui.info.setAttribute('aria-expanded', String(aboutOpen));
                if (aboutOpen) renderAbout(lastInfoEntry);
            });
            ui.showAll.addEventListener('change', function (e) {
                showAll = e.target.checked;
                writeStore(SHOW_ALL_KEY, showAll ? '1' : '0');
                // 收起列表时若当前样式不兼容，回到默认样式，避免选中态与实际渲染不一致
                if (!showAll && activeEntry && !isCompatible(activeEntry)) {
                    renderCards();
                    apply(AUTO_ID);
                    return;
                }
                renderCards();
            });
            // 卡片用事件委托，重绘后无需重新绑定
            ui.grid.addEventListener('click', function (e) {
                var card = e.target.closest ? e.target.closest('.chilo-style-card') : null;
                if (card && ui.grid.contains(card)) apply(card.getAttribute('data-style-id'));
            });
            document.addEventListener('click', onDocumentClick);
            document.addEventListener('keydown', onDocumentKeydown);
            return root;
        }

        /** 卡片式候选列表：兼容项优先，勾选「显示全部」时追加跨 schema 项并打上警示角标。 */
        function renderCards() {
            if (!ui.grid) return;
            ui.grid.innerHTML = '';
            var compatible = [], others = [];
            entries.forEach(function (entry) {
                (isCompatible(entry) ? compatible : others).push(entry);
            });

            function addCards(list, warn) {
                list.forEach(function (entry) {
                    var active = entry.id === selectedId;
                    var card = document.createElement('button');
                    card.type = 'button';
                    card.className = 'chilo-style-card' + (active ? ' is-active' : '') +
                        (warn ? ' is-incompatible' : '');
                    card.setAttribute('data-style-id', entry.id);
                    card.setAttribute('role', 'option');
                    card.setAttribute('aria-selected', String(active));
                    card.title = warn
                        ? entry.label + '（' + schemaLabel(entry.schema) + ' schema，与当前数据可能不匹配）'
                        : entry.label;

                    var sw = entry.swatch || {};
                    var swatch = document.createElement('span');
                    swatch.className = 'chilo-style-swatch';
                    if (sw.land) swatch.style.setProperty('--sw-land', sw.land);
                    if (sw.water) swatch.style.setProperty('--sw-water', sw.water);
                    if (sw.road) swatch.style.setProperty('--sw-road', sw.road);
                    swatch.innerHTML = '<span class="chilo-style-check">' + ICON_CHECK + '</span>' +
                        '<span class="chilo-style-warn" aria-hidden="true">⚠</span>';

                    var name = document.createElement('span');
                    name.className = 'chilo-style-name';
                    name.textContent = entry.label;

                    card.appendChild(swatch);
                    card.appendChild(name);
                    ui.grid.appendChild(card);
                });
            }

            addCards(compatible, false);
            if (showAll && others.length) {
                var sep = document.createElement('div');
                sep.className = 'chilo-style-sep';
                sep.textContent = '其他 schema · 可能显示空白';
                ui.grid.appendChild(sep);
                addCards(others, true);
            }
        }

        function setBusy(value) {
            busy = value;
            if (ui.panel) {
                if (value) ui.panel.classList.add('is-busy');
                else ui.panel.classList.remove('is-busy');
            }
        }

        /** 署名 / 来源 / 许可证：只在用户点击 info 图标后渲染，默认完全不展示。 */
        function renderAbout(entry) {
            if (!ui.about) return;
            var eff = entry;
            var credit = eff && eff.credit ? eff.credit : 'Chilo 内置';
            var rows = [
                '<div class="chilo-style-about-row"><span class="chilo-style-about-label">当前样式：</span>' +
                escapeHtml(eff ? eff.label : '—') + '</div>',
                '<div class="chilo-style-about-row"><span class="chilo-style-about-label">署名：</span>' +
                escapeHtml(credit) + '</div>'
            ];
            if (eff && eff.version) {
                rows.push('<div class="chilo-style-about-row"><span class="chilo-style-about-label">上游版本：</span>' +
                    escapeHtml(eff.version) + '</div>');
            }
            if (eff && eff.repo) {
                rows.push('<div class="chilo-style-about-row"><span class="chilo-style-about-label">来源：</span>' +
                    '<a href="' + escapeHtml(eff.repo) + '" target="_blank" rel="noopener noreferrer">GitHub 仓库</a></div>');
            }
            if (eff && eff.license) {
                // 上游 LICENSE.md 随工程一起分发，可离线查看
                var licenseLink = eff.repo
                    ? ' · <a href="' + STYLE_BASE + 'licenses/' + eff.id + '.md" ' +
                      'target="_blank" rel="noopener noreferrer">LICENSE</a>'
                    : '';
                rows.push('<div class="chilo-style-about-row"><span class="chilo-style-about-label">许可：</span>' +
                    escapeHtml(eff.license) + licenseLink + '</div>');
            }
            rows.push('<div class="chilo-style-about-row chilo-style-about-label">' +
                '样式文件与 LICENSE 均随工程本地分发，运行时不请求外部资源。</div>');
            ui.about.innerHTML = rows.join('');
        }

        function updateInfo(entry, warning) {
            lastInfoEntry = entry;
            if (!ui.status) return;
            var parts = ['当前：' + (entry ? entry.label : '—')];
            if (warning) parts.push('<span class="chilo-warn">' + warning + '</span>');
            ui.status.innerHTML = parts.join(' · ');
            // 不占版面，但鼠标悬停 info 图标即可看到署名（满足 CC BY 可查要求）
            if (ui.info) {
                ui.info.title = '关于与署名 · ' + (entry && entry.credit ? entry.credit : 'Chilo 内置');
            }
            if (aboutOpen) renderAbout(entry);
        }

        function rawFor(entry) {
            if (entry.builtin === 'debug') return Promise.resolve(clone(DEBUG_LAYERS));
            // 动态样式（VTPK 包内原生样式）用完整地址，静态样式仍从 /static/styles 取
            return fetchJson(entry.url ? absolutize(entry.url) : STYLE_BASE + entry.file);
        }

        /**
         * 应用某个样式。任何失败都会退到内置调试图层，保证地图不空白。
         */
        function apply(id) {
            if (busy) return Promise.resolve(null);
            setBusy(true);
            var resolved = resolveStyleId(id, entries, options.defaultStyleId);
            var entry = find(resolved) || find(DEBUG_ID) || entries[0];
            return rawFor(entry)
                .then(function (raw) {
                    var style = adaptStyle(raw, {
                        source: options.source,
                        sprite: spriteUrl(entry),
                        glyphs: options.glyphs || DEFAULT_GLYPHS,
                        resolve: resolver.resolve
                    });
                    activeEntry = Object.assign({}, entry, {chosenId: entry.id});
                    map.setStyle(style, {diff: false});
                    writeStore(STORAGE_PREFIX + options.tilesetName, entry.id);
                    selectedId = entry.id;
                    renderCards();
                    updateInfo(entry, null);
                    return entry;
                })
                .catch(function (error) {
                    console.warn('[ChiloStyleSwitcher] 样式加载失败，回退到调试图层:', error);
                    // catalog 中确实存在兜底条目才重试，避免 debug 缺失时递归
                    if (entry.id !== DEBUG_ID && find(DEBUG_ID)) {
                        setBusy(false);
                        return apply(DEBUG_ID);
                    }
                    updateInfo(null, '样式加载失败');
                    return null;
                })
                .then(function (result) {
                    setBusy(false);
                    return result;
                });
        }

        return fetchJson(CATALOG_URL)
            .then(function (data) {
                catalog = data;
                entries = (data.styles || []).slice().concat(options.extraStyles || []);
                if (!entries.length) throw new Error('catalog.json 中没有样式');
                schema = options.schema || detectSchema(options.data);
                return fetchJson(FONT_ENDPOINT).catch(function () { return []; });
            })
            .then(function (fonts) {
                // vtpk 的样式引用包内字体栈（Arial Bold / PMingLiU Regular ...），
                // 用包内字体名解析 text-font 才能命中 /api/tilesets/{name}/fonts 的字形。
                resolver = buildFontResolver(options.fontNames && options.fontNames.length
                    ? options.fontNames : fonts);
                injectCss();
                map.addControl(createControl(), 'bottom-right');
                // 右下角控件容器默认与经纬度输入框同为 z-index:2，窄屏浮层会被输入框盖住；
                // 提升一档，保证展开的候选面板始终在最上层。
                if (ui.root && ui.root.parentElement) {
                    ui.root.parentElement.style.zIndex = '3';
                }
                var saved = readStore(STORAGE_PREFIX + options.tilesetName);
                // 'auto' / 失效的历史 id / 与当前数据不兼容的历史选择，统一回到实际默认样式
                var initialId = resolveInitialStyleId(saved, entries, options.defaultStyleId, schema);
                selectedId = resolveStyleId(initialId, entries, options.defaultStyleId);
                renderCards();
                return apply(initialId);
            })
            .then(function () {
                return {
                    apply: apply,
                    getActiveStyle: function () { return activeEntry; },
                    getCatalog: function () { return catalog; },
                    getSchema: function () { return schema; },
                    getFonts: function () { return resolver.names; },
                    rerender: renderCards
                };
            });
    }

    return {
        SOURCE_ID: SOURCE_ID,
        DEBUG_ID: DEBUG_ID,
        AUTO_ID: AUTO_ID,
        DEBUG_LAYERS: DEBUG_LAYERS,
        resolveStyleId: resolveStyleId,
        resolveInitialStyleId: resolveInitialStyleId,
        detectSchema: detectSchema,
        buildFontResolver: buildFontResolver,
        normalizeFontValue: normalizeFontValue,
        adaptStyle: adaptStyle,
        create: create
    };
});
