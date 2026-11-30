/*
 * Chilo 地图工具条
 * ---------------------------------------------------------------------------
 * 从 templates/tools.html（地图工具箱）抽取出来的地图级工具，供
 * maplibre-vector.html / maplibre-raster.html 两个预览页共用同一份实现。
 *
 * 提供的工具：
 *  1. 中心点坐标实时显示，点击可复制（clipboard API，http 环境自动回退）
 *  2. 瓦片网格开关（map.showTileBoundaries）
 *  3. 地理定位（MapLibre 原生 GeolocateControl）
 *  4. 要素属性检查（点击地图弹出行要素，queryRenderedFeatures 实现）
 *
 * 与 tools.html 的两点差异（有意规避冲突，见各页面注释）：
 *  - 不搬 MapLibreStyleSwitcherControl：它加载外部在线样式会 setStyle 覆盖
 *    本地瓦片源，矢量预览页已有 ChiloStyleSwitcher 负责本地样式切换。
 *  - 不搬 MaplibreInspect 控件：它进入检查模式时同样 setStyle，会与样式切换器
 *    互相覆盖；这里改为不改动 style 的属性查询，功能等价且更安全。
 *
 * 依赖：MapLibre GL JS >= 5（与两个预览页同版本）。
 * 用法：var handle = ChiloMapTools.mount(map); handle.destroy();
 */
