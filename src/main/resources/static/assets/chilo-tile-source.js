/*
 * Chilo 矢量瓦片数据源描述（MapLibre / OpenLayers 共用）
 * ---------------------------------------------------------------------------
 * 统一两个预览页对 tiles.json（TileJSON）的解读，避免同一份元数据在
 * maplibre-vector.html 与 openlayers-vector.html 里被解析成两套不同的 URL。
 *
 * 瓦片集元数据统一走 /api/tilesets/{name}/tiles.json（TileJSON）；
 * .vtpk 数据源由 MapServerTilesetsRestController 返回包内 TileJSON，
 * 额外带 style / glyphs / sprite / fonts，由 vtpkStyleOptions() 转成样式切换器选项。
 *
 * 与后端约定（见 MapServerTilesetsRestController#getPbfOfMvtBytes）：
 *   · 带 .mbtiles / .vtpk / .tpk / .tpkx 后缀的是打包格式，按 TMS 的
 *     tile_row = y 查库，前端必须把 XYZ 的 y 翻转后请求；
 *   · 不带打包后缀的是松散 z/x/y.pbf 目录，直接按 XYZ 的 y 取文件。
 * 后端不做 y 轴翻转，所以 scheme 必须由前端依据数据源类型兜底，
 * 不能只依赖 metadata.scheme（很多 mbtiles 该字段为 null）。
 *
 * 输出的核心对象是与 MapLibre Style Spec 兼容的 vector source 描述：
 *   {type:'vector', tiles:[...], scheme, minzoom, maxzoom, tileSize,
 *    bounds?, attribution}
 * MapLibre 直接把它放进 style.sources；OpenLayers 侧通过 ol-mapbox-style
 * 插件把同一份描述转成 ol.source.VectorTile（见 chilo-ol-style-switcher.js）。
 * 因此「加载哪些瓦片、怎么拼 URL、y 要不要翻转」只在这里定义一次。
 *
 * 依赖：无。可在 Node 中 require 做纯逻辑单测。
 */
