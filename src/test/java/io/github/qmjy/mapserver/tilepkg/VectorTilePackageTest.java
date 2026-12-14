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
import io.github.qmjy.mapserver.model.VectorTileOfTpk;
import io.github.qmjy.mapserver.spec.mapbox.TileJSON;
import io.github.qmjy.mapserver.util.VectorTileUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 矢量瓦片包（.vtpk）迁移验收用例。
 *
 * <p>真实 vtpk 使用 Compact Cache V2 bundle 存放 gzip 压缩的 MVT；旧的
 * arcgis-java 实现只能读取松散的 p12/tile/Lxx/Ryyyy/Cxxxx.pbf，对这些包会返回 null。
 * 本用例用独立解码器给出标准答案，验证迁移后能正确返回解压后的 MVT。</p>
 */
public class VectorTilePackageTest {

    private static final double BOUNDS_TOLERANCE = 0.02;

    static List<TilePackageTestSupport.Spec> packages() {
        return TilePackageTestSupport.vectorPackages();
    }

    @ParameterizedTest(name = "{0}: 元数据符合开放规范")
    @MethodSource("packages")
    void metadataMatchesOpenSpec(TilePackageTestSupport.Spec spec) {
        TilePackageTestSupport.assumeFile(spec.fileName());
        VectorTileOfTpk model = new VectorTileOfTpk(TilePackageTestSupport.file(spec.fileName()));
        try {
            assertTrue(model.isValid(), spec.fileName() + " 应被识别为有效矢量瓦片包");
            assertEquals(AbstractTile.TILE_FILE_TYPE_OF_VTPK, model.getTileFileType());
            assertEquals(spec.fileName(), model.getName());

            TileJSON tileJSON = model.getTileJSON();
            assertNotNull(tileJSON);
            assertEquals(spec.format(), tileJSON.getFormat());
            assertEquals(spec.minZoom(), tileJSON.getMinzoom());
            assertEquals(spec.maxZoom(), tileJSON.getMaxzoom());

            float[] bounds = tileJSON.getBounds();
            assertNotNull(bounds);
            assertEquals(4, bounds.length);
            for (int i = 0; i < 4; i++) {
                assertEquals(spec.bounds()[i], bounds[i], BOUNDS_TOLERANCE,
                        "bounds[" + i + "] 必须是 WGS84 经纬度而不是墨卡托米");
            }
            assertTrue(bounds[2] > bounds[0] && bounds[3] > bounds[1]);
        } finally {
            model.releaseResource();
        }
    }

    @ParameterizedTest(name = "{0}: 从 compactV2 bundle 返回可解码的 MVT")
    @MethodSource("packages")
    void tilesFromCompactV2BundleAreDecodableMvt(TilePackageTestSupport.Spec spec) throws IOException {
        TilePackageTestSupport.assumeFile(spec.fileName());
        File file = TilePackageTestSupport.file(spec.fileName());
        List<TilePackageTestSupport.TileRef> refs = TilePackageTestSupport.findTiles(file, 3);
        assertFalse(refs.isEmpty(), spec.fileName() + " 的 bundle 中应存在瓦片");

        VectorTileOfTpk model = new VectorTileOfTpk(file);
        try {
            for (TilePackageTestSupport.TileRef ref : refs) {
                byte[] actual = model.getTile(ref.z(), ref.x(), ref.y());
                assertNotNull(actual, "瓦片 " + ref.z() + "/" + ref.x() + "/" + ref.y() + " 不应为 null");
                assertFalse(TilePackageTestSupport.isGzip(actual), "对外返回的必须是未压缩的 MVT");
                assertArrayEquals(ref.content(), actual,
                        "瓦片 " + ref.z() + "/" + ref.x() + "/" + ref.y() + " 字节应与开放规范解码结果一致");
                assertTrue(TilePackageTestSupport.looksLikeMvt(actual), "必须是 protobuf 编码的 MVT");
                assertTrue(VectorTileUtils.decodeJtsMvt(new ByteArrayInputStream(actual)).isPresent(),
                        "MVT 必须能被项目已有的矢量瓦片解码器解析");
            }

            TilePackageTestSupport.TileRef first = refs.getFirst();
            assertNull(model.getTile(first.z(), first.x() + 1_000_000, first.y()));
            assertNull(model.getTile(first.z() + 100, first.x(), first.y()));
        } finally {
            model.releaseResource();
        }
    }

    /**
     * 兼容旧的松散式 vtpk：瓦片以 p12/tile/L00/R00000000/C00000000.pbf 存放且为 gzip。
     */
    @Test
    void looseGzipPbfTilesAreStillSupported(@TempDir Path tempDir) throws IOException {
        byte[] payload = TilePackageFixtures.bytes("loose-mvt-payload");
        LinkedHashMap<String, byte[]> entries = TilePackageFixtures.entries();
        entries.put("p12/root.json", TilePackageFixtures.bytes(TilePackageFixtures.vtpkRootJson("gzip", "", true)));
        entries.put("p12/tile/L00/R00000000/C00000000.pbf", TilePackageFixtures.gzip(payload));
        Path file = tempDir.resolve("loose.vtpk");
        TilePackageFixtures.writeZip(file, entries);

        VectorTileOfTpk model = new VectorTileOfTpk(file.toFile());
        try {
            assertTrue(model.isValid());
            assertEquals("pbf", model.getTileJSON().getFormat());
            assertArrayEquals(payload, model.getTile(0, 0, 0));
            assertNull(model.getTile(1, 0, 0));
        } finally {
            model.releaseResource();
        }
    }

    /**
     * 合成的 compactV2 + gzip vtpk，验证不依赖 arcgis 运行库也能读取矢量 bundle。
     */
    @Test
    void compactV2VectorBundleIsSupported(@TempDir Path tempDir) throws IOException {
        byte[] payload = TilePackageFixtures.bytes("bundle-mvt-payload");
        LinkedHashMap<String, byte[]> entries = TilePackageFixtures.entries();
        entries.put("p12/root.json", TilePackageFixtures.bytes(TilePackageFixtures.vtpkRootJson("gzip", "compactV2", false)));
        entries.put("p12/tile/L00/R0000C0000.bundle",
                TilePackageFixtures.compactV2Bundle(0, TilePackageFixtures.gzip(payload)));
        Path file = tempDir.resolve("bundle.vtpk");
        TilePackageFixtures.writeZip(file, entries);

        VectorTileOfTpk model = new VectorTileOfTpk(file.toFile());
        try {
            assertTrue(model.isValid());
            assertEquals("pbf", model.getTileJSON().getFormat());
            assertArrayEquals(payload, model.getTile(0, 0, 0));
            assertNull(model.getTile(0, 1, 0));
            assertNull(model.getTile(1, 0, 0));
        } finally {
            model.releaseResource();
        }
    }

    @Test
    void releaseResourceIsSafe(@TempDir Path tempDir) throws IOException {
        LinkedHashMap<String, byte[]> entries = TilePackageFixtures.entries();
        entries.put("p12/root.json", TilePackageFixtures.bytes(TilePackageFixtures.vtpkRootJson("", "", true)));
        entries.put("p12/tile/L00/R00000000/C00000000.pbf", TilePackageFixtures.bytes("x"));
        Path file = tempDir.resolve("release.vtpk");
        TilePackageFixtures.writeZip(file, entries);

        VectorTileOfTpk model = new VectorTileOfTpk(file.toFile());
        assertTrue(model.releaseResource());
        assertDoesNotThrow(() -> model.getTile(0, 0, 0));
    }
}
