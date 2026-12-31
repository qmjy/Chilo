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
import io.github.qmjy.mapserver.model.AbstractTile;
import io.github.qmjy.mapserver.spec.mapbox.TileJSON;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 端到端验证：走与项目启动扫描完全相同的入口
 * {@link MapServerDataCenter#indexArcgisTpk(java.io.File)}，
 * 把 {@code CHILO_DATA_PATH} 指定的 tilesets 目录下所有 tpk / tpkx / vtpk 全部索引并逐个取出真实瓦片。
 */
public class TilePackageDirectoryTest {

    @Test
    void allPackagesInTilesetsDirectoryAreIndexedAndServeTiles() throws IOException {
        TilePackageTestSupport.assumeData();

        MapServerDataCenter center = new MapServerDataCenter();
        center.indexArcgisTpk(TilePackageTestSupport.DATA_DIR.toFile());
        Map<String, AbstractTile> tiles = center.getTilesMap();
        assertFalse(tiles.isEmpty(), "tilesets 目录中应存在可用的 tile package");

        try {
            for (Map.Entry<String, AbstractTile> entry : tiles.entrySet()) {
                String name = entry.getKey();
                AbstractTile tile = entry.getValue();
                assertTrue(tile.isValid(), name + " 应被扫描为有效数据源");

                TileJSON tileJSON = tile.getTileJSON();
                assertNotNull(tileJSON, name + " 缺少 TileJSON");
                assertNotNull(tileJSON.getFormat(), name + " 缺少 format");
                assertNotNull(tileJSON.getBounds(), name + " 缺少 WGS84 bounds");
                assertTrue(tileJSON.getMaxzoom() >= tileJSON.getMinzoom(), name + " 层级范围非法");

                TilePackageTestSupport.TileRef ref = TilePackageTestSupport.firstTile(
                        TilePackageTestSupport.file(name));
                assertNotNull(ref, name + " 的 bundle 中应存在至少一个瓦片");
                byte[] actual = tile.getTile(ref.z(), ref.x(), ref.y());
                assertNotNull(actual, name + " 无法读取瓦片 " + ref.z() + "/" + ref.x() + "/" + ref.y());
                assertArrayEquals(ref.content(), actual, name + " 瓦片字节与开放规范解码结果不一致");
            }
        } finally {
            tiles.values().forEach(AbstractTile::releaseResource);
        }
    }
}
