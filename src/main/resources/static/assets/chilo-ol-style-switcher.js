/*
 * Chilo OpenLayers 样式切换器（ol-mapbox-style 驱动）
 * ---------------------------------------------------------------------------
 * 与 maplibre-vector.html 的 ChiloStyleSwitcher 共用同一份 catalog.json、
 * 同一套 style.json 资源与同一个「本地化适配」函数 adaptStyle()，区别只在
 * 「怎么把 MapLibre Style 落到地图上」：
 *
 *   主路径：ol-mapbox-style 12.3.0 的 apply(layerGroup, style)
 *           —— 插件解析 style.sources 里的 vector source 描述，创建
 *              ol.source.VectorTile + ol.format.MVT，并按 style.layers
 *              生成完整的 ol 样式函数（含 sprite / 表达式 / filter）。
 *           瓦片描述来自 chilo-tile-source.js，与 MapLibre 页完全一致。
 *   兜底路径：插件缺失或样式渲染失败时，用 chilo-tile-source.js 直接构造
 *           ol.source.VectorTile（ol.format.MVT + 自实现 tms 翻转），
 *           配一个内置的通用样式函数，保证地图永远不空白。
 *
 * 已知的插件限制（已在实现里规避）：
 *   · scheme=tms 时插件会把 {y} 替换成 {-y}；OL 的 {-y} 依赖「全幅 tileGrid」
 *     的 getFullTileRange().getHeight()，若 style.sources 带 bounds 会得到
 *     负数 y。因此 OL 侧不把 bounds 写进 source，改用 layer.setExtent() 限流。
 *   · legacy full build 的 ol.js 未导出 TileState 枚举，由 chilo-olms-shim.js 补齐。
 *
 * catalog.json 只登记真实样式；'auto' 由 ChiloStyleSwitcher.resolveStyleId()
 * 统一解析成当前数据源的默认样式，历史 localStorage 值仍可正常读取。
 *
 * 依赖：ol 9.x、ol-mapbox-style(可选)、ChiloTileSource、ChiloStyleSwitcher。
 */
