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

package io.github.qmjy.mapserver.controller;

import io.github.qmjy.mapserver.MapServerDataCenter;
import io.github.qmjy.mapserver.tilepkg.TilePackageFixtures;
import io.github.qmjy.mapserver.tilepkg.TilePackageTestSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * 直接走 HTTP 控制器，验证「URL 用 TMS y / 包内用 Esri top-left row」的整条链路，
 * 以及 MIXED 包按瓦片魔数返回正确的 Content-Type。
 */
public class TileServingCoordinatesTest {

    @Test
    void packagedTileIsServedWithTmsRow() throws IOException {
        TilePackageTestSupport.assumeFile("HKBASEMAP3857.tpk");
        java.io.File file = TilePackageTestSupport.file("HKBASEMAP3857.tpk");
        int level = 12;
        List<TilePackageTestSupport.TileRef> refs = TilePackageTestSupport.findTilesAtLevel(file, level, 1);
        assertFalse(refs.isEmpty(), "HKBASEMAP3857.tpk L12 应有瓦片");
        TilePackageTestSupport.TileRef ref = refs.getFirst();

        MapServerDataCenter center = new MapServerDataCenter();
        center.indexArcgisTpk(file.getParentFile());
        MapServerTilesetsRestController controller = controller(center);
        try {
            int tmsRow = (1 << level) - 1 - ref.y();
            ResponseEntity<ByteArrayResource> response =
                    controller.loadPngTile("HKBASEMAP3857.tpk", level, ref.x(), tmsRow);
            assertEquals(HttpStatus.OK, response.getStatusCode());
            assertNotNull(response.getBody());
            assertArrayEquals(ref.content(), response.getBody().getByteArray(),
                    "TMS y 必须翻转回 Esri 包内行号后取到正确的瓦片");

            // 不翻转（把包内行号直接当 URL y）应当取不到瓦片，避免地图镜像还「看似正常」。
            ResponseEntity<ByteArrayResource> wrong =
                    controller.loadPngTile("HKBASEMAP3857.tpk", level, ref.x(), ref.y());
            assertEquals(HttpStatus.NOT_FOUND, wrong.getStatusCode());
        } finally {
            center.getTilesMap().values().forEach(model -> model.releaseResource());
        }
    }

    /** MIXED 包的 URL 只能有一个扩展名，Content-Type 必须按每个瓦片自身的魔数决定。 */
    @Test
    void mixedPackageSniffsPerTileContentType(@TempDir Path tempDir) throws IOException {
        LinkedHashMap<String, byte[]> entries = TilePackageFixtures.entries();
        entries.put("v101/Layers/conf.xml", TilePackageFixtures.bytes(
                TilePackageFixtures.confXml("esriMapCacheStorageModeCompactV2", "MIXED", 1)));
        entries.put("v101/Layers/conf.cdi", TilePackageFixtures.bytes(
                TilePackageFixtures.confCdi(-20037508.342787, -20037508.342787,
                        20037508.342787, 20037508.342787)));
        entries.put("v101/Layers/_alllayers/L00/R0000C0000.bundle",
                TilePackageFixtures.compactV2Bundle(0, TilePackageFixtures.PNG_TILE));
        Path file = tempDir.resolve("mixed-sniff.tpk");
        TilePackageFixtures.writeZip(file, entries);

        MapServerDataCenter center = new MapServerDataCenter();
        center.indexArcgisTpk(tempDir.toFile());
        MapServerTilesetsRestController controller = controller(center);
        try {
            ResponseEntity<ByteArrayResource> response = controller.loadJpegTile("mixed-sniff.tpk", 0, 0, 0);
            assertEquals(HttpStatus.OK, response.getStatusCode());
            assertEquals(MediaType.IMAGE_PNG, response.getHeaders().getContentType(),
                    "MIXED 包里的 PNG 空瓦片不能按 .jpg 返回 image/jpeg");
            assertNotNull(response.getBody());
            assertArrayEquals(TilePackageFixtures.PNG_TILE, response.getBody().getByteArray());
        } finally {
            center.getTilesMap().values().forEach(model -> model.releaseResource());
        }
    }

    /** 官方 Usa.tpkx 低层级 PNG 缺 4 字节签名头，HTTP 边界必须补齐后再返回。 */
    @Test
    void tpkxPngWithoutSignatureIsServedAsValidPng(@TempDir Path tempDir) throws IOException {
        byte[] truncated = java.util.Arrays.copyOfRange(
                TilePackageFixtures.PNG_TILE, 4, TilePackageFixtures.PNG_TILE.length);
        LinkedHashMap<String, byte[]> entries = TilePackageFixtures.entries();
        entries.put("root.json", TilePackageFixtures.bytes(TilePackageFixtures.tpkxRootJson("CompactV2")));
        entries.put("tile/L00/R0000C0000.bundle",
                TilePackageFixtures.compactV2Bundle(0, truncated));
        Path file = tempDir.resolve("usa-like.tpkx");
        TilePackageFixtures.writeZip(file, entries);

        MapServerDataCenter center = new MapServerDataCenter();
        center.indexArcgisTpk(tempDir.toFile());
        MapServerTilesetsRestController controller = controller(center);
        try {
            ResponseEntity<ByteArrayResource> response = controller.loadPngTile("usa-like.tpkx", 0, 0, 0);
            assertEquals(HttpStatus.OK, response.getStatusCode());
            assertNotNull(response.getBody());
            assertArrayEquals(TilePackageFixtures.PNG_TILE, response.getBody().getByteArray());
            assertEquals(MediaType.IMAGE_PNG, response.getHeaders().getContentType());
        } finally {
            center.getTilesMap().values().forEach(model -> model.releaseResource());
        }
    }

    private static MapServerTilesetsRestController controller(MapServerDataCenter center) {
        // 瓦片读取路径只用到 center；AsyncService / AppConfig 在这两个接口中未被使用。
        return new MapServerTilesetsRestController(null, null, center);
    }
}
