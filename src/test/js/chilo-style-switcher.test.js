/*
 * ChiloStyleSwitcher 首屏样式决策的纯逻辑单测。
 * 运行：node --test src/test/js/chilo-style-switcher.test.js
 *
 * 回归背景：Basemap_WGS_20241206.vtpk 的 MapLibre 预览只剩背景色，
 * 原因是上一次选择的 OpenMapTiles 通用样式被 localStorage 记住并在首屏沿用，
 * 而 Esri 包内自有 source-layer 名无法被通用样式匹配。
 */
'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const path = require('node:path');
const Switcher = require(path.resolve(__dirname,
    '../../main/resources/static/assets/chilo-style-switcher.js'));

const ENTRIES = [
    {id: 'blue', schema: 'openmaptiles'},
    {id: 'versatiles', schema: 'shortbread'},
    {id: 'debug', schema: 'any'},
    {id: 'vtpk-native', schema: 'any'}
];

test('Esri vtpk 的 vector_layers 只能被 detectSchema 判为 unknown，需显式标注', () => {
    const data = {
        name: 'Basemap_modified_WGS',
        vector_layers: [
            {id: 'bk100_chn_hydro'},
            {id: '26d_Building_BLD_(OS,TS):1'},
            {id: '30_RoadPoly_5K_US:2'}
        ]
    };
    assert.equal(Switcher.detectSchema(data), 'unknown');
    assert.equal(Switcher.detectSchema({name: 'OpenMapTiles China'}), 'openmaptiles');
    assert.equal(Switcher.detectSchema({name: 'china-shortbread-1.0'}), 'shortbread');
});

test('vtpk 首屏忽略不兼容的历史样式，回到包内原生样式', () => {
    assert.equal(Switcher.resolveInitialStyleId('blue', ENTRIES, 'vtpk-native', 'esri'),
        'vtpk-native');
    assert.equal(Switcher.resolveInitialStyleId('versatiles', ENTRIES, 'vtpk-native', 'esri'),
        'vtpk-native');
    // 兼容项与 any 项仍可沿用
    assert.equal(Switcher.resolveInitialStyleId('vtpk-native', ENTRIES, 'vtpk-native', 'esri'),
        'vtpk-native');
    assert.equal(Switcher.resolveInitialStyleId('debug', ENTRIES, 'vtpk-native', 'esri'),
        'debug');
});

test('OpenMapTiles 数据源仍可记住兼容样式，失效 id 回到默认', () => {
    assert.equal(Switcher.resolveInitialStyleId('blue', ENTRIES, 'blue', 'openmaptiles'), 'blue');
    assert.equal(Switcher.resolveInitialStyleId('versatiles', ENTRIES, 'blue', 'openmaptiles'),
        'blue');
    assert.equal(Switcher.resolveInitialStyleId('not-exist', ENTRIES, 'blue', 'openmaptiles'),
        'blue');
    assert.equal(Switcher.resolveInitialStyleId(null, ENTRIES, 'blue', 'openmaptiles'), 'blue');
    // schema 未知时保留原有「全部兼容」行为
    assert.equal(Switcher.resolveInitialStyleId('blue', ENTRIES, 'vtpk-native', 'unknown'),
        'blue');
});
