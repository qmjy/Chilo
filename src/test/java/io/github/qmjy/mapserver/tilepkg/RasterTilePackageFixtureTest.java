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

import io.github.qmjy.mapserver.model.RasterTileOfTpk;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 用手工构造的最小数据包覆盖 Esri tile-package-spec 的关键分支，
 * 不依赖 {@code CHILO_DATA_PATH} 指定的外部数据即可验证 V1/V2 compact cache、WKT/WKID 坐标换算与格式映射。
 */
public class RasterTilePackageFixtureTest {

    private static final double[] WORLD_MERCATOR = {-20037508.342787, -20037508.342787, 20037508.342787, 20037508.342787};
    private static final double TOLERANCE = 0.02;

    @Test
    void compactCacheV1WithConfXml(@TempDir Path tempDir) throws IOException {
        Map.Entry<byte[], byte[]> v1 = TilePackageFixtures.compactV1Bundle(0, TilePackageFixtures.JPEG_TILE);
        LinkedHashMap<String, byte[]> entries = TilePackageFixtures.entries();
        entries.put("v101/Layers/conf.xml", TilePackageFixtures.bytes(
                TilePackageFixtures.confXml("esriMapCacheStorageModeCompact", "JPEG", 3)));
        entries.put("v101/Layers/conf.cdi", TilePackageFixtures.bytes(TilePackageFixtures.confCdi(WORLD_MERCATOR)));
        entries.put("v101/Layers/_alllayers/L00/R0000C0000.bundle", v1.getKey());
        entries.put("v101/Layers/_alllayers/L00/R0000C0000.bundlx", v1.getValue());
        Path file = write(tempDir, "v1.tpk", entries);

        RasterTileOfTpk model = new RasterTileOfTpk(file.toFile());
        try {
            assertTrue(model.isValid());
            assertEquals("jpg", model.getTileJSON().getFormat());
            assertEquals(0, model.getTileJSON().getMinzoom());
            // conf.xml 声明了 3 个 LOD，但夹具只在 L00 放了瓦片：TileJSON 必须反映真实层级。
            assertEquals(0, model.getTileJSON().getMaxzoom());
            assertWorldBounds(model);
            assertArrayEquals(TilePackageFixtures.JPEG_TILE, model.getTile(0, 0, 0));
            assertNull(model.getTile(0, 1, 0));
            assertNull(model.getTile(2, 0, 0));
        } finally {
            model.releaseResource();
        }
    }

    @Test
    void compactCacheV2WithConfXml(@TempDir Path tempDir) throws IOException {
        LinkedHashMap<String, byte[]> entries = TilePackageFixtures.entries();
        entries.put("v101/Layers/conf.xml", TilePackageFixtures.bytes(
                TilePackageFixtures.confXml("esriMapCacheStorageModeCompactV2", "PNG8", 2)));
        entries.put("v101/Layers/conf.cdi", TilePackageFixtures.bytes(TilePackageFixtures.confCdi(WORLD_MERCATOR)));
        entries.put("v101/Layers/_alllayers/L00/R0000C0000.bundle",
                TilePackageFixtures.compactV2Bundle(0, TilePackageFixtures.PNG_TILE));
        Path file = write(tempDir, "v2.tpkx", entries);

        RasterTileOfTpk model = new RasterTileOfTpk(file.toFile());
        try {
            assertTrue(model.isValid());
            assertEquals("png", model.getTileJSON().getFormat());
            assertEquals(0, model.getTileJSON().getMaxzoom(), "声明 2 个 LOD，但只有 L00 有瓦片");
            assertWorldBounds(model);
            assertArrayEquals(TilePackageFixtures.PNG_TILE, model.getTile(0, 0, 0));
            assertNull(model.getTile(0, 0, 1));
        } finally {
            model.releaseResource();
        }
    }

    @Test
    void tpkxRootJsonPerEsriSpec(@TempDir Path tempDir) throws IOException {
        LinkedHashMap<String, byte[]> entries = TilePackageFixtures.entries();
        entries.put("root.json", TilePackageFixtures.bytes(TilePackageFixtures.tpkxRootJson("CompactV2")));
        entries.put("iteminfo.json", TilePackageFixtures.bytes("{\"title\":\"synthetic\"}"));
        entries.put("tile/L00/R0000C0000.bundle",
                TilePackageFixtures.compactV2Bundle(0, TilePackageFixtures.PNG_TILE));
        Path file = write(tempDir, "spec.tpkx", entries);

        RasterTileOfTpk model = new RasterTileOfTpk(file.toFile());
        try {
            assertTrue(model.isValid());
            assertEquals("png", model.getTileJSON().getFormat());
            assertEquals(0, model.getTileJSON().getMaxzoom(), "声明 2 个 LOD，但只有 L00 有瓦片");
            assertWorldBounds(model);
            assertArrayEquals(TilePackageFixtures.PNG_TILE, model.getTile(0, 0, 0));
        } finally {
            model.releaseResource();
        }
    }

