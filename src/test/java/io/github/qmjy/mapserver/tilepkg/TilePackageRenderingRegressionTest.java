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

import io.github.qmjy.mapserver.model.RasterTileOfTpk;
import io.github.qmjy.mapserver.model.VectorTileOfTpk;
import io.github.qmjy.mapserver.spec.mapbox.TileJSON;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 针对「瓦片能取到、但拼出来的地图不对 / 部分包整屏空白」的回归用例。
 *
 * <p>这些用例全部只使用模型已有公开 API，因此可以在修复前后分别运行，
 * 修复前应当失败、修复后应当通过。</p>
 */
public class TilePackageRenderingRegressionTest {

    private static final double[] WORLD_MERCATOR = {
            -20037508.342787, -20037508.342787, 20037508.342787, 20037508.342787};

    /**
     * Compact Cache V1 的 bundlx 索引是 column-major：index = 128*column + row。
     * 若按 row-major 解读，(x=2,y=1) 会取到 (x=1,y=2) 的瓦片，地图整体转置错乱。
     */
    @Test
    void compactCacheV1IndexIsColumnMajor(@TempDir Path tempDir) throws IOException {
        byte[] payload = TilePackageFixtures.bytes("tile-at-column-2-row-1");
        // column-major index for relative (row=1, column=2)
        int index = 2 * 128 + 1;
        Map.Entry<byte[], byte[]> v1 = TilePackageFixtures.compactV1Bundle(index, payload);

        LinkedHashMap<String, byte[]> entries = TilePackageFixtures.entries();
        putConf(entries, "esriMapCacheStorageModeCompact", "JPEG", 1);
        entries.put("v101/Layers/_alllayers/L00/R0000C0000.bundle", v1.getKey());
        entries.put("v101/Layers/_alllayers/L00/R0000C0000.bundlx", v1.getValue());
        Path file = write(tempDir, "column-major.tpk", entries);

        RasterTileOfTpk model = new RasterTileOfTpk(file.toFile());
        try {
            assertTrue(model.isValid());
            assertArrayEquals(payload, model.getTile(0, 2, 1),
                    "V1 必须按 column-major 索引取到 (x=2,y=1) 的瓦片");
            assertNull(model.getTile(0, 1, 2), "row-major 误解会在这里错误地返回瓦片");
            assertNull(model.getTile(0, 0, 0));
        } finally {
            model.releaseResource();
        }
    }

    /**
     * bundle 名 R0680C0c80 中，行号 0x0680、列号 0x0c80 都含十六进制数字 c。
     * 大小写不敏感的正则会把分隔符 C 与十六进制 c 混淆，导致整批 bundle 无法被索引。
     */
    @Test
    void bundleNamesWithHexCAreResolved(@TempDir Path tempDir) throws IOException {
        LinkedHashMap<String, byte[]> entries = TilePackageFixtures.entries();
        putConf(entries, "esriMapCacheStorageModeCompactV2", "PNG", 13);
        entries.put("v101/Layers/_alllayers/L12/R0680C0c80.bundle",
                TilePackageFixtures.compactV2Bundle(0, TilePackageFixtures.PNG_TILE));
        Path file = write(tempDir, "hex-c.tpk", entries);

        RasterTileOfTpk model = new RasterTileOfTpk(file.toFile());
        try {
            assertTrue(model.isValid());
            assertArrayEquals(TilePackageFixtures.PNG_TILE, model.getTile(12, 0x0c80, 0x0680),
                    "R0680C0c80 应解析为 row=0x0680 / col=0x0c80");
            assertNull(model.getTile(12, 0, 0));
        } finally {
            model.releaseResource();
        }
    }

    /** V1 版本同样存在 R6f00Ccd00 这类文件名（行 0x6f00、列 0xcd00）。 */
    @Test
    void v1BundleNamesWithHexCAreResolved(@TempDir Path tempDir) throws IOException {
        byte[] payload = TilePackageFixtures.bytes("v1-hex-c");
        Map.Entry<byte[], byte[]> v1 = TilePackageFixtures.compactV1Bundle(0, payload);

        LinkedHashMap<String, byte[]> entries = TilePackageFixtures.entries();
        putConf(entries, "esriMapCacheStorageModeCompact", "PNG", 17);
        entries.put("v101/Layers/_alllayers/L16/R6f00Ccd00.bundle", v1.getKey());
        entries.put("v101/Layers/_alllayers/L16/R6f00Ccd00.bundlx", v1.getValue());
        Path file = write(tempDir, "hex-c-v1.tpk", entries);

        RasterTileOfTpk model = new RasterTileOfTpk(file.toFile());
        try {
            assertTrue(model.isValid());
            assertArrayEquals(payload, model.getTile(16, 0xcd00, 0x6f00),
                    "R6f00Ccd00 应解析为 row=0x6f00 / col=0xcd00");
        } finally {
            model.releaseResource();
        }
    }

