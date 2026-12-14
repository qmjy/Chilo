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

import io.github.qmjy.mapserver.model.AbstractTile;
import io.github.qmjy.mapserver.model.RasterTileOfTpk;
import io.github.qmjy.mapserver.spec.mapbox.TileJSON;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 栅格瓦片包（.tpk / .tpkx）迁移验收用例。
 *
 * <p>覆盖 Compact Cache V1（bundle + bundlx）与 V2（bundle 内置索引）、
 * 不同 LOD 数量、不同瓦片格式（JPEG / PNG / PNG8 / MIXED）、
 * 世界范围与地方范围、中文/非 UTF-8 图层目录名，以及释放资源后的行为。</p>
 *
 * <p>用例只依赖被测模型已有的公开 API，因此在移除 arcgis-java 前后都能编译，
 * 可直接用于迁移后的回归验证。</p>
 */
public class RasterTilePackageTest {

    private static final double BOUNDS_TOLERANCE = 0.02;

    static List<TilePackageTestSupport.Spec> packages() {
        return TilePackageTestSupport.rasterPackages();
    }

    @ParameterizedTest(name = "{0}: 元数据符合开放规范")
    @MethodSource("packages")
    void metadataMatchesOpenSpec(TilePackageTestSupport.Spec spec) {
        TilePackageTestSupport.assumeFile(spec.fileName());
        RasterTileOfTpk model = new RasterTileOfTpk(TilePackageTestSupport.file(spec.fileName()));
        try {
            assertTrue(model.isValid(), spec.fileName() + " 应被识别为有效瓦片包");
            assertEquals(AbstractTile.TILE_FILE_TYPE_OF_TPK, model.getTileFileType());
            assertEquals(spec.fileName(), model.getName());
            assertTrue(model.getFileLength() > 0);

            TileJSON tileJSON = model.getTileJSON();
            assertNotNull(tileJSON, "TileJSON 不应为空");
            assertEquals(spec.format(), tileJSON.getFormat(), "瓦片格式");
            assertEquals(spec.minZoom(), tileJSON.getMinzoom(), "minzoom");
            assertEquals(spec.maxZoom(), tileJSON.getMaxzoom(), "maxzoom");

            float[] bounds = tileJSON.getBounds();
            assertNotNull(bounds, "TileJSON.bounds 缺失");
            assertEquals(4, bounds.length);
            for (int i = 0; i < 4; i++) {
                assertEquals(spec.bounds()[i], bounds[i], BOUNDS_TOLERANCE,
                        "bounds[" + i + "] 必须是由包内坐标系换算得到的 WGS84 经纬度");
            }
            assertTrue(bounds[0] >= -180.0001 && bounds[2] <= 180.0001, "经度越界");
            assertTrue(bounds[1] >= -90.0001 && bounds[3] <= 90.0001, "纬度越界");
            assertTrue(bounds[2] > bounds[0] && bounds[3] > bounds[1], "bounds 必须是非退化矩形");
        } finally {
            model.releaseResource();
        }
    }

    @ParameterizedTest(name = "{0}: 瓦片字节与规范解码结果逐字节一致")
    @MethodSource("packages")
    void tilesMatchIndependentDecoder(TilePackageTestSupport.Spec spec) throws IOException {
        TilePackageTestSupport.assumeFile(spec.fileName());
        File file = TilePackageTestSupport.file(spec.fileName());
        List<TilePackageTestSupport.TileRef> refs = TilePackageTestSupport.findTiles(file, 3);
        assertFalse(refs.isEmpty(), spec.fileName() + " 中应至少能解码出一个真实瓦片");

        RasterTileOfTpk model = new RasterTileOfTpk(file);
        try {
            for (TilePackageTestSupport.TileRef ref : refs) {
                byte[] actual = model.getTile(ref.z(), ref.x(), ref.y());
                assertNotNull(actual, "瓦片 " + ref.z() + "/" + ref.x() + "/" + ref.y() + " 不应为 null");
                assertTrue(actual.length > 0, "瓦片字节不应为空");
                assertArrayEquals(ref.content(), actual,
                        "瓦片 " + ref.z() + "/" + ref.x() + "/" + ref.y() + " 字节必须与开放规范解码结果一致");
                assertTrue(TilePackageTestSupport.isPng(actual) || TilePackageTestSupport.isJpeg(actual),
                        "栅格瓦片必须是 PNG 或 JPEG：" + spec.fileName());
            }

            TilePackageTestSupport.TileRef first = refs.getFirst();
            assertNull(model.getTile(first.z(), first.x() + 1_000_000, first.y()),
                    "不存在的行列号必须返回 null，而不是抛异常或返回空数组");
            assertNull(model.getTile(first.z() + 100, first.x(), first.y()),
                    "不存在的层级必须返回 null");
        } finally {
            model.releaseResource();
        }
    }

    @ParameterizedTest(name = "{0}: 释放资源后可安全重复调用")
    @MethodSource("packages")
    void releaseResourceIsSafe(TilePackageTestSupport.Spec spec) throws IOException {
        TilePackageTestSupport.assumeFile(spec.fileName());
        File file = TilePackageTestSupport.file(spec.fileName());
        TilePackageTestSupport.TileRef ref = TilePackageTestSupport.firstTile(file);
        assertNotNull(ref);

        RasterTileOfTpk model = new RasterTileOfTpk(file);
        assertTrue(model.releaseResource());
        assertDoesNotThrow(() -> model.getTile(ref.z(), ref.x(), ref.y()),
                "释放后再次读取不应抛出未处理异常");
    }

    @Test
    void invalidPackageIsRejectedWithoutCrashing(@TempDir Path tempDir) throws IOException {
        Path broken = tempDir.resolve("broken.tpk");
        Files.write(broken, new byte[]{0, 1, 2, 3, 4, 5, 6, 7});

        RasterTileOfTpk model = assertDoesNotThrow(() -> new RasterTileOfTpk(broken.toFile()),
                "损坏的 tpk 不应让扫描线程崩溃");
        assertFalse(model.isValid(), "损坏的 tpk 不应被标记为有效");
    }
}