(function (global, factory) {
    'use strict';
    var api = factory();
    if (typeof module === 'object' && module.exports) {
        module.exports = api;
    }
    global.ChiloTileSource = api;
})(typeof globalThis !== 'undefined' ? globalThis : this, function () {
    'use strict';

    // 与 MapServerWebController#maplibre / #openlayers 的分发保持一致
    var PACKAGED_EXTENSIONS = ['mbtiles', 'vtpk', 'tpk', 'tpkx'];

    var DEFAULT_ATTRIBUTION =
        "<a href='https://github.com/qmjy/Chilo'>github</a> | &copy; " +
        "<a href='https://www.openstreetmap.org/copyright'>OpenStreetMap</a> contributors";

    /** 只有合法的 WGS84 经纬度范围才使用，避免把投影坐标（vtpk）当成 bounds */
    function normalizeBounds(bounds) {
        if (!Array.isArray(bounds) || bounds.length !== 4) return undefined;
        var values = bounds.map(Number);
        if (values.some(function (v) { return !Number.isFinite(v); })) return undefined;
        var left = values[0], bottom = values[1], right = values[2], top = values[3];
        if (left < -180 || right > 180 || bottom < -90 || top > 90 ||
            left >= right || bottom >= top) return undefined;
        return values;
    }

    /** center 可能是 JSON 数组、JSON 字符串，或者缺失 / 非法 */
    function normalizeCenter(center) {
        var value = center;
        if (typeof value === 'string') {
            try {
                value = JSON.parse(value);
            } catch (e) {
                return null;
            }
        }
        if (!Array.isArray(value) || value.length < 3) return null;
        var numbers = value.slice(0, 3).map(Number);
        return numbers.every(Number.isFinite) ? numbers : null;
    }

    function numberOr(value, fallback) {
        var n = Number(value);
        return Number.isFinite(n) ? n : fallback;
    }

    /**
     * 依据瓦片集名称 + tiles.json 推导渲染参数。
     * 返回字段与原先 maplibre-vector.html 内联的 getTileSourceProfile 完全一致。
     */
    function getProfile(tilesetName, data) {
        var dot = String(tilesetName || '').lastIndexOf('.');
        var ext = dot >= 0 ? tilesetName.substring(dot + 1).toLowerCase() : '';
        var isDirectory = PACKAGED_EXTENSIONS.indexOf(ext) < 0;
        var isShortbread = !!data && data.name === 'Shortbread';
        var declaredScheme = data && data.scheme;

        return {
            isDirectory: isDirectory,
            isShortbread: isShortbread,
            scheme: (declaredScheme === 'xyz' || declaredScheme === 'tms')
                ? declaredScheme
                : (isDirectory ? 'xyz' : 'tms'),
            format: (data && data.format) || 'pbf',
            sprite: isShortbread && !isDirectory ? 'versatiles' : 'streets',
            styleFile: isShortbread ? 'VersaTiles.json' : 'blue.json',
            boundaryColor: isShortbread ? '#00263D' : '#70CBFF',
            // 保留两个原模板各自的初始视图
            center: isDirectory ? [73.229304, 3.203067] : [110, 30],
            zoom: isDirectory ? 12 : 3
        };
    }

    /** MapLibre / ol-mapbox-style 共用的 {z}/{x}/{y} 模板（scheme 由客户端解释） */
    function buildTileTemplate(tilesetName, profile, hostUrl) {
        return hostUrl + '/api/tilesets/' + tilesetName +
            '/{z}/{x}/{y}.' + profile.format;
    }

    /**
     * 构造 MapLibre Style Spec 的 vector source 描述。
     *
     * @param {Object} options
     *   includeBounds {boolean} 是否写入 bounds。
     *     MapLibre：打包格式写入 bounds，可避免空白区域发起无效请求；
     *     OpenLayers + ol-mapbox-style：scheme=tms 时不能写 bounds —— 插件会把
     *     {y} 换成 {-y}，而 OL 的 {-y} 依赖「全幅 tileGrid」的 getHeight()；
     *     带 bounds 的 tileGrid 会得到负数 y。OL 侧改用 layer.setExtent() 限流。
     *   attribution {string} 覆盖默认署名
     */
    function buildSource(tilesetName, data, profile, hostUrl, options) {
        var opts = options || {};
        var source = {
            type: 'vector',
            tiles: [buildTileTemplate(tilesetName, profile, hostUrl)],
            scheme: profile.scheme,
            minzoom: numberOr(data && data.minzoom, 0),
            maxzoom: numberOr(data && data.maxzoom, 22),
            // TileJSON.tileSize 优先（Esri vtpk 有 256 / 512 两种），缺失时沿用 512
            tileSize: numberOr(data && data.tileSize, 0) > 0
                ? numberOr(data.tileSize, 512) : 512,
            // 原 maplibre-vector.html 使用固定署名，这里保持默认不变；
            // OpenLayers 侧通过 opts.attribution 传入 tiles.json 自带署名
            attribution: opts.attribution || DEFAULT_ATTRIBUTION
        };
        if (opts.includeBounds) {
            var bounds = normalizeBounds(data && data.bounds);
            if (bounds) source.bounds = bounds;
        }
        return source;
    }

    /**
     * 初始视图：优先 tiles.json 的 center，其次 bounds 中心，最后中国概览。
     * 返回 WGS84 [lon, lat, zoom]，由各引擎自行投影。
     */
    function getInitialView(data, profile) {
        var center = normalizeCenter(data && data.center);
        if (center) return {center: [center[0], center[1]], zoom: center[2]};
        var bounds = normalizeBounds(data && data.bounds);
        if (bounds) {
            return {
                center: [(bounds[0] + bounds[2]) / 2, (bounds[1] + bounds[3]) / 2],
                zoom: 8
            };
        }
        return {center: profile.center, zoom: profile.zoom};
    }

    /** 把 WGS84 bounds 投影成 EPSG:3857 extent，供 ol.layer.VectorTile#setExtent */
    function toOlExtent(bounds, ol) {
        var values = normalizeBounds(bounds);
        if (!values || !ol || !ol.proj || !ol.proj.transformExtent) return null;
        return ol.proj.transformExtent(values, 'EPSG:4326', 'EPSG:3857');
    }

    /**
     * 插件不可用时，按同一份 profile 直接构造 ol.source.VectorTile 的配置。
     * tileUrlFunction 自己完成 {z}/{x}/{y} 展开与 tms 翻转，不依赖 OL 的
     * {-y} 占位符，因此 bounds / tileGrid 可以任意设置。
     */
    function buildOlSourceOptions(tilesetName, data, profile, hostUrl, ol) {
        var template = buildTileTemplate(tilesetName, profile, hostUrl);
        var maxZoom = numberOr(data && data.maxzoom, 22);
        var minZoom = numberOr(data && data.minzoom, 0);
        return {
            format: new ol.format.MVT({featureClass: ol.Feature}),
            attributions: (data && data.attribution) || DEFAULT_ATTRIBUTION,
            wrapX: true,
            transition: 0,
            tileGrid: ol.tilegrid.createXYZ({minZoom: minZoom, maxZoom: maxZoom}),
            tileUrlFunction: function (tileCoord) {
                if (!tileCoord) return undefined;
                var z = tileCoord[0];
                var x = tileCoord[1];
                var y = tileCoord[2];
                if (profile.scheme === 'tms') y = Math.pow(2, z) - 1 - y;
                return template
                    .replace('{z}', String(z))
                    .replace('{x}', String(x))
                    .replace('{y}', String(y));
            }
        };
    }

    /** 是否为 Esri vtpk 包（有 /api/tilesets/{name}/... 包内资源开放接口）。 */
    function isVectorTilePackage(tilesetName) {
        return /\.vtpk$/i.test(String(tilesetName || ''));
    }

    /**
     * 所有瓦片集统一请求 /api/tilesets/{name}/tiles.json：
     * vtpk 的 TileJSON 除常规字段外还带 glyphs / sprite / style / fonts，
     * 让两个预览页用同一份包内资源渲染；非 vtpk 返回通用 TileJSON。
     */
    function metadataUrl(tilesetName) {
        return '/api/tilesets/' + tilesetName + '/tiles.json';
    }

    /**
     * 把 vtpk TileJSON 里的开放资源地址转成样式切换器可消费的选项。
     * extraStyles 让「包内 Esri 原生样式」成为默认样式卡片：
     * 只有它带了正确的 source-layer 名、字体栈与雪碧图 key，
     * 通用 OpenMapTiles 样式对 vtpk 只会渲染出空图。
     * schema 显式标注为 esri：vtpk 的 vector_layers 全是包内自有图层名，
     * detectSchema() 只能判为 unknown，会让切换器误以为通用样式都兼容。
     */
    function vtpkStyleOptions(tilesetName, data) {
        if (!isVectorTilePackage(tilesetName) || !data || (!data.style && !data.glyphs)) {
            return {};
        }
        var entry = {
            id: 'vtpk-native',
            label: 'VTPK 内置样式',
            schema: 'any',
            url: data.style,
            spriteUrl: data.sprite,
            theme: 'light',
            glow: '#70CBFF',
            credit: 'Esri 包内样式 / ' + tilesetName,
            swatch: {land: '#f3f0e8', water: '#cfe3f2', road: '#ffffff'}
        };
        return {
            schema: 'esri',
            glyphs: data.glyphs,
            spriteUrl: data.sprite,
            fontNames: Array.isArray(data.fonts) ? data.fonts : [],
            extraStyles: [entry],
            defaultStyleId: entry.id
        };
    }

    return {
        PACKAGED_EXTENSIONS: PACKAGED_EXTENSIONS,
        DEFAULT_ATTRIBUTION: DEFAULT_ATTRIBUTION,
        normalizeBounds: normalizeBounds,
        normalizeCenter: normalizeCenter,
        getProfile: getProfile,
        buildTileTemplate: buildTileTemplate,
        buildSource: buildSource,
        getInitialView: getInitialView,
        toOlExtent: toOlExtent,
        buildOlSourceOptions: buildOlSourceOptions,
        isVectorTilePackage: isVectorTilePackage,
        metadataUrl: metadataUrl,
        vtpkStyleOptions: vtpkStyleOptions
    };
});
