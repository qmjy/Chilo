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

import io.github.qmjy.mapserver.MapServerDataCenter;
import io.github.qmjy.mapserver.controller.MapServerTilesetsRestController;
import io.github.qmjy.mapserver.data.DataSourceHandle;
import io.github.qmjy.mapserver.data.DataSourceKind;
import io.github.qmjy.mapserver.data.MapDataSourceFinder;
import io.github.qmjy.mapserver.model.RasterTileOfTpk;
import io.github.qmjy.mapserver.support.TestDataPath;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 用 Esri/tile-package-spec 官方样例 {@code Sample TPKX Files/Usa.tpkx} 做端到端验收。
 *
 * <p>把样例放到 {@code CHILO_DATA_PATH} 指定的 {@code tilesets/Usa.tpkx} 即可运行；
 * 未提供时自动跳过，仓库内不保存二进制数据，也不写死任何本机路径。</p>
 *
 * @see <a href="https://github.com/Esri/tile-package-spec/blob/master/Sample%20TPKX%20Files/Usa.tpkx">Usa.tpkx</a>
 */
public class TpkxOfficialSampleTest {

    private static final byte[] PNG_SIGNATURE = {
            (byte) 0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a};

    @Test
    void usaTpkxIsDiscoveredAndServesValidTiles() throws IOException {
        Path sample = TestDataPath.file("tilesets", "Usa.tpkx")
                .filter(TestDataPath::isRegularFile)
                .orElse(null);
        Assumptions.assumeTrue(sample != null,
                "未配置 CHILO_DATA_PATH 或 tilesets/Usa.tpkx 不存在，跳过官方样例验收");

        // 1) SPI 工厂必须认领 .tpkx
        Optional<DataSourceHandle> found = MapDataSourceFinder.getDataStore(sample.toFile());
        assertTrue(found.isPresent(), ".tpkx 应由 SPI 数据源工厂认领");
        try (DataSourceHandle handle = found.get()) {
            assertEquals(DataSourceKind.TPK, handle.getKind());
            assertTrue(handle.getTileModel().isPresent());
        }

        // 2) 模型与 TileJSON 元数据
        RasterTileOfTpk model = new RasterTileOfTpk(sample.toFile());
        try {
            assertTrue(model.isValid());
            assertEquals("png", model.getTileJSON().getFormat());
            assertEquals("tms", model.getTileJSON().getScheme());
            assertEquals(0, model.getTileJSON().getMinzoom());
            assertEquals(5, model.getTileJSON().getMaxzoom(), "root.json 声明 24 个 LOD，实际只有 0..5 有瓦片");
            float[] bounds = model.getTileJSON().getBounds();
            assertNotNull(bounds);
            assertTrue(bounds[0] < -170 && bounds[2] > -70 && bounds[1] > 0 && bounds[3] < 80,
                    "bounds 应为美国范围：" + Arrays.toString(bounds));
            assertNotNull(model.getTileJSON().getCenter());

            // 3) 真实瓦片：官方样例 L00/L01 的 PNG 少了 4 字节签名头，
            //    reader 保持规范原始字节，HTTP 边界补齐后才能被浏览器解码。
            byte[] z0 = model.getTile(0, 0, 0);
            assertNotNull(z0, "z0 应能取到瓦片");
            assertTrue(z0.length > PNG_SIGNATURE.length);
            assertArrayEquals(Arrays.copyOfRange(PNG_SIGNATURE, 4, PNG_SIGNATURE.length),
                    Arrays.copyOfRange(z0, 0, 4), "样例 L00 的 PNG 确实缺签名头");

            MapServerDataCenter center = new MapServerDataCenter();
            center.loadDataSource(sample.toFile());
            MapServerTilesetsRestController controller = new MapServerTilesetsRestController(null, null, center);
            try {
                ResponseEntity<ByteArrayResource> response = controller.loadPngTile("Usa.tpkx", 0, 0, 0);
                assertEquals(HttpStatus.OK, response.getStatusCode());
                assertEquals(MediaType.IMAGE_PNG, response.getHeaders().getContentType());
                assertNotNull(response.getBody());
                assertArrayEquals(PNG_SIGNATURE,
                        Arrays.copyOfRange(response.getBody().getByteArray(), 0, PNG_SIGNATURE.length));
                assertEquals(z0.length + 4, response.getBody().getByteArray().length);
            } finally {
                center.shutdown();
            }

            // 4) 高层级的规范瓦片也必须可读
            boolean higherLevelTile = false;
            for (int z = 2; z <= 5 && !higherLevelTile; z++) {
                int size = 1 << z;
                for (int y = 0; y < size && !higherLevelTile; y++) {
                    for (int x = 0; x < size && !higherLevelTile; x++) {
                        byte[] tile = model.getTile(z, x, y);
                        if (tile != null) {
                            assertArrayEquals(PNG_SIGNATURE,
                                    Arrays.copyOfRange(tile, 0, PNG_SIGNATURE.length));
                            higherLevelTile = true;
                        }
                    }
                }
            }
            assertTrue(higherLevelTile, "z2..z5 应至少能读到一块完整 PNG 瓦片");
        } finally {
            model.releaseResource();
        }
    }
}
