/*
 * Copyright (c) 2023 QMJY.
 *
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *
 *        https://www.apache.org/licenses/LICENSE-2.0
 *
 *   Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package io.github.qmjy.mapserver.tilepkg;

import io.github.qmjy.mapserver.spec.esri.EsriTilePackageSpec;

/**
 * 瓦片在包内的存储格式。
 *
 * @see <a href="https://github.com/Esri/tile-package-spec">Esri/tile-package-spec</a>
 * @see <a href="https://github.com/Esri/raster-tiles-compactcache/blob/master/CompactCacheV2.md">Compact Cache V2</a>
 * @see io.github.qmjy.mapserver.spec.esri.EsriTilePackageSpec
 * @see io.github.qmjy.mapserver.spec.esri.CompactCacheV1
 * @see io.github.qmjy.mapserver.spec.esri.CompactCacheV2
 */
public enum TilePackageStorage {
    /** tpk：bundle + 独立 bundlx 索引，瓦片数据前有 4 字节长度。 */
    COMPACT_V1,
    /** tpkx / vtpk：bundle 内置 8 字节索引（低 40 位 offset，高 24 位 size）。 */
    COMPACT_V2,
    /** 部分旧 vtpk：p12/tile/L{z}/R{y}/C{x}.pbf 松散文件。 */
    LOOSE,
    UNKNOWN;

    public static TilePackageStorage of(String storageFormat) {
        if (storageFormat == null || storageFormat.isBlank()) {
            return UNKNOWN;
        }
        String normalized = storageFormat.toLowerCase(java.util.Locale.ROOT).replace("_", "").replace("-", "");
        // compactV2（root.json）/ esriMapCacheStorageModeCompactV2（conf.xml）
        if (normalized.contains("compactv2") || normalized.contains("compactcachev2")) {
            return COMPACT_V2;
        }
        if (normalized.contains("compact")) {
            return COMPACT_V1;
        }
        if (normalized.contains("exploded") || normalized.contains("loose")) {
            return LOOSE;
        }
        return UNKNOWN;
    }
}
