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

import io.github.qmjy.mapserver.support.TestDataPath;
import org.junit.jupiter.api.Assumptions;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;

/**
 * 独立测试夹具：不依赖被测代码，直接按 Esri/tile-package-spec 与
 * Esri/raster-tiles-compactcache 开放规范解码 tpk / tpkx / vtpk，
 * 用来给集成测试提供「标准答案」（元数据、瓦片坐标与瓦片字节）。
 *
 * <p>两个容易踩坑、且必须与生产实现互相独立的规范细节：</p>
 * <ul>
 *     <li>Compact Cache <b>V2</b> 的 bundle 索引是 row-major（{@code 128*row+column}）；
 *         <b>V1</b> 的 bundlx 索引是 column-major（{@code 128*column+row}）。</li>
 *     <li>bundle 文件名 {@code R<row>C<col>} 中 row/col 都是十六进制，分隔符固定为大写
 *         {@code C}，而 {@code c} 本身也是合法的十六进制数字（如
 *         {@code R0680C0c80.bundle}），不能简单用大小写不敏感的正则切分。</li>
 * </ul>
 *
 * <p>数据集目录由全局参数 {@code CHILO_DATA_PATH} 指定（默认取 {@code <CHILO_DATA_PATH>/tilesets}，
 * 也可用 {@code -Dchilo.tilesets.dir=...} 覆盖），详见
 * {@link io.github.qmjy.mapserver.support.TestDataPath}；目录不存在时相关用例自动 skip，
 * 保证 CI 环境也能通过。仓库中不含任何本机绝对路径。</p>
 */
public final class TilePackageTestSupport {

    /** 真实瓦片数据集目录，仅由 CHILO_DATA_PATH / 测试配置解析得到。 */
    public static final Path DATA_DIR = TestDataPath.tilesets();

    /** reference decoder 允许读入内存的单个 bundle 上限，避免把 500MB 的包读进内存。 */
    private static final long MAX_BUNDLE_BYTES = 32L * 1024 * 1024;

    private static final Pattern LEVEL_FOLDER = Pattern.compile("/L(\\d{1,3})/");
    private static final Pattern HEX = Pattern.compile("[0-9a-fA-F]+");

    private TilePackageTestSupport() {
    }

    public static void assumeData() {
        Assumptions.assumeTrue(TestDataPath.isConfigured() && Files.isDirectory(DATA_DIR),
                "未配置 CHILO_DATA_PATH 或瓦片数据集不存在，跳过集成用例：" + TestDataPath.describe());
    }

    public static File file(String name) {
        return DATA_DIR.resolve(name).toFile();
    }

    public static void assumeFile(String name) {
        assumeData();
        Assumptions.assumeTrue(file(name).isFile(), "缺少测试数据文件：" + name);
    }

    /**
     * 期望的元数据。bounds 由 Web Mercator 米制范围按球面墨卡托公式独立换算得到；
     * minZoom/maxZoom 是包内<b>真正存在瓦片</b>的层级，而不是 conf.xml 声明的 LOD 列表
     * （ArcGIS 常常声明 23 个 LOD，但只切了其中一部分）。
     */
    public record Spec(String fileName, String format, int minZoom, int maxZoom, double[] bounds) {
        @Override
        public String toString() {
            return fileName;
        }
    }

    public static List<Spec> rasterPackages() {
        return List.of(
                new Spec("sample_v1.tpk", "jpg", 1, 2, new double[]{-180, -85.0511, 180, 85.0511}),
                new Spec("sample_v2.tpkx", "jpg", 0, 2, new double[]{-180, -85.0511, 180, 85.0511}),
                new Spec("Topographic.tpk", "jpg", 0, 6, new double[]{-180, -85, 180, 85}),
                new Spec("usa_topo_maps_tpk_93140f04e24a44bb81daa327049f8dfb.tpk", "jpg", 0, 14,
                        new double[]{-112.1528, 45.5465, -111.7238, 45.7786}),
                new Spec("HKBASEMAP3857.tpk", "png", 0, 20, new double[]{113.7418, 22.0493, 114.5632, 22.6225}),
                new Spec("玉林市.tpk", "jpg", 0, 18, new double[]{108.9429, 22.1074, 111.5088, 23.2367}),
                new Spec("JStpk15.tpk", "jpg", 0, 15, new double[]{115.7342, 30.6893, 122.9834, 35.2824}),
                new Spec("Cote28city.tpk", "png", 5, 19, new double[]{-18.2122, -2.4378, 7.1442, 16.9732})
        );
    }