(function (global, factory) {
    'use strict';
    var api = factory();
    if (typeof module === 'object' && module.exports) {
        module.exports = api;
    }
    global.ChiloMapTools = api;
})(typeof globalThis !== 'undefined' ? globalThis : this, function () {
    'use strict';

    // factory 与外层 IIFE 不共享作用域，这里单独取一次宿主全局对象
    var host = typeof globalThis !== 'undefined' ? globalThis : window;

    var ICON_GRID = '<svg viewBox="0 0 20 20" aria-hidden="true">' +
        '<path d="M2 2h16v16H2z" fill="none" stroke="currentColor" stroke-width="1.5"/>' +
        '<path d="M2 7.3h16M2 12.7h16M7.3 2v16M12.7 2v16" fill="none" stroke="currentColor" stroke-width="1.2"/>' +
        '</svg>';
    var ICON_INSPECT = '<svg viewBox="0 0 20 20" aria-hidden="true">' +
        '<circle cx="8.5" cy="8.5" r="5.5" fill="none" stroke="currentColor" stroke-width="1.5"/>' +
        '<path d="M12.8 12.8L18 18M6 8.5h5M8.5 6v5" fill="none" stroke="currentColor" stroke-width="1.5" stroke-linecap="round"/>' +
        '</svg>';

    function escapeHtml(value) {
        return String(value).replace(/[&<>"']/g, function (ch) {
            return {'&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;'}[ch];
        });
    }

    function legacyCopy(text) {
        return new Promise(function (resolve, reject) {
            var textarea = document.createElement('textarea');
            textarea.value = text;
            textarea.setAttribute('readonly', '');
            textarea.style.position = 'fixed';
            textarea.style.opacity = '0';
            document.body.appendChild(textarea);
            textarea.select();
            var ok = false;
            try {
                ok = document.execCommand('copy');
            } catch (error) {
                ok = false;
            }
            document.body.removeChild(textarea);
            ok ? resolve() : reject(new Error('copy failed'));
        });
    }

    function copyToClipboard(text) {
        // 内网 http 部署时 navigator.clipboard 不可用；https / localhost 下也可能因
        // 浏览器权限被拒而 reject，两种情况都回退到 execCommand
        if (navigator.clipboard && window.isSecureContext) {
            return navigator.clipboard.writeText(text).catch(function () {
                return legacyCopy(text);
            });
        }
        return legacyCopy(text);
    }

    function renderFeaturePopup(features) {
        var blocks = features.slice(0, 8).map(function (feature) {
            var layer = feature.layer || {};
            var title = escapeHtml(layer['source-layer'] || layer.id || 'feature');
            var properties = feature.properties || {};
            var rows = Object.keys(properties).slice(0, 12).map(function (key) {
                var value = properties[key];
                if (value !== null && typeof value === 'object') {
                    value = JSON.stringify(value);
                }
                return '<div class="chilo-inspect-row"><span>' + escapeHtml(key) +
                    '</span><span>' + escapeHtml(value) + '</span></div>';
            }).join('');
            return '<div class="chilo-inspect-feature"><div class="chilo-inspect-title">' + title +
                '<small>' + escapeHtml(layer.type || '') + ' · ' + escapeHtml(layer.id || '') +
                '</small></div>' + (rows || '<div class="chilo-inspect-empty">无属性</div>') + '</div>';
        }).join('');
        return '<div class="chilo-inspect-popup">' + blocks + '</div>';
    }

    /**
     * 创建一个 MapLibre IControl（bottom-left 工具条）。
     * 返回对象同时带 dispose()，用于 map.remove() 之前释放 popup / 事件。
     */
    function createToolbar(map, options) {
        var container = document.createElement('div');
        container.className = 'maplibregl-ctrl chilo-map-tools';

        var coordButton = document.createElement('button');
        coordButton.type = 'button';
        coordButton.className = 'chilo-tools-coord';
        coordButton.title = '点击复制中心点坐标';
        coordButton.setAttribute('aria-label', '中心点坐标，点击复制');
        container.appendChild(coordButton);

        var gridButton = document.createElement('button');
        gridButton.type = 'button';
        gridButton.className = 'chilo-tools-btn';
        gridButton.title = '显示/隐藏瓦片网格';
        gridButton.setAttribute('aria-label', '瓦片网格');
        gridButton.setAttribute('aria-pressed', 'false');
        gridButton.innerHTML = ICON_GRID;
        container.appendChild(gridButton);

        var inspectButton = null;
        if (options.inspect) {
            inspectButton = document.createElement('button');
            inspectButton.type = 'button';
            inspectButton.className = 'chilo-tools-btn';
            inspectButton.title = '要素属性检查（点击地图查看属性）';
            inspectButton.setAttribute('aria-label', '要素属性检查');
            inspectButton.setAttribute('aria-pressed', 'false');
            inspectButton.innerHTML = ICON_INSPECT;
            container.appendChild(inspectButton);
        }

        var coordText = '';
        var hintTimer = null;
        var inspecting = false;
        var gridOn = false;
        var popup = null;

        function showCoord() {
            var center = map.getCenter();
            coordText = center.lng + ',' + center.lat;
            coordButton.textContent = center.lng.toFixed(4) + ', ' + center.lat.toFixed(4);
        }

        function flashHint(text) {
            clearTimeout(hintTimer);
            coordButton.textContent = text;
            coordButton.classList.add('chilo-tools-copied');
            hintTimer = setTimeout(function () {
                coordButton.classList.remove('chilo-tools-copied');
                showCoord();
            }, 1200);
        }

        function onCopyClick() {
            copyToClipboard(coordText).then(function () {
                flashHint('已复制');
            }).catch(function (error) {
                console.warn('坐标复制失败:', error);
                flashHint('复制失败');
            });
        }

        function onGridClick() {
            gridOn = !gridOn;
            map.showTileBoundaries = gridOn;
            map.triggerRepaint();
            gridButton.classList.toggle('is-active', gridOn);
            gridButton.setAttribute('aria-pressed', String(gridOn));
        }

        function onInspectToggle() {
            inspecting = !inspecting;
            inspectButton.classList.toggle('is-active', inspecting);
            inspectButton.setAttribute('aria-pressed', String(inspecting));
            map.getCanvas().style.cursor = inspecting ? 'crosshair' : '';
            if (!inspecting && popup) {
                popup.remove();
            }
        }

        function onMapClick(event) {
            if (!inspecting) {
                return;
            }
            var features = (map.queryRenderedFeatures(event.point) || []).filter(function (feature) {
                return feature.layer && feature.layer.type !== 'background';
            });
            if (!popup) {
                popup = new host.maplibregl.Popup({closeButton: true, closeOnClick: true, maxWidth: '320px'});
            }
            if (!features.length) {
                popup.remove();
                return;
            }
            popup.setLngLat(event.lngLat).setHTML(renderFeaturePopup(features)).addTo(map);
        }

        coordButton.addEventListener('click', onCopyClick);
        gridButton.addEventListener('click', onGridClick);
        if (inspectButton) {
            inspectButton.addEventListener('click', onInspectToggle);
        }

        return {
            onAdd: function () {
                showCoord();
                map.on('move', showCoord);
                map.on('click', onMapClick);
                return container;
            },
            onRemove: function () {
                map.off('move', showCoord);
                map.off('click', onMapClick);
                if (container.parentNode) {
                    container.parentNode.removeChild(container);
                }
            },
            dispose: function () {
                clearTimeout(hintTimer);
                if (popup) {
                    popup.remove();
                    popup = null;
                }
                map.getCanvas().style.cursor = '';
                map.showTileBoundaries = false;
            }
        };
    }

    /**
     * 挂载工具条，返回带 destroy() 的句柄。
     * raster 页 TMS/XYZ 切换会 map.remove() 重建地图，必须先 destroy() 再 remove()。
     *
     * @param {Object} map MapLibre Map 实例
     * @param {Object} [options] {inspect:boolean, geolocate:boolean, position:string}
     */
    function mount(map, options) {
        var opts = Object.assign({
            inspect: true,
            geolocate: true,
            position: 'bottom-left'
        }, options || {});

        var toolbar = createToolbar(map, opts);
        map.addControl(toolbar, opts.position);

        var geolocate = null;
        if (opts.geolocate && host.maplibregl && host.maplibregl.GeolocateControl) {
            geolocate = new host.maplibregl.GeolocateControl({
                positionOptions: {enableHighAccuracy: true},
                trackUserLocation: true,
                showUserHeading: true
            });
            map.addControl(geolocate, 'top-right');
        }

        var destroyed = false;
        return {
            destroy: function () {
                if (destroyed) {
                    return;
                }
                destroyed = true;
                try {
                    toolbar.dispose();
                    if (geolocate) {
                        map.removeControl(geolocate);
                    }
                    map.removeControl(toolbar);
                } catch (error) {
                    console.warn('地图工具条卸载异常:', error);
                }
            }
        };
    }

    return {mount: mount};
});
