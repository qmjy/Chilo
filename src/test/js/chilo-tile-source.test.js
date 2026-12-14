/*
 * ChiloTileSource 的纯逻辑单测（Node 内置 test runner，不依赖浏览器）。
 * 运行：node --test src/test/js/chilo-tile-source.test.js
 */
'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const path = require('node:path');
const TileSource = require(path.resolve(__dirname,
    '../../main/resources/static/assets/chilo-tile-source.js'));

const VTPK = 'ChineseLabel_WGS_20241206.vtpk';
const TILEJSON = {
    tilejson: '3.0.0',
    name: 'ChineseLabel_WGS',
    format: 'pbf',
    scheme: 'tms',
    minzoom: 8,
    maxzoom: 20,
    center: [114.138855, 22.35883, 18],
    bounds: [113.83, 22.1532, 114.448, 22.5645],
    tiles: ['http://localhost:10101/api/tilesets/' + VTPK + '/{z}/{x}/{y}.pbf'],
    glyphs: 'http://localhost:10101/api/tilesets/' + VTPK + '/fonts/{fontstack}/{range}.pbf',
    sprite: 'http://localhost:10101/api/tilesets/' + VTPK + '/sprites/sprite',
    style: 'http://localhost:10101/api/tilesets/' + VTPK + '/style.json',
    fonts: ['Arial Bold', 'PMingLiU Regular'],
    vector_layers: [{id: 'AFCD_GAZETTED:1/label'}]
};

test('所有瓦片集统一走 /api/tilesets/{name}/tiles.json', () => {
    assert.equal(TileSource.isVectorTilePackage(VTPK), true);
    assert.equal(TileSource.isVectorTilePackage('china.mbtiles'), false);
    assert.equal(TileSource.metadataUrl(VTPK), '/api/tilesets/' + VTPK + '/tiles.json');
    assert.equal(TileSource.metadataUrl('china.mbtiles'), '/api/tilesets/china.mbtiles/tiles.json');
    assert.equal(TileSource.metadataUrl('松散目录'), '/api/tilesets/松散目录/tiles.json');
});

test('vtpk 包内资源转成样式切换器可消费的选项', () => {
    const options = TileSource.vtpkStyleOptions(VTPK, TILEJSON);
    assert.equal(options.defaultStyleId, 'vtpk-native');
    // 显式标注 esri，避免 detectSchema() 把包内自有 source-layer 判成 unknown
    assert.equal(options.schema, 'esri');
    assert.equal(options.glyphs, TILEJSON.glyphs);
    assert.equal(options.spriteUrl, TILEJSON.sprite);
    assert.deepEqual(options.fontNames, TILEJSON.fonts);
    assert.equal(options.extraStyles.length, 1);
    assert.equal(options.extraStyles[0].url, TILEJSON.style);
    assert.equal(options.extraStyles[0].spriteUrl, TILEJSON.sprite);
    assert.equal(options.extraStyles[0].schema, 'any');
});

test('非 vtpk 数据源不产生包内样式选项', () => {
    assert.deepEqual(TileSource.vtpkStyleOptions('china.mbtiles', TILEJSON), {});
    assert.deepEqual(TileSource.vtpkStyleOptions(VTPK, {format: 'pbf'}), {});
});

test('瓦片 URL / 初始视图仍按 TMS 约定生成', () => {
    const profile = TileSource.getProfile(VTPK, TILEJSON);
    assert.equal(profile.scheme, 'tms');
    assert.equal(profile.format, 'pbf');
    const source = TileSource.buildSource(VTPK, TILEJSON, profile, 'http://localhost:10101',
        {includeBounds: true});
    assert.equal(source.tiles[0], 'http://localhost:10101/api/tilesets/' + VTPK + '/{z}/{x}/{y}.pbf');
    assert.equal(source.scheme, 'tms');
    const view = TileSource.getInitialView(TILEJSON, profile);
    assert.deepEqual(view, {center: [114.138855, 22.35883], zoom: 18});
});

test('tileSize 依据 TileJSON，缺失或非法时回退 512', () => {
    const profile = TileSource.getProfile(VTPK, TILEJSON);
    const build = (data) => TileSource.buildSource(VTPK, data, profile, 'http://localhost:10101', {});
    assert.equal(build(TILEJSON).tileSize, 512);
    assert.equal(build(Object.assign({}, TILEJSON, {tileSize: 256})).tileSize, 256);
    assert.equal(build(Object.assign({}, TILEJSON, {tileSize: null})).tileSize, 512);
    assert.equal(build({format: 'pbf'}).tileSize, 512);
});