    /**
     * Esri 官方 Usa.tpkx 的 L00/L01 bundle 里 PNG 瓦片缺少 {@code 89 50 4E 47} 签名头，
     * 只留下后 4 字节。读取器必须严格返回包内原始字节（与开放规范参考解码器一致），
     * 补齐只发生在服务边界。
     */
    @Test
    void tpkxPngTileWithoutSignatureIsNormalizedAtServiceBoundary(@TempDir Path tempDir) throws IOException {
        byte[] truncated = java.util.Arrays.copyOfRange(
                TilePackageFixtures.PNG_TILE, 4, TilePackageFixtures.PNG_TILE.length);
        LinkedHashMap<String, byte[]> entries = TilePackageFixtures.entries();
        entries.put("root.json", TilePackageFixtures.bytes(TilePackageFixtures.tpkxRootJson("CompactV2")));
        entries.put("tile/L00/R0000C0000.bundle",
                TilePackageFixtures.compactV2Bundle(0, truncated));
        Path file = write(tempDir, "no-signature.tpkx", entries);

        RasterTileOfTpk model = new RasterTileOfTpk(file.toFile());
        try {
            assertTrue(model.isValid());
            assertArrayEquals(truncated, model.getTile(0, 0, 0), "读取器应保持包内原始字节");
            assertArrayEquals(TilePackageFixtures.PNG_TILE,
                    TilePackageFormats.normalizeImage(model.getTile(0, 0, 0), "png"));
            assertArrayEquals(truncated,
                    TilePackageFormats.normalizeImage(truncated, "jpg"),
                    "非 PNG 包不应被改写");
        } finally {
            model.releaseResource();
        }
    }

    /** 正常的 JPEG 瓦片不受 PNG 签名补齐影响。 */
    @Test
    void nonPngTilesAreNotTouched(@TempDir Path tempDir) throws IOException {
        LinkedHashMap<String, byte[]> entries = TilePackageFixtures.entries();
        entries.put("root.json", TilePackageFixtures.bytes(
                TilePackageFixtures.tpkxRootJson("CompactV2").replace("\"format\":\"PNG\"", "\"format\":\"JPEG\"")));
        entries.put("tile/L00/R0000C0000.bundle",
                TilePackageFixtures.compactV2Bundle(0, TilePackageFixtures.JPEG_TILE));
        Path file = write(tempDir, "jpeg.tpkx", entries);

        RasterTileOfTpk model = new RasterTileOfTpk(file.toFile());
        try {
            assertTrue(model.isValid());
            assertArrayEquals(TilePackageFixtures.JPEG_TILE, model.getTile(0, 0, 0));
        } finally {
            model.releaseResource();
        }
    }

    @Test
    void mixedFormatIsMappedToJpg(@TempDir Path tempDir) throws IOException {
        LinkedHashMap<String, byte[]> entries = TilePackageFixtures.entries();
        entries.put("v101/Layers/conf.xml", TilePackageFixtures.bytes(
                TilePackageFixtures.confXml("esriMapCacheStorageModeCompactV2", "MIXED", 1)));
        entries.put("v101/Layers/conf.cdi", TilePackageFixtures.bytes(TilePackageFixtures.confCdi(WORLD_MERCATOR)));
        entries.put("v101/Layers/_alllayers/L00/R0000C0000.bundle",
                TilePackageFixtures.compactV2Bundle(0, TilePackageFixtures.JPEG_TILE));
        Path file = write(tempDir, "mixed.tpk", entries);

        RasterTileOfTpk model = new RasterTileOfTpk(file.toFile());
        try {
            assertTrue(model.isValid());
            assertEquals("jpg", model.getTileJSON().getFormat());
            assertArrayEquals(TilePackageFixtures.JPEG_TILE, model.getTile(0, 0, 0));
        } finally {
            model.releaseResource();
        }
    }

    /**
     * 地理坐标系（EPSG:4326）的包，bounds 本身就是经纬度，不能被再次投影。
     */
    @Test
    void geographicWkidKeepsLonLatBounds(@TempDir Path tempDir) throws IOException {
        String conf = TilePackageFixtures.confXml("esriMapCacheStorageModeCompactV2", "PNG", 1)
                .replace("<WKID>102100</WKID><LatestWkid>3857</LatestWkid>", "<WKID>4326</WKID>");
        LinkedHashMap<String, byte[]> entries = TilePackageFixtures.entries();
        entries.put("v101/Layers/conf.xml", TilePackageFixtures.bytes(conf));
        entries.put("v101/Layers/conf.cdi", TilePackageFixtures.bytes(TilePackageFixtures.confCdi(108.9, 22.1, 111.5, 23.2)));
        entries.put("v101/Layers/_alllayers/L00/R0000C0000.bundle",
                TilePackageFixtures.compactV2Bundle(0, TilePackageFixtures.PNG_TILE));
        Path file = write(tempDir, "geo.tpk", entries);

        RasterTileOfTpk model = new RasterTileOfTpk(file.toFile());
        try {
            assertTrue(model.isValid());
            float[] bounds = model.getTileJSON().getBounds();
            assertNotNull(bounds);
            assertEquals(108.9, bounds[0], TOLERANCE);
            assertEquals(22.1, bounds[1], TOLERANCE);
            assertEquals(111.5, bounds[2], TOLERANCE);
            assertEquals(23.2, bounds[3], TOLERANCE);
        } finally {
            model.releaseResource();
        }
    }

    private static void assertWorldBounds(RasterTileOfTpk model) {
        float[] bounds = model.getTileJSON().getBounds();
        assertNotNull(bounds);
        assertEquals(-180, bounds[0], TOLERANCE);
        assertEquals(-85.0511, bounds[1], TOLERANCE);
        assertEquals(180, bounds[2], TOLERANCE);
        assertEquals(85.0511, bounds[3], TOLERANCE);
    }

    private static Path write(Path dir, String name, Map<String, byte[]> entries) throws IOException {
        Path file = dir.resolve(name);
        TilePackageFixtures.writeZip(file, entries);
        return file;
    }
}
