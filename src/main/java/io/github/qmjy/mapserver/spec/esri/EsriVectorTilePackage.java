/*
 * Copyright (c) 2023 QMJY.
 *
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *
 *        https://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package io.github.qmjy.mapserver.spec.esri;

/**
 * Esri {@code .vtpk}（Vector Tile Package / indexedVector）的包内资源定义。
 *
 * <p>规范：<a href="https://github.com/Esri/tile-package-spec">Esri/tile-package-spec</a>
 * （{@link #SPEC_URL}）与 ArcGIS Vector Tile Service 的 {@code p12} 目录约定。
 * vtpk 的 {@code resources/styles/root.json} 本身是一份
 * <a href="https://maplibre.org/maplibre-style-spec/">MapLibre Style Spec v8</a> 文档，
 * 通过相对路径引用同包内的字体、雪碧图与服务根，因此只要把这些地址改写成
 * 绝对 HTTP 地址，就可以用标准 MapLibre / OpenLayers 客户端渲染整个包。</p>
 *
 * <p>典型结构（前缀目录名不固定，故一律用后缀匹配）：</p>
 * <pre>
 *   p12/root.json                       服务根：tiles / tileInfo / resourceInfo
 *   p12/tile/L{z}/R{row}C{col}.bundle    Compact Cache V2 瓦片（gzip MVT）
 *   p12/resources/styles/root.json      MapLibre Style v8
 *   p12/resources/fonts/{stack}/{range}.pbf 字形（glyphs）
 *   p12/resources/sprites/sprite[ @2x].{json,png}
 *   p12/resources/info/root.json        资源清单
 *   p12/tilemap/root.json                瓦片存在性索引
 *   esriinfo/thumbnail/thumbnail.png
 * </pre>
 */
public final class EsriVectorTilePackage {

    /** 本类依据的规范文档地址。 */
    public static final String SPEC_URL = "https://github.com/Esri/tile-package-spec";
    public static final String STYLE_SPEC_URL = "https://maplibre.org/maplibre-style-spec/";

    /** Style v8 里的相对资源地址（由 ArcGIS Pro 写出）。 */
    public static final String STYLE_GLYPHS = "../fonts/{fontstack}/{range}.pbf";
    public static final String STYLE_SPRITE = "../sprites/sprite";
    public static final String STYLE_SOURCE_URL = "../../";

    /** 包内资源路径后缀，匹配时忽略大小写。 */
    public static final String STYLE_ROOT = "resources/styles/root.json";
    public static final String FONTS_DIR = "resources/fonts/";
    public static final String SPRITES_DIR = "resources/sprites/";
    public static final String INFO_ROOT = "resources/info/root.json";
    public static final String TILEMAP_ROOT = "tilemap/root.json";
    public static final String SERVICE_ROOT = "root.json";
    public static final String METADATA = "metadata.json";
    public static final String THUMBNAIL = "esriinfo/thumbnail/thumbnail.png";
    public static final String ITEM_PKINFO = "esriinfo/item.pkinfo";

    /** 对外开放的包内资源种类。 */
    public enum Resource {
        TILEJSON("tilejson", "application/json"),
        STYLE("style.json", "application/json"),
        FONTS("fonts", "application/json"),
        SPRITES("sprites", "application/json"),
        ROOT("root.json", "application/json"),
        INFO("info/root.json", "application/json"),
        TILEMAP("tilemap/root.json", "application/json"),
        THUMBNAIL("thumbnail.png", "image/png"),
        RESOURCES("resources", "application/json");

        private final String path;
        private final String mediaType;

        Resource(String path, String mediaType) {
            this.path = path;
            this.mediaType = mediaType;
        }

        public String path() {
            return path;
        }

        public String mediaType() {
            return mediaType;
        }
    }

    private EsriVectorTilePackage() {
    }

    /** 从包内全路径中取出字体栈名：{@code .../resources/fonts/Arial Bold/0-255.pbf} → {@code Arial Bold}。 */
    public static String fontStackOf(String entryName) {
        String normalized = entryName.replace('\\', '/');
        int at = normalized.toLowerCase(java.util.Locale.ROOT).indexOf(FONTS_DIR);
        if (at < 0) {
            return null;
        }
        String rest = normalized.substring(at + FONTS_DIR.length());
        int slash = rest.indexOf('/');
        return slash < 0 ? null : rest.substring(0, slash);
    }

    /** 从包内全路径中取出雪碧图基名（不含扩展名），如 {@code sprite@2x}。 */
    public static String spriteNameOf(String entryName) {
        String normalized = entryName.replace('\\', '/');
        int at = normalized.toLowerCase(java.util.Locale.ROOT).indexOf(SPRITES_DIR);
        if (at < 0) {
            return null;
        }
        String file = normalized.substring(at + SPRITES_DIR.length());
        if (file.contains("/")) {
            return null;
        }
        int dot = file.lastIndexOf('.');
        return dot < 0 ? file : file.substring(0, dot);
    }
}