    public static List<Spec> vectorPackages() {
        return List.of(
                new Spec("ChineseLabel_WGS_20241206.vtpk", "pbf", 8, 20,
                        new double[]{113.8302, 22.1532, 114.4475, 22.5645}),
                new Spec("EnglishLabel_WGS_20241206.vtpk", "pbf", 8, 19,
                        new double[]{113.8302, 22.1532, 114.4475, 22.5644}),
                new Spec("Basemap_WGS_20241206.vtpk", "pbf", 0, 16,
                        new double[]{113.2455, 21.6687, 114.9676, 23.0422})
        );
    }

    /** 参考解码器找到的一个瓦片。raw 是包内原始字节（可能是 gzip），content 是对外应返回的字节。 */
    public record TileRef(int z, int x, int y, byte[] raw, byte[] content, boolean gzip) {
    }

    /** bundle/bundlx 文件名解析结果：层级、起始行(row=XYZ y)、起始列(column=XYZ x)、是否为索引文件。 */
    private record BundleName(int level, int row, int col, boolean indexFile) {
    }

    /**
     * 按开放规范从包中找若干真实存在的瓦片（尽量取不同层级），供逐字节比对。
     *
     * @param pkg       数据包文件
     * @param maxLevels 最多取几个不同层级
     */
    public static List<TileRef> findTiles(File pkg, int maxLevels) throws IOException {
        ZipFile zip = openZip(pkg);
        try {
            List<ZipEntry> bundles = bundleEntries(zip);
            Map<String, ZipEntry> byName = lowerNames(zip);
            List<TileRef> found = new ArrayList<>();
            Set<Integer> levels = new HashSet<>();
            for (ZipEntry bundle : bundles) {
                TileRef ref = decodeFirstTile(zip, byName, bundle, -1);
                if (ref != null && levels.add(ref.z())) {
                    found.add(ref);
                    if (found.size() >= maxLevels) {
                        break;
                    }
                }
            }
            return found;
        } finally {
            zip.close();
        }
    }

    /** 只从指定层级取瓦片，用于校验那些「文件名里带 c」的 bundle 是否真的可读。 */
    public static List<TileRef> findTilesAtLevel(File pkg, int level, int limit) throws IOException {
        ZipFile zip = openZip(pkg);
        try {
            Map<String, ZipEntry> byName = lowerNames(zip);
            List<TileRef> found = new ArrayList<>();
            for (ZipEntry bundle : bundleEntries(zip)) {
                BundleName name = parseBundleName(bundle.getName());
                if (name == null || name.level() != level || name.indexFile()) {
                    continue;
                }
                TileRef ref = decodeFirstTile(zip, byName, bundle, level);
                if (ref != null) {
                    found.add(ref);
                    if (found.size() >= limit) {
                        break;
                    }
                }
            }
            return found;
        } finally {
            zip.close();
        }
    }

    public static TileRef firstTile(File pkg) throws IOException {
        List<TileRef> tiles = findTiles(pkg, 1);
        return tiles.isEmpty() ? null : tiles.getFirst();
    }

    private static Map<String, ZipEntry> lowerNames(ZipFile zip) {
        Map<String, ZipEntry> byName = new HashMap<>();
        Enumeration<? extends ZipEntry> entries = zip.entries();
        while (entries.hasMoreElements()) {
            ZipEntry entry = entries.nextElement();
            if (!entry.isDirectory()) {
                byName.put(entry.getName().toLowerCase(Locale.ROOT), entry);
            }
        }
        return byName;
    }

