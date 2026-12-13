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

import java.util.Locale;

/**
 * Esri 瓦片格式名 → TileJSON / 服务 URI 使用的扩展名。
 *
 * <p>root.json 的 {@code tileImageInfo.format}、conf.xml 的 {@code CacheTileFormat}
 * 以及 vtpk 的 {@code tileInfo.format} 使用的都是 Esri 命名。</p>
 */
public final class TilePackageFormats {

    private TilePackageFormats() {
    }

    public static String toTileJsonFormat(String esriFormat) {
        if (esriFormat == null || esriFormat.isBlank()) {
            return "unknown";
        }
        return switch (esriFormat.trim().toUpperCase(Locale.ROOT)) {
            case "PNG", "PNG8", "PNG24", "PNG32" -> "png";
            case "JPG", "JPEG" -> "jpg";
            // 影像底图常常部分区域 JPEG、部分区域 PNG，对外统一按 jpg 提供
            case "MIXED" -> "jpg";
            // LERC 是浮点栅格压缩编码，切片以 tif 提供
            case "LERC" -> "tif";
            case "PBF", "VTPBF", "MVT", "VECTORTILE" -> esriFormat.trim().toLowerCase(Locale.ROOT);
            default -> esriFormat.trim().toLowerCase(Locale.ROOT);
        };
    }

    /** 扩展名是否为矢量瓦片（MVT/PBF）。 */
    public static boolean isVector(String tileJsonFormat) {
        if (tileJsonFormat == null) {
            return false;
        }
        String value = tileJsonFormat.toLowerCase(Locale.ROOT);
        return value.equals("pbf") || value.equals("mvt");
    }
}
