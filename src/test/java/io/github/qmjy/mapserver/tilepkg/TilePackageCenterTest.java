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

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TileJSON.center 的初始视图验收用例。
 *
 * <p>包内声明的 maxZoom 只是切片方案的能力，稀疏包在 maxZoom-2 的中心点可能一片瓦片都没有：
 * ChineseLabel_WGS_20241206.vtpk 在 bounds 中心的 z18/z19/z20 全部为空，
 * 预览页请求 6 个 404 瓦片后就是整屏空白（样式、字体、雪碧图其实都已正确加载）。
 * 因此 center 的 zoom 必须回退到该位置确实有瓦片的最高层级。</p>
 */
public class TilePackageCenterTest {

    static List<TilePackageTestSupport.Spec> packages() {
        List<TilePackageTestSupport.Spec> all = new ArrayList<>(TilePackageTestSupport.rasterPackages());
        all.addAll(TilePackageTestSupport.vectorPackages());
        return all;
    }

    /** Web Mercator 的 x 与包内（top-left 原点，等价 XYZ）行号；readTile 用的正是这一套坐标。 */
    @Test
    void tileAtUsesWebMercatorXyzRow() {
        assertArrayEquals(new long[]{214185L, 114361L}, TilePackageReader.tileAt(114.138855, 22.35883, 18));
        assertArrayEquals(new long[]{107092L, 57180L}, TilePackageReader.tileAt(114.138855, 22.35883, 17));
        assertArrayEquals(new long[]{0L, 0L}, TilePackageReader.tileAt(-179.9, 85.0, 0));
        assertArrayEquals(new long[]{1L, 1L}, TilePackageReader.tileAt(0, -85.0, 1));
        assertNull(TilePackageReader.tileAt(200, 0, 4));
    }

    /** 稀疏 vtpk：中心点 z18 无瓦片，必须回退到 z17，且回退后该瓦片确实存在。 */
    @Test
    void suggestedCenterFallsBackToHighestZoomWithRealTiles() throws IOException {
        String name = "ChineseLabel_WGS_20241206.vtpk";
        TilePackageTestSupport.assumeFile(name);
        File file = TilePackageTestSupport.file(name);
        try (TilePackageReader reader = TilePackageReader.open(file, true)) {
            float[] center = reader.suggestedCenter();
            assertNotNull(center);
            assertEquals(3, center.length);
            assertEquals(114.138855f, center[0], 0.01, "center 应保持在 bounds 中心");
            assertEquals(22.35883f, center[1], 0.01);
            int zoom = (int) center[2];
            assertTrue(zoom >= reader.metadata().getMinZoom());
            assertTrue(zoom <= reader.metadata().getMaxZoom());
            assertTrue(zoom < 18, "中心点 z18 无瓦片，默认视图不应停在 18：" + zoom);

            long[] tile = TilePackageReader.tileAt(center[0], center[1], zoom);
            assertNotNull(tile);
            assertNotNull(reader.readTile(zoom, (int) tile[0], (int) tile[1]),
                    "建议层级在中心点必须有真实瓦片");
            // 更高层级的中心点确实没有瓦片，证明不是随便挑了个低层级
            long[] higher = TilePackageReader.tileAt(center[0], center[1], zoom + 1);
            assertNotNull(higher);
            assertNull(reader.readTile(zoom + 1, (int) higher[0], (int) higher[1]));
        }
    }

    /** 所有真实包：只要回退了 zoom，回退后的中心点就必须能取到瓦片。 */
    @ParameterizedTest(name = "{0}: center 指向真实瓦片")
    @MethodSource("packages")
    void suggestedCenterAlwaysPointsAtARealTile(TilePackageTestSupport.Spec spec) throws IOException {
        TilePackageTestSupport.assumeFile(spec.fileName());
        try (TilePackageReader reader = TilePackageReader.open(TilePackageTestSupport.file(spec.fileName()),
                spec.format().equals("pbf"))) {
            float[] center = reader.suggestedCenter();
            assertNotNull(center);
            float[] declared = reader.metadata().defaultCenter();
            assertNotNull(declared);
            assertEquals(declared[0], center[0], 0.0001f, "不允许改动中心点经纬度");
            assertEquals(declared[1], center[1], 0.0001f);
            if ((int) center[2] != (int) declared[2]) {
                long[] tile = TilePackageReader.tileAt(center[0], center[1], (int) center[2]);
                assertNotNull(tile);
                assertNotNull(reader.readTile((int) center[2], (int) tile[0], (int) tile[1]),
                        spec.fileName() + " 回退后的中心点必须有瓦片");
            }
        }
    }
}