    private static List<ZipEntry> bundleEntries(ZipFile zip) {
        List<ZipEntry> bundles = new ArrayList<>();
        Enumeration<? extends ZipEntry> entries = zip.entries();
        while (entries.hasMoreElements()) {
            ZipEntry entry = entries.nextElement();
            if (!entry.isDirectory() && entry.getName().toLowerCase(Locale.ROOT).endsWith(".bundle")) {
                bundles.add(entry);
            }
        }
        bundles.sort(Comparator.comparingLong(ZipEntry::getSize));
        return bundles;
    }

    private static TileRef decodeFirstTile(ZipFile zip, Map<String, ZipEntry> byName,
                                           ZipEntry bundle, int requiredLevel) throws IOException {
        if (bundle.getSize() <= 0 || bundle.getSize() > MAX_BUNDLE_BYTES) {
            return null;
        }
        BundleName name = parseBundleName(bundle.getName());
        if (name == null || name.indexFile() || (requiredLevel >= 0 && name.level() != requiredLevel)) {
            return null;
        }
        String bundleName = bundle.getName();
        ZipEntry bundlx = byName.get(
                (bundleName.substring(0, bundleName.length() - ".bundle".length()) + ".bundlx")
                        .toLowerCase(Locale.ROOT));
        byte[] bundleBytes = readAll(zip, bundle);
        return bundlx == null
                ? firstV2Tile(name.level(), name.row(), name.col(), bundleBytes)
                : firstV1Tile(name.level(), name.row(), name.col(), bundleBytes, readAll(zip, bundlx));
    }