    /**
     * conf.xml 声明 20 个 LOD，但包里只在 L05 切了瓦片。
     * TileJSON 的 minzoom/maxzoom 必须来自真实瓦片层级，否则预览页会从 z0 开始请求空瓦片，
     * 并在 z19 请求不存在的瓦片，表现为整屏空白。
     */
    @Test
    void zoomRangeComesFromRealTilesNotDeclaredLods(@TempDir Path tempDir) throws IOException {
        LinkedHashMap<String, byte[]> entries = TilePackageFixtures.entries();
        putConf(entries, "esriMapCacheStorageModeCompactV2", "PNG", 20);
        entries.put("v101/Layers/_alllayers/L05/R0000C0000.bundle",
                TilePackageFixtures.compactV2Bundle(0, TilePackageFixtures.PNG_TILE));
        Path file = write(tempDir, "declared-only.tpk", entries);

        RasterTileOfTpk model = new RasterTileOfTpk(file.toFile());
        try {
            assertTrue(model.isValid());
            assertEquals(5, model.getTileJSON().getMinzoom(), "声明的 LOD 里没有瓦片，不能当 minzoom");
            assertEquals(5, model.getTileJSON().getMaxzoom(), "声明的 LOD 里没有瓦片，不能当 maxzoom");
        } finally {
            model.releaseResource();
        }
    }

    /**
     * 打包格式在本项目中的 URL 约定是 TMS y（mbtiles 的 tile_row、前端 {-y}、
     * ChiloTileSource 的 packaged->tms 兜底），所以 tpk/vtpk 必须声明 scheme=tms，
     * 并给出可用的 center，让预览页直接落在有数据的位置。
     */
    @Test
    void tileJsonDeclaresTmsAndUsableCenter() {
        TilePackageTestSupport.assumeFile("HKBASEMAP3857.tpk");
        RasterTileOfTpk model = new RasterTileOfTpk(TilePackageTestSupport.file("HKBASEMAP3857.tpk"));
        try {
            assertTrue(model.isValid());
            assertTileJsonForRendering(model.getTileJSON(), "HKBASEMAP3857.tpk");
        } finally {
            model.releaseResource();
        }

        TilePackageTestSupport.assumeFile("ChineseLabel_WGS_20241206.vtpk");
        VectorTileOfTpk vector = new VectorTileOfTpk(TilePackageTestSupport.file("ChineseLabel_WGS_20241206.vtpk"));
        try {
            assertTrue(vector.isValid());
            assertTileJsonForRendering(vector.getTileJSON(), "ChineseLabel_WGS_20241206.vtpk");
        } finally {
            vector.releaseResource();
        }
    }

    private static void assertTileJsonForRendering(TileJSON tileJSON, String name) {
        assertNotNull(tileJSON, name + " 缺少 TileJSON");
        assertEquals("tms", tileJSON.getScheme(), name + " 打包格式必须声明 TMS 行号约定");
        float[] center = tileJSON.getCenter();
        assertNotNull(center, name + " 缺少 center，预览页会停在默认位置导致空白");
        assertEquals(3, center.length);
        float[] bounds = tileJSON.getBounds();
        assertNotNull(bounds);
        assertTrue(center[0] >= bounds[0] && center[0] <= bounds[2], name + " center 经度应在 bounds 内");
        assertTrue(center[1] >= bounds[1] && center[1] <= bounds[3], name + " center 纬度应在 bounds 内");
        assertTrue(center[2] >= tileJSON.getMinzoom() && center[2] <= tileJSON.getMaxzoom(),
                name + " center 的 zoom 必须落在有瓦片的层级范围内");
    }

    /** 真实包中「文件名带 c」的高层级瓦片必须能取到，否则地图会出现整块空白。 */
    @Test
    void realHighZoomBundlesWithHexCAreReadable() throws IOException {
        assertRealLevelReadable("玉林市.tpk", 16, true);
        assertRealLevelReadable("Cote28city.tpk", 15, true);
        assertRealLevelReadable("HKBASEMAP3857.tpk", 16, true);
        assertRealLevelReadable("ChineseLabel_WGS_20241206.vtpk", 18, false);
    }

    private static void assertRealLevelReadable(String name, int level, boolean raster) throws IOException {
        TilePackageTestSupport.assumeFile(name);
        java.io.File file = TilePackageTestSupport.file(name);
        List<TilePackageTestSupport.TileRef> refs = TilePackageTestSupport.findTilesAtLevel(file, level, 2);
        assertFalse(refs.isEmpty(), name + " L" + level + " 应能被独立解码器读出瓦片");

        RasterTileOfTpk rasterModel = raster ? new RasterTileOfTpk(file) : null;
        VectorTileOfTpk vectorModel = raster ? null : new VectorTileOfTpk(file);
        try {
            for (TilePackageTestSupport.TileRef ref : refs) {
                byte[] actual = raster
                        ? rasterModel.getTile(ref.z(), ref.x(), ref.y())
                        : vectorModel.getTile(ref.z(), ref.x(), ref.y());
                assertNotNull(actual, name + " 无法读取瓦片 " + ref.z() + "/" + ref.x() + "/" + ref.y());
                assertArrayEquals(ref.content(), actual,
                        name + " 瓦片 " + ref.z() + "/" + ref.x() + "/" + ref.y() + " 字节不正确");
            }
        } finally {
            if (rasterModel != null) {
                rasterModel.releaseResource();
            }
            if (vectorModel != null) {
                vectorModel.releaseResource();
            }
        }
    }

    private static void putConf(Map<String, byte[]> entries, String storage, String format, int lodCount) {
        entries.put("v101/Layers/conf.xml", TilePackageFixtures.bytes(
                TilePackageFixtures.confXml(storage, format, lodCount)));
        entries.put("v101/Layers/conf.cdi", TilePackageFixtures.bytes(
                TilePackageFixtures.confCdi(WORLD_MERCATOR)));
    }

    private static Path write(Path dir, String name, Map<String, byte[]> entries) throws IOException {
        Path file = dir.resolve(name);
        TilePackageFixtures.writeZip(file, entries);
        return file;
    }
}
