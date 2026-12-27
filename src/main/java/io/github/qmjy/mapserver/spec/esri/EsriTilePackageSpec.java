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
 * Esri 瓦片包（{@code .tpk} / {@code .tpkx} / {@code .vtpk}）的开放规范定义。
 *
 * <p>规范文档：</p>
 * <ul>
 *     <li>{@link #SPEC_URL} —— <a href="https://github.com/Esri/tile-package-spec">Esri/tile-package-spec</a>
 *         （TPKX 包结构、{@code root.json}、{@code iteminfo.json}）；</li>
 *     <li>{@link #ROOT_JSON_URL} ——
 *         <a href="https://github.com/Esri/tile-package-spec/blob/master/docs/root.md">root.json 字段说明</a>；</li>
 *     <li>{@link #ITEMINFO_URL} ——
 *         <a href="https://github.com/Esri/tile-package-spec/blob/master/docs/iteminfo.md">iteminfo.json 字段说明</a>；</li>
 *     <li>{@link #COMPACT_CACHE_V2_URL} ——
 *         <a href="https://github.com/Esri/raster-tiles-compactcache/blob/master/CompactCacheV2.md">Compact Cache V2 bundle 二进制布局</a>。</li>
 * </ul>
 *
 * <p>官方 README 明确说明：{@code .tpk} 用的是 Compact Cache <b>V1</b>，
 * 「The spec for this package type is not available and use of tpkx is recommended」，
 * 因此 V1 的布局常量记录在 {@link CompactCacheV1} 中，依据仓库样例与真实包逐字节校验得出，
 * 文档地址仍指向 {@code Esri/raster-tiles-compactcache}。</p>
 *
 * <p>包本质上是 zip 容器；条目名大小写、前缀目录（如 {@code p12/}）与图层名编码
 * （UTF-8 / GBK / CP437）在不同 ArcGIS 版本中并不固定，所以这里的路径一律定义为
 * <b>后缀</b>，由读取端按忽略大小写的全路径匹配。</p>
 *
 * @see CompactCacheV1
 * @see CompactCacheV2
 * @see EsriVectorTilePackage
 */
public final class EsriTilePackageSpec {

    /** 本类依据的规范文档地址。 */
    public static final String SPEC_URL = "https://github.com/Esri/tile-package-spec";
    public static final String ROOT_JSON_URL = "https://github.com/Esri/tile-package-spec/blob/master/docs/root.md";
    public static final String ITEMINFO_URL = "https://github.com/Esri/tile-package-spec/blob/master/docs/iteminfo.md";
    public static final String COMPACT_CACHE_URL = "https://github.com/Esri/raster-tiles-compactcache";
    public static final String COMPACT_CACHE_V2_URL =
            "https://github.com/Esri/raster-tiles-compactcache/blob/master/CompactCacheV2.md";

    /** 三种包的扩展名。 */
    public static final String EXTENSION_TPK = ".tpk";
    public static final String EXTENSION_TPKX = ".tpkx";
    public static final String EXTENSION_VTPK = ".vtpk";

    /** root.json / conf.xml 中声明的 storageFormat 取值。 */
    public static final String STORAGE_COMPACT_V1 = "esriMapCacheStorageModeCompact";
    public static final String STORAGE_COMPACT_V2 = "esriMapCacheStorageModeCompactV2";
    public static final String STORAGE_COMPACT_V2_SHORT = "compactV2";
    public static final String STORAGE_EXPLODED = "esriMapCacheStorageModeExploded";

    /** 包内元数据文件的路径后缀（大小写不敏感）。 */
    public static final String ROOT_JSON = "root.json";
    public static final String CONF_XML = "conf.xml";
    public static final String CONF_CDI = "conf.cdi";
    public static final String MAPSERVER_JSON = "mapserver.json";

    /** Compact Cache bundle 文件名后缀与层级目录。 */
    public static final String BUNDLE_SUFFIX = ".bundle";
    public static final String BUNDLX_SUFFIX = ".bundlx";
    public static final int PACKET_SIZE = 128;
    /** VTPK root.json 的 tiles 模板，{@code {y}} 是 top-left 原点行号。 */
    public static final String TILES_TEMPLATE = "tile/{z}/{y}/{x}.pbf";

    private EsriTilePackageSpec() {
    }
}
