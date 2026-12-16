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

import java.util.Arrays;
import java.util.Locale;

/**
 * Esri 瓦片格式名 → TileJSON / 服务 URI 使用的扩展名。
 *
 * <p>root.json 的 {@code tileImageInfo.format}、conf.xml 的 {@code CacheTileFormat}
 * 以及 vtpk 的 {@code tileInfo.format} 使用的都是 Esri 命名。</p>
 */
public final class TilePackageFormats {

    /** PNG 文件签名；前 4 字节是部分 tpkx 包会漏写的部分。 */
    private static final byte[] PNG_SIGNATURE = {
            (byte) 0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a};
    private static final byte[] PNG_SIGNATURE_TAIL = Arrays.copyOfRange(PNG_SIGNATURE, 4, PNG_SIGNATURE.length);

    private TilePackageFormats() {
    }

    /**
     * 对外提供瓦片字节前，修复缺少 4 字节签名头的 PNG。
     *
     * <p>Compact Cache V2 规范（{@code CompactCacheV2.md}「Tile Record」）规定：索引中的
     * offset 指向瓦片首字节，4 字节长度前缀位于 {@code offset - 4}。但 Esri 官方样例
     * {@code Sample TPKX Files/Usa.tpkx} 的 L00 / L01 bundle 里，PNG 瓦片只保留了签名
     * 后 4 字节 {@code 0d 0a 1a 0a}，{@code 89 50 4E 47} 缺失，直接返回浏览器无法解码。</p>
     *
     * <p>只在服务边界做最小补齐：{@link TilePackageReader} 仍严格返回包内原始字节，
     * 保证与 Esri 开放规范的参考解码器逐字节一致；正常 PNG / JPEG / MVT 不受影响。</p>
     *
     * @param data       包内读出的瓦片字节
     * @param tileFormat TileJSON 的 format（png / jpg / pbf ...）
     * @return 可直接对外返回的字节
     */
    public static byte[] normalizeImage(byte[] data, String tileFormat) {
        if (data == null || !"png".equalsIgnoreCase(tileFormat)
                || data.length < PNG_SIGNATURE_TAIL.length) {
            return data;
        }
        for (int i = 0; i < PNG_SIGNATURE_TAIL.length; i++) {
            if (data[i] != PNG_SIGNATURE_TAIL[i]) {
                return data;
            }
        }
        byte[] repaired = new byte[data.length + PNG_SIGNATURE_TAIL.length];
        System.arraycopy(PNG_SIGNATURE, 0, repaired, 0, PNG_SIGNATURE_TAIL.length);
        System.arraycopy(data, 0, repaired, PNG_SIGNATURE_TAIL.length, data.length);
        return repaired;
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
