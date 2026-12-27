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
 *   distributed under the License is distributed on an "AS IS" BASIS,
 *   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *   See the License for the specific language governing permissions and
 *   limitations under the License.
 */

package io.github.qmjy.mapserver.tilepkg;

import io.github.qmjy.mapserver.spec.esri.CompactCacheV2;
import io.github.qmjy.mapserver.spec.esri.EsriTilePackageSpec;

import java.math.BigInteger;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 解析 tile package 内部的层级 / 行列目录名。
 *
 * <p>Esri Compact Cache 的 bundle 名形如 {@code L12/R0680C0c80.bundle}：
 * {@code R} 后面是十六进制<b>行号</b>（原点在左上角，等价 XYZ 的 y），
 * {@code C} 后面是十六进制<b>列号</b>（XYZ 的 x）。规范特意要求十六进制数字用小写、
 * 分隔符用大写 {@code C}，就是为了区分二者——但 {@code c} 本身也是合法十六进制数字，
 * 因此不能用大小写不敏感的正则直接按 {@code C} 切分。</p>
 *
 * <p>这里按「分隔符优先取大写 C／两侧都必须是 PacketSize 的整数倍」来定位分隔符，
 * 并用行、列均为 128 的倍数这一规范约束排除歧义。</p>
 *
 * @see <a href="https://github.com/Esri/tile-package-spec">Esri/tile-package-spec</a>
 * @see <a href="https://github.com/Esri/raster-tiles-compactcache/blob/master/CompactCacheV2.md">Compact Cache V2</a>
 */
public final class TilePackageNames {

    /** bundle/bundlx 文件名解析结果。row/column 均为包内绝对瓦片坐标（top-left 原点）。 */
    public record Bundle(int level, int row, int col, boolean indexFile) {
    }

    /** 松散式瓦片 {@code L{z}/R{y}/C{x}.pbf}。 */
    public record Loose(int level, int row, int col) {
    }

    private static final Pattern LEVEL_FOLDER = Pattern.compile("(?:^|/)L(\\d{1,3})/");
    private static final Pattern HEX = Pattern.compile("[0-9a-fA-F]+");
    private static final Pattern LOOSE = Pattern.compile(
            "(?:^|/)L(\\d{1,3})/R([0-9a-fA-F]+)/C([0-9a-fA-F]+)\\.([A-Za-z0-9]+)$");

    private TilePackageNames() {
    }

    /** 解析 bundle/bundlx 路径；无法识别时返回 {@code null}。 */
    public static Bundle bundle(String path) {
        return bundle(path, EsriTilePackageSpec.PACKET_SIZE);
    }

    public static Bundle bundle(String path, int packetSize) {
        String normalized = path == null ? "" : path.replace('\\', '/');
        int slash = normalized.lastIndexOf('/');
        String file = slash < 0 ? normalized : normalized.substring(slash + 1);
        if (file.isEmpty() || (file.charAt(0) != 'R' && file.charAt(0) != 'r')) {
            return null;
        }
        int dot = file.lastIndexOf('.');
        if (dot < 0) {
            return null;
        }
        String ext = file.substring(dot + 1).toLowerCase(Locale.ROOT);
        if (!ext.equals(EsriTilePackageSpec.BUNDLE_SUFFIX.substring(1))
                && !ext.equals(EsriTilePackageSpec.BUNDLX_SUFFIX.substring(1))) {
            return null;
        }
        String body = file.substring(1, dot);

        int level = lastLevel(normalized);
        if (level < 0) {
            return null;
        }

        int multiple = packetSize > 0 ? packetSize : CompactCacheV2.PACKET_SIZE;
        int[] coordinates = splitRowColumn(body, multiple);
        if (coordinates == null) {
            return null;
        }
        return new Bundle(level, coordinates[0], coordinates[1],
                ext.equals(EsriTilePackageSpec.BUNDLX_SUFFIX.substring(1)));
    }

    /** 解析松散瓦片路径；无法识别时返回 {@code null}。 */
    public static Loose loose(String path) {
        if (path == null) {
            return null;
        }
        Matcher matcher = LOOSE.matcher(path.replace('\\', '/'));
        if (!matcher.find()) {
            return null;
        }
        int level = parseInt(matcher.group(1));
        int row = parseHex(matcher.group(2));
        int col = parseHex(matcher.group(3));
        if (level < 0 || row < 0 || col < 0) {
            return null;
        }
        return new Loose(level, row, col);
    }

    /** bundle 索引的键：层级 + 起始行 + 起始列。 */
    public static String key(int level, int row, int col) {
        return level + "/" + row + "/" + col;
    }

    private static int lastLevel(String path) {
        int level = -1;
        Matcher matcher = LEVEL_FOLDER.matcher(path);
        while (matcher.find()) {
            level = Integer.parseInt(matcher.group(1));
        }
        return level;
    }

    /**
     * 在 {@code <row>C<col>} 中定位真正的分隔符。大写 {@code C} 优先；
     * 每个候选切分都要求两侧是合法十六进制且是 PacketSize 的整数倍。
     */
    private static int[] splitRowColumn(String body, int multiple) {
        int[] loose = null;
        for (char separator : new char[]{'C', 'c'}) {
            for (int i = 1; i < body.length() - 1; i++) {
                if (body.charAt(i) != separator) {
                    continue;
                }
                String rowHex = body.substring(0, i);
                String colHex = body.substring(i + 1);
                if (!HEX.matcher(rowHex).matches() || !HEX.matcher(colHex).matches()) {
                    continue;
                }
                int[] parsed = parseBoth(rowHex, colHex);
                if (parsed == null) {
                    continue;
                }
                if (parsed[0] % multiple == 0 && parsed[1] % multiple == 0) {
                    return parsed;
                }
                if (loose == null) {
                    loose = parsed;
                }
            }
        }
        // 非规范命名（行/列不是 PacketSize 倍数）仍按第一个大写 C 兜底，避免整批 bundle 丢失。
        return loose;
    }

    private static int[] parseBoth(String rowHex, String colHex) {
        BigInteger row = new BigInteger(rowHex, 16);
        BigInteger col = new BigInteger(colHex, 16);
        if (row.compareTo(BigInteger.valueOf(Integer.MAX_VALUE)) > 0
                || col.compareTo(BigInteger.valueOf(Integer.MAX_VALUE)) > 0) {
            return null;
        }
        return new int[]{row.intValue(), col.intValue()};
    }

    private static int parseInt(String value) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static int parseHex(String value) {
        try {
            return new BigInteger(value, 16).intValueExact();
        } catch (NumberFormatException | ArithmeticException e) {
            return -1;
        }
    }
}