    /**
     * 解析 {@code .../L12/R0680C0c80.bundle}。分隔符按规范是大写 {@code C}；
     * 候选位置还必须是 128 的倍数（bundle 起始行列是 PacketSize 的整数倍），
     * 以此排除把十六进制数字 c 误当分隔符。
     */
    static BundleName parseBundleName(String path) {
        String normalized = path.replace('\\', '/');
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
        if (!ext.equals("bundle") && !ext.equals("bundlx")) {
            return null;
        }
        String body = file.substring(1, dot);

        int level = -1;
        Matcher levelMatcher = LEVEL_FOLDER.matcher(normalized);
        while (levelMatcher.find()) {
            level = Integer.parseInt(levelMatcher.group(1));
        }
        if (level < 0) {
            return null;
        }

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
                long row = new java.math.BigInteger(rowHex, 16).longValue();
                long col = new java.math.BigInteger(colHex, 16).longValue();
                if ((row & 127L) != 0 || (col & 127L) != 0
                        || row > Integer.MAX_VALUE || col > Integer.MAX_VALUE) {
                    continue;
                }
                return new BundleName(level, (int) row, (int) col, ext.equals("bundlx"));
            }
        }
        return null;
    }

    /** Compact Cache V2：64 字节头 + 16384 个 8 字节索引（row-major）；低 40 位 offset，高 24 位 size。 */
    private static TileRef firstV2Tile(int level, int baseRow, int baseCol, byte[] bundle) {
        if (bundle.length < 64 + 8 * 16384) {
            return null;
        }
        for (int i = 0; i < 16384; i++) {
            long idx = readLe64(bundle, 64 + i * 8);
            long size = idx >>> 40;
            long offset = idx & 0xFF_FFFF_FFFFL;
            if (size <= 0 || offset < 64 + 8 * 16384 || offset + size > bundle.length) {
                continue;
            }
            byte[] raw = Arrays.copyOfRange(bundle, (int) offset, (int) (offset + size));
            return makeRef(level, baseCol + i % 128, baseRow + i / 128, raw);
        }
        return null;
    }

    /**
     * Compact Cache V1：bundlx 16 字节头 + 16384 个 5 字节 offset（<b>column-major</b>）；
     * bundle 中每块数据前有 4 字节长度。
     */
    private static TileRef firstV1Tile(int level, int baseRow, int baseCol, byte[] bundle, byte[] bundlx) {
        for (int i = 0; i < 16384; i++) {
            int at = 16 + i * 5;
            if (at + 5 > bundlx.length) {
                break;
            }
            long offset = 0;
            for (int b = 4; b >= 0; b--) {
                offset = (offset << 8) | (bundlx[at + b] & 0xFFL);
            }
            if (offset <= 0 || offset + 4 > bundle.length) {
                continue;
            }
            long size = readLe32(bundle, (int) offset);
            if (size <= 0 || offset + 4 + size > bundle.length) {
                continue;
            }
            byte[] raw = Arrays.copyOfRange(bundle, (int) (offset + 4), (int) (offset + 4 + size));
            return makeRef(level, baseCol + i / 128, baseRow + i % 128, raw);
        }
        return null;
    }

    private static TileRef makeRef(int z, int x, int y, byte[] raw) {
        boolean gzip = isGzip(raw);
        return new TileRef(z, x, y, raw, gzip ? gunzip(raw) : raw, gzip);
    }

    public static boolean isGzip(byte[] data) {
        return data != null && data.length >= 2
                && (data[0] & 0xFF) == 0x1f && (data[1] & 0xFF) == 0x8b;
    }

    public static byte[] gunzip(byte[] data) {
        try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(data));
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            in.transferTo(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    public static boolean isPng(byte[] data) {
        return data != null && data.length >= 8
                && (data[0] & 0xFF) == 0x89 && data[1] == 'P' && data[2] == 'N' && data[3] == 'G';
    }

    public static boolean isJpeg(byte[] data) {
        return data != null && data.length >= 4
                && (data[0] & 0xFF) == 0xff && (data[1] & 0xFF) == 0xd8;
    }

    /** 是否为可被 mapbox-vector-tile 解析的 MVT（首字节为 protobuf field 3 / wire type 2）。 */
    public static boolean looksLikeMvt(byte[] data) {
        return data != null && data.length > 0 && (data[0] & 0xFF) == 0x1a;
    }

    private static long readLe64(byte[] data, int at) {
        long value = 0;
        for (int i = 7; i >= 0; i--) {
            value = (value << 8) | (data[at + i] & 0xFFL);
        }
        return value;
    }

    private static long readLe32(byte[] data, int at) {
        return (data[at] & 0xFFL) | ((data[at + 1] & 0xFFL) << 8)
                | ((data[at + 2] & 0xFFL) << 16) | ((data[at + 3] & 0xFFL) << 24);
    }

    private static byte[] readAll(ZipFile zip, ZipEntry entry) throws IOException {
        try (InputStream in = zip.getInputStream(entry)) {
            return in.readAllBytes();
        }
    }

    /**
     * 部分国产 tpk 的 zip 条目名是 GBK / CP437 编码，Java 默认 UTF-8 解码会抛异常；
     * 逐个尝试常见编码，确保测试参考解码器能读到这些包。
     */
    private static ZipFile openZip(File file) throws IOException {
        List<Charset> candidates = List.of(
                StandardCharsets.UTF_8,
                Charset.forName("GBK"),
                Charset.forName("IBM437"));
        IOException last = null;
        for (Charset charset : candidates) {
            ZipFile zip = null;
            try {
                zip = new ZipFile(file, charset);
                Enumeration<? extends ZipEntry> entries = zip.entries();
                while (entries.hasMoreElements()) {
                    entries.nextElement();
                }
                return zip;
            } catch (IllegalArgumentException | ZipException e) {
                if (zip != null) {
                    zip.close();
                }
                last = new IOException("zip entry name cannot be decoded with " + charset, e);
            }
        }
        throw last == null ? new IOException("Cannot open " + file) : last;
    }
}
