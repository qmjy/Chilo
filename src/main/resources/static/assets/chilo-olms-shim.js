/*
 * ol-mapbox-style UMD 兼容垫片
 * ---------------------------------------------------------------------------
 * 工程内置的是 OpenLayers 9.2.4 的 legacy full build（ol.js），全局命名空间
 * 以 ol.style.Circle / ol.format.MVT / ol.tileurlfunction 这类路径暴露。
 * ol-mapbox-style 12.3.0 的 UMD 浏览器分支正是按这些路径取依赖，唯一例外是
 * ol/TileState.js —— full build 没有导出这个枚举，而插件在创建 VectorTile
 * source / 处理瓦片错误时会读 TileState.EMPTY / ERROR。
 * 这里按 OL 9 的枚举值补齐，使插件可以直接复用页面已加载的 ol，
 * 无需再打包一份独立的 OpenLayers（避免两套类实例互不相认）。
 * 必须在 ol.js 之后、olms.js 之前引入。
 */
(function () {
    'use strict';
    var ol = typeof globalThis !== 'undefined' ? globalThis.ol : null;
    if (!ol) {
        return;
    }
    if (!ol.TileState) {
        ol.TileState = {IDLE: 0, LOADING: 1, LOADED: 2, ERROR: 3, EMPTY: 4, ABORT: 5};
    }
})();