(function (global, factory) {
    'use strict';
    var api = factory();
    if (typeof module === 'object' && module.exports) {
        module.exports = api;
    }
    global.ChiloOlStyleSwitcher = api;
})(typeof globalThis !== 'undefined' ? globalThis : this, function () {
    'use strict';

    var SOURCE_ID = 'osm-tiles';
    var CATALOG_URL = '/static/styles/catalog.json';
    var STYLE_BASE = '/static/styles/';
    var SPRITE_BASE = '/static/sprites/';
    var FONT_ENDPOINT = '/api/fonts';
    var DEFAULT_GLYPHS = '/api/fonts/{fontstack}/{range}.pbf';
    var STORAGE_PREFIX = 'chilo.ol.style.';
    var SHOW_ALL_KEY = STORAGE_PREFIX + 'showAll';
    var host = typeof globalThis !== 'undefined' ? globalThis : {};

    var ICON_INFO = '<svg viewBox="0 0 20 20" aria-hidden="true">' +
        '<circle cx="10" cy="10" r="8" fill="none" stroke="currentColor" stroke-width="1.6"/>' +
        '<path d="M10 9v5" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round"/>' +
        '<circle cx="10" cy="6.3" r="1.05" fill="currentColor"/></svg>';
    var ICON_CLOSE = '<svg viewBox="0 0 20 20" aria-hidden="true">' +
        '<path d="M5 5l10 10M15 5L5 15" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round"/></svg>';
    var ICON_CHECK = '<svg viewBox="0 0 16 16" aria-hidden="true">' +
        '<path d="M3.5 8.2l3 3 6-6" fill="none" stroke="currentColor" stroke-width="2" ' +
        'stroke-linecap="round" stroke-linejoin="round"/></svg>';

    var WATER_LAYERS = ['water', 'waterway', 'water_name', 'water_polygons', 'water_lines', 'ocean'];
    var ROAD_LAYERS = ['transportation', 'transportation_name', 'streets', 'street_polygons',
        'street_labels', 'street_labels_points', 'aeroway'];
    var LABEL_LAYERS = ['place', 'place_labels', 'poi', 'pois', 'mountain_peak',
        'boundary_labels', 'aerodrome_label', 'housenumber', 'addresses'];
    var AREA_LAYERS = ['building', 'buildings', 'landuse', 'landcover', 'park', 'sites', 'land'];
    var LINE_LAYERS = ['boundaries', 'boundary'];

    function clone(value) {
        return value === undefined ? value : JSON.parse(JSON.stringify(value));
    }

    function absolutize(url) {
        if (!url || typeof url !== 'string' || url.charAt(0) !== '/') return url;
        if (typeof location === 'undefined' || !location.origin) return url;
        return location.origin + url;
    }

    function fetchJson(url) {
        return fetch(url, {cache: 'no-cache'}).then(function (response) {
            if (!response.ok) throw new Error('HTTP ' + response.status + ' ' + url);
            return response.json();
        });
    }

    function readStore(key) {
        try { return host.localStorage ? host.localStorage.getItem(key) : null; } catch (e) { return null; }
    }

    function writeStore(key, value) {
        try { if (host.localStorage) host.localStorage.setItem(key, value); } catch (e) { /* 隐私模式 */ }
    }

    function escapeHtml(value) {
        return String(value == null ? '' : value).replace(/[&<>"']/g, function (c) {
            return '&#' + c.charCodeAt(0) + ';';
        });
    }

    function schemaLabel(schema) {
        if (schema === 'openmaptiles') return 'OpenMapTiles';
        if (schema === 'shortbread') return 'Shortbread';
        if (schema === 'esri') return 'Esri VTPK';
        return '未知 schema';
    }

    /* ---------- 兜底：不依赖插件的 MVT 加载与通用样式 ---------- */

    function paletteFor(entry) {
        var sw = (entry && entry.swatch) || {};
        var dark = entry && entry.theme === 'dark';
        return {
            background: dark ? '#0d2b45' : '#f7f7f5',
            water: sw.water || (dark ? '#00263D' : '#cfe3f2'),
            land: typeof sw.land === 'string' && sw.land.charAt(0) === '#'
                ? sw.land : (dark ? '#123a5c' : '#f2efe6'),
            road: sw.road || (dark ? '#70CBFF' : '#ffffff'),
            line: dark ? '#70cbff' : '#5b7c99',
            text: dark ? '#ffffff' : '#333333',
            halo: dark ? '#123a5c' : '#ffffff'
        };
    }

    function buildFallbackStyle(ol, palette) {
        var cache = {};
        function textOf(feature) {
            return feature.get('name') || feature.get('name:latin') ||
                feature.get('name_en') || feature.get('name_en') || '';
        }
        function label(text) {
            if (!text) return null;
            return new ol.style.Style({
                text: new ol.style.Text({
                    text: String(text),
                    font: '12px Calibri, "Microsoft YaHei", sans-serif',
                    fill: new ol.style.Fill({color: palette.text}),
                    stroke: new ol.style.Stroke({color: palette.halo, width: 3}),
                    overflow: true
                })
            });
        }
        return function (feature, resolution) {
            var layer = feature.get('layer') || '';
            var geometry = feature.getGeometry && feature.getGeometry();
            var type = geometry && geometry.getType ? geometry.getType() : 'Point';
            var key = layer + '|' + type;
            if (cache[key]) return cache[key];

            var style;
            if (LABEL_LAYERS.indexOf(layer) >= 0) {
                return label(textOf(feature));
            }
            if (WATER_LAYERS.indexOf(layer) >= 0) {
                style = type.indexOf('Line') >= 0
                    ? new ol.style.Style({stroke: new ol.style.Stroke({color: palette.water, width: 3})})
                    : new ol.style.Style({fill: new ol.style.Fill({color: palette.water})});
            } else if (ROAD_LAYERS.indexOf(layer) >= 0) {
                style = new ol.style.Style({
                    stroke: new ol.style.Stroke({color: palette.road, width: widthFor(feature)})
                });
            } else if (AREA_LAYERS.indexOf(layer) >= 0) {
                style = new ol.style.Style({
                    fill: new ol.style.Fill({color: palette.land}),
                    stroke: new ol.style.Stroke({color: palette.line, width: 1})
                });
            } else if (LINE_LAYERS.indexOf(layer) >= 0) {
                style = new ol.style.Style({
                    stroke: new ol.style.Stroke({color: palette.line, width: 1})
                });
            } else {
                // 任意 schema 的兜底：点/线/面都给一个可见样式，避免整图空白
                style = new ol.style.Style({
                    stroke: new ol.style.Stroke({color: '#00bcd4', width: 1}),
                    fill: new ol.style.Fill({color: 'rgba(238,238,238,0.45)'}),
                    image: new ol.style.Circle({
                        radius: 2.5,
                        fill: new ol.style.Fill({color: '#f2934a'})
                    })
                });
            }
            cache[key] = style;
            return style;
        };
    }

    function widthFor(feature) {
        switch (feature.get('class')) {
            case 'motorway': return 5;
            case 'trunk': return 4;
            case 'primary': return 3;
            case 'secondary': return 2;
            default: return 1;
        }
    }

    /* ---------- 控件 ---------- */

    function create(options) {
        var ol = options.ol;
        var map = options.map;
        var group = options.styleGroup;
        var olms = options.olms;
        var adapter = host.ChiloStyleSwitcher;
        var tileSource = host.ChiloTileSource;

        var catalog, resolver, schema, entries, activeEntry = null, busy = false;
        var showAll = readStore(SHOW_ALL_KEY) === '1';
        var selectedId = null;
        var aboutOpen = false;
        var lastInfoEntry = null;
        var pluginAvailable = !!(olms && typeof olms.apply === 'function');
        var engine = pluginAvailable ? 'plugin' : 'fallback';
        var fallbackLayer = null;
        var extent = tileSource.toOlExtent(options.data && options.data.bounds, ol);
        var ui = {};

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
            return entry.spriteUrl ? absolutize(entry.spriteUrl)
                : absolutize(SPRITE_BASE + (entry.sprite || 'streets') + '/sprite');
        }

        function rawFor(entry) {
            if (entry.builtin === 'debug') return Promise.resolve(clone(adapter.DEBUG_LAYERS));
            return fetchJson(entry.url ? absolutize(entry.url) : STYLE_BASE + entry.file);
        }

        function adapt(raw, entry) {
            return adapter.adaptStyle(raw, {
                source: clone(options.source),
                sprite: spriteUrl(entry),
                glyphs: absolutize(options.glyphs || DEFAULT_GLYPHS),
                resolve: resolver.resolve
            });
        }

        /** 插件创建的 VectorTile 图层统一按数据 bounds 限流，避免范围外 404 */
        function applyExtentToLayers() {
            if (!extent) return;
            group.getLayers().forEach(function (layer) {
                var source = layer && layer.getSource && layer.getSource();
                var isVectorTile = source && ol.source && ol.source.VectorTile &&
                    source instanceof ol.source.VectorTile;
                if (isVectorTile && layer.setExtent) layer.setExtent(extent);
            });
        }

        function renderPlugin(style) {
            group.getLayers().clear();
            return olms.apply(group, style, {
                projection: 'EPSG:3857',
                styleUrl: location.origin + STYLE_BASE
            }).then(function () {
                applyExtentToLayers();
                engine = 'plugin';
                map.render();
            });
        }

        function renderFallback(entry) {
            var palette = paletteFor(entry);
            if (!fallbackLayer) {
                fallbackLayer = new ol.layer.VectorTile({
                    declutter: true,
                    background: palette.background,
                    source: new ol.source.VectorTile(tileSource.buildOlSourceOptions(
                        options.tilesetName, options.data, options.profile,
                        options.hostUrl, ol)),
                    style: buildFallbackStyle(ol, palette)
                });
            } else {
                fallbackLayer.setStyle(buildFallbackStyle(ol, palette));
                fallbackLayer.setBackground(palette.background);
            }
            if (extent && fallbackLayer.setExtent) fallbackLayer.setExtent(extent);
            group.getLayers().clear();
            group.getLayers().push(fallbackLayer);
            engine = 'fallback';
            map.render();
            return Promise.resolve();
        }

        function render(style, entry) {
            if (pluginAvailable && engine !== 'fallback') {
                return renderPlugin(style).catch(function (error) {
                    console.warn('[ChiloOlStyleSwitcher] ol-mapbox-style 渲染失败，回退内置 MVT 样式:', error);
                    pluginAvailable = false;
                    return renderFallback(entry);
                });
            }
            return renderFallback(entry);
        }

        function setPanelOpen(open) {
            if (!ui.panel) return;
            ui.panel.hidden = !open;
            ui.toggle.setAttribute('aria-expanded', String(open));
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

        function renderAbout(entry) {
            if (!ui.about) return;
            var eff = entry;
            var rows = [
                '<div class="chilo-style-about-row"><span class="chilo-style-about-label">当前样式：</span>' +
                escapeHtml(eff ? eff.label : '—') + '</div>',
                '<div class="chilo-style-about-row"><span class="chilo-style-about-label">渲染引擎：</span>' +
                (engine === 'plugin' ? 'ol-mapbox-style (MVT)' : '内置 MVT 兜底') + '</div>',
                '<div class="chilo-style-about-row"><span class="chilo-style-about-label">署名：</span>' +
                escapeHtml(eff && eff.credit ? eff.credit : 'Chilo 内置') + '</div>'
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
            if (ui.info) ui.info.title = '关于与署名 · ' + (entry && entry.credit ? entry.credit : 'Chilo 内置');
            if (aboutOpen) renderAbout(entry);
        }

        function setBusy(value) {
            busy = value;
            if (ui.panel) {
                if (value) ui.panel.classList.add('is-busy');
                else ui.panel.classList.remove('is-busy');
            }
        }

        function apply(id) {
            if (busy) return Promise.resolve(null);
            setBusy(true);
            var resolved = adapter.resolveStyleId(id, entries, options.defaultStyleId);
            var entry = find(resolved) || find(adapter.DEBUG_ID) || entries[0];
            return rawFor(entry)
                .then(function (raw) {
                    var style = adapt(raw, entry);
                    activeEntry = Object.assign({}, entry, {chosenId: entry.id});
                    return render(style, entry);
                })
                .then(function () {
                    writeStore(STORAGE_PREFIX + options.tilesetName, entry.id);
                    selectedId = entry.id;
                    renderCards();
                    updateInfo(entry, null);
                    return entry;
                })
                .catch(function (error) {
                    console.warn('[ChiloOlStyleSwitcher] 样式加载失败，回退到调试图层:', error);
                    // catalog 中确实存在兜底条目才重试，避免 debug 缺失时递归
                    if (entry.id !== adapter.DEBUG_ID && find(adapter.DEBUG_ID)) {
                        setBusy(false);
                        return apply(adapter.DEBUG_ID);
                    }
                    updateInfo(null, '样式加载失败');
                    return null;
                })
                .then(function (result) {
                    setBusy(false);
                    return result;
                });
        }

        function buildUiElement() {
            var root = document.createElement('div');
            root.className = 'ol-control chilo-style-root chilo-ol-style-root';
            root.innerHTML =
                '<button type="button" class="chilo-style-toggle" id="chilo-ol-style-toggle"' +
                '        title="地图样式" aria-label="地图样式" aria-expanded="false"' +
                '        aria-controls="chilo-ol-style-panel">' +
                '  <span class="chilo-style-toggle-icon"></span>' +
                '</button>' +
                '<div class="chilo-style-panel" id="chilo-ol-style-panel" hidden>' +
                '  <div class="chilo-style-head">' +
                '    <span class="chilo-style-title">底图样式</span>' +
                '    <span class="chilo-style-badge" id="chilo-ol-style-schema"></span>' +
                '    <span class="chilo-style-actions">' +
                '      <button type="button" class="chilo-style-icon-btn" id="chilo-ol-style-info"' +
                '              title="关于与署名" aria-label="关于与署名" aria-expanded="false">' + ICON_INFO + '</button>' +
                '      <button type="button" class="chilo-style-icon-btn" id="chilo-ol-style-close"' +
                '              title="关闭" aria-label="关闭">' + ICON_CLOSE + '</button>' +
                '    </span>' +
                '  </div>' +
                '  <div class="chilo-style-grid" id="chilo-ol-style-grid" role="listbox" aria-label="候选地图样式"></div>' +
                '  <div class="chilo-style-foot">' +
                '    <label><input type="checkbox" id="chilo-ol-style-show-all"> 显示全部</label>' +
                '    <span class="chilo-style-status" id="chilo-ol-style-status"></span>' +
                '  </div>' +
                '  <div class="chilo-style-about" id="chilo-ol-style-about" hidden></div>' +
                '</div>';

            ui.root = root;
            ui.toggle = root.querySelector('#chilo-ol-style-toggle');
            ui.panel = root.querySelector('#chilo-ol-style-panel');
            ui.grid = root.querySelector('#chilo-ol-style-grid');
            ui.showAll = root.querySelector('#chilo-ol-style-show-all');
            ui.schema = root.querySelector('#chilo-ol-style-schema');
            ui.status = root.querySelector('#chilo-ol-style-status');
            ui.info = root.querySelector('#chilo-ol-style-info');
            ui.close = root.querySelector('#chilo-ol-style-close');
            ui.about = root.querySelector('#chilo-ol-style-about');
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
                if (!showAll && activeEntry && !isCompatible(activeEntry)) {
                    renderCards();
                    apply(adapter.AUTO_ID);
                    return;
                }
                renderCards();
            });
            ui.grid.addEventListener('click', function (e) {
                var card = e.target.closest ? e.target.closest('.chilo-style-card') : null;
                if (card && ui.grid.contains(card)) apply(card.getAttribute('data-style-id'));
            });
            document.addEventListener('click', onDocumentClick);
            document.addEventListener('keydown', onDocumentKeydown);
            return root;
        }

        return fetchJson(CATALOG_URL)
            .then(function (data) {
                catalog = data;
                entries = (data.styles || []).slice().concat(options.extraStyles || []);
                if (!entries.length) throw new Error('catalog.json 中没有样式');
                schema = options.schema || adapter.detectSchema(options.data);
                return fetchJson(FONT_ENDPOINT).catch(function () { return []; });
            })
            .then(function (fonts) {
                resolver = adapter.buildFontResolver(options.fontNames && options.fontNames.length
                    ? options.fontNames : fonts);
                map.addControl(new ol.control.Control({element: buildUiElement()}));

                var saved = readStore(STORAGE_PREFIX + options.tilesetName);
                // 与 MapLibre 侧共用兼容判定：历史选择不兼容当前数据时回到默认样式
                var initialId = adapter.resolveInitialStyleId(saved, entries,
                    options.defaultStyleId, schema);
                selectedId = adapter.resolveStyleId(initialId, entries, options.defaultStyleId);
                renderCards();
                return apply(initialId);
            })
            .then(function () {
                return {
                    apply: apply,
                    getActiveStyle: function () { return activeEntry; },
                    getEngine: function () { return engine; },
                    getCatalog: function () { return catalog; },
                    getSchema: function () { return schema; },
                    rerender: renderCards
                };
            });
    }

    return {
        SOURCE_ID: SOURCE_ID,
        paletteFor: paletteFor,
        buildFallbackStyle: buildFallbackStyle,
        create: create
    };
});
