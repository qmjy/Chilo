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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 按 Esri 开放规范手工构造最小 tpk / tpkx / vtpk 包，用于不依赖外部数据的确定性用例。
 */
public final class TilePackageFixtures {

    public static final int V2_HEADER_SIZE = 64;
    public static final int V2_INDEX_SIZE = 8 * 128 * 128;
    public static final int V2_DATA_OFFSET = V2_HEADER_SIZE + V2_INDEX_SIZE;
    public static final int V1_INDEX_HEADER_SIZE = 16;
    public static final int V1_INDEX_ENTRY_SIZE = 5;

    /** 最小 PNG 文件头，用于模拟栅格瓦片内容。 */
    public static final byte[] PNG_TILE = {
            (byte) 0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a, 0, 0, 0, 0, 'I', 'H', 'D', 'R'};
    /** 最小 JPEG 文件头，用于模拟栅格瓦片内容。 */
    public static final byte[] JPEG_TILE = {(byte) 0xff, (byte) 0xd8, (byte) 0xff, (byte) 0xe0, 0, 0x10, 'J', 'F'};

    private TilePackageFixtures() {
    }

    public static void writeZip(Path target, Map<String, byte[]> entries) throws IOException {
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(target))) {
            for (Map.Entry<String, byte[]> item : entries.entrySet()) {
                out.putNextEntry(new ZipEntry(item.getKey()));
                out.write(item.getValue());
                out.closeEntry();
            }
        }
    }

    /** 构造 Compact Cache V2 bundle：64B 头 + 16384 个 8B 索引 + 瓦片数据。 */
    public static byte[] compactV2Bundle(int tileIndex, byte[] tile) {
        byte[] bundle = new byte[V2_DATA_OFFSET + tile.length];
        putLe32(bundle, 0, 3);                    // Version
        putLe32(bundle, 4, 128 * 128);              // Record Count
        putLe32(bundle, 8, tile.length);          // Maximum Tile Size
        putLe32(bundle, 12, 5);                    // Offset Byte Count
        putLe64(bundle, 24, bundle.length);        // File Size
        putLe64(bundle, 32, 40);                  // User Header Offset
        putLe32(bundle, 40, 20 + V2_INDEX_SIZE);  // User Header Size
        putLe32(bundle, 44, 3);
        putLe32(bundle, 48, 16);
        putLe32(bundle, 52, 128 * 128);
        putLe32(bundle, 56, 5);
        putLe32(bundle, 60, V2_INDEX_SIZE);       // Index Size
        // 高 24 位 size，低 40 位 offset
        long record = ((long) tile.length << 40) | V2_DATA_OFFSET;
        putLe64(bundle, V2_HEADER_SIZE + tileIndex * 8, record);
        System.arraycopy(tile, 0, bundle, V2_DATA_OFFSET, tile.length);
        return bundle;
    }

    /** 构造 Compact Cache V1 bundle：16B 头 + [4B 长度 + 数据]。返回 bundle 与 bundlx。 */
    public static Map.Entry<byte[], byte[]> compactV1Bundle(int tileIndex, byte[] tile) {
        byte[] bundle = new byte[V1_INDEX_HEADER_SIZE + 4 + tile.length];
        putLe32(bundle, 0, 3);
        putLe32(bundle, 4, 16);
        putLe32(bundle, 8, 128 * 128);
        putLe32(bundle, 12, 5);
        putLe32(bundle, V1_INDEX_HEADER_SIZE, tile.length);
        System.arraycopy(tile, 0, bundle, V1_INDEX_HEADER_SIZE + 4, tile.length);

        byte[] bundlx = new byte[V1_INDEX_HEADER_SIZE + V1_INDEX_ENTRY_SIZE * 128 * 128 + 16];
        putLe32(bundlx, 0, 3);
        putLe32(bundlx, 4, 16);
        putLe32(bundlx, 8, 128 * 128);
        putLe32(bundlx, 12, 5);
        long offset = V1_INDEX_HEADER_SIZE;
        int at = V1_INDEX_HEADER_SIZE + tileIndex * V1_INDEX_ENTRY_SIZE;
        for (int i = 0; i < V1_INDEX_ENTRY_SIZE; i++) {
            bundlx[at + i] = (byte) ((offset >>> (8 * i)) & 0xFF);
        }
        return Map.entry(bundle, bundlx);
    }

    public static byte[] gzip(byte[] data) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(out)) {
            gzip.write(data);
        }
        return out.toByteArray();
    }

    /** conf.xml：CacheInfo / TileCacheInfo / TileImageInfo / CacheStorageInfo。 */
    public static String confXml(String storageFormat, String tileFormat, int lodCount) {
        StringBuilder sb = new StringBuilder();
        sb.append("<?xml version=\"1.0\" encoding=\"utf-8\" ?>\n")
                .append("<CacheInfo><TileCacheInfo>")
                .append("<SpatialReference xsi:type=\"typens:ProjectedCoordinateSystem\">")
                .append("<WKT>PROJCS[\"WGS_1984_Web_Mercator_Auxiliary_Sphere\",GEOGCS[\"GCS_WGS_1984\",")
                .append("DATUM[\"D_WGS_1984\",SPHEROID[\"WGS_1984\",6378137.0,298.257223563]],")
                .append("PRIMEM[\"Greenwich\",0.0],UNIT[\"Degree\",0.0174532925199433]],")
                .append("PROJECTION[\"Mercator_Auxiliary_Sphere\"],PARAMETER[\"False_Easting\",0.0],")
                .append("PARAMETER[\"False_Northing\",0.0],PARAMETER[\"Central_Meridian\",0.0],")
                .append("PARAMETER[\"Standard_Parallel_1\",0.0],UNIT[\"Meter\",1.0],AUTHORITY[\"EPSG\",3857]]</WKT>")
                .append("<WKID>102100</WKID><LatestWkid>3857</LatestWkid></SpatialReference>")
                .append("<TileOrigin><X>-20037508.342787001</X><Y>20037508.342787001</Y></TileOrigin>")
                .append("<TileCols>256</TileCols><TileRows>256</TileRows><DPI>96</DPI><LODInfos>");
        for (int i = 0; i < lodCount; i++) {
            sb.append("<LODInfo><LevelID>").append(i).append("</LevelID><Scale>")
                    .append(591657527.591555 / (1L << i)).append("</Scale><Resolution>")
                    .append(156543.033928 / (1L << i)).append("</Resolution></LODInfo>");
        }
        sb.append("</LODInfos></TileCacheInfo>")
                .append("<TileImageInfo><CacheTileFormat>").append(tileFormat)
                .append("</CacheTileFormat><CompressionQuality>75</CompressionQuality></TileImageInfo>")
                .append("<CacheStorageInfo><StorageFormat>").append(storageFormat)
                .append("</StorageFormat><PacketSize>128</PacketSize></CacheStorageInfo></CacheInfo>");
        return sb.toString();
    }

    /** conf.cdi：EnvelopeN，缓存坐标系下的范围。 */
    public static String confCdi(double xmin, double ymin, double xmax, double ymax) {
        return "<EnvelopeN><XMin>" + xmin + "</XMin><YMin>" + ymin + "</YMin>"
                + "<XMax>" + xmax + "</XMax><YMax>" + ymax + "</YMax></EnvelopeN>";
    }

    public static String confCdi(double[] extent) {
        return confCdi(extent[0], extent[1], extent[2], extent[3]);
    }

    public static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    /** vtpk 的 p12/root.json。 */
    public static String vtpkRootJson(String compression, String storageFormat, boolean loose) {
        String storage = loose ? "" : ",\"resourceInfo\":{\"tileCompression\":\"" + compression
                + "\",\"cacheInfo\":{\"storageInfo\":{\"packetSize\":128,\"storageFormat\":\""
                + storageFormat + "\"}}}";
        if (loose && !compression.isBlank()) {
            storage = ",\"resourceInfo\":{\"tileCompression\":\"" + compression + "\"}";
        }
        return "{\"currentVersion\":11.3,\"name\":\"synthetic\",\"type\":\"indexedVector\","
                + "\"tiles\":[\"tile/{z}/{y}/{x}.pbf\"],"
                + "\"fullExtent\":{\"xmin\":-20037508.342787,\"ymin\":-20037508.342787,"
                + "\"xmax\":20037508.342787,\"ymax\":20037508.342787,"
                + "\"spatialReference\":{\"wkid\":102100,\"latestWkid\":3857}},"
                + "\"tileInfo\":{\"rows\":256,\"cols\":256,\"dpi\":96,\"format\":\"pbf\","
                + "\"origin\":{\"x\":-20037508.342787,\"y\":20037508.342787},"
                + "\"spatialReference\":{\"wkid\":102100,\"latestWkid\":3857},"
                + "\"lods\":[{\"level\":0,\"resolution\":156543.033928,\"scale\":591657527.591555},"
                + "{\"level\":1,\"resolution\":78271.516964,\"scale\":295828763.7957775}]},"
                + "\"minLOD\":0,\"maxLOD\":1" + storage + "}";
    }

    /** tpkx 的 root.json（Esri/tile-package-spec 的简化结构）。 */
    public static String tpkxRootJson(String storageFormat) {
        return "{\"name\":\"synthetic-tpkx\",\"version\":\"1.0\","
                + "\"tileBundlesPath\":\"tile\",\"minLOD\":0,\"maxLOD\":1,"
                + "\"fullExtent\":{\"xmin\":-20037508.342787,\"ymin\":-20037508.342787,"
                + "\"xmax\":20037508.342787,\"ymax\":20037508.342787},"
                + "\"spatialReference\":{\"wkid\":102100,\"latestWkid\":3857},"
                + "\"tileInfo\":{\"rows\":256,\"cols\":256,\"dpi\":96,\"format\":\"PNG\","
                + "\"origin\":{\"x\":-20037508.342787,\"y\":20037508.342787},"
                + "\"spatialReference\":{\"wkid\":102100,\"latestWkid\":3857},"
                + "\"lods\":[{\"level\":0,\"resolution\":156543.033928},"
                + "{\"level\":1,\"resolution\":78271.516964}]},"
                + "\"tileImageInfo\":{\"format\":\"PNG\",\"compression\":0},"
                + "\"storageInfo\":{\"storageformat\":\"esriMapCacheStorageMode" + storageFormat
                + "\",\"packetsize\":128}}";
    }

    public static LinkedHashMap<String, byte[]> entries() {
        return new LinkedHashMap<>();
    }

    private static void putLe32(byte[] data, int at, long value) {
        for (int i = 0; i < 4; i++) {
            data[at + i] = (byte) ((value >>> (8 * i)) & 0xFF);
        }
    }

    private static void putLe64(byte[] data, int at, long value) {
        for (int i = 0; i < 8; i++) {
            data[at + i] = (byte) ((value >>> (8 * i)) & 0xFF);
        }
    }
}
