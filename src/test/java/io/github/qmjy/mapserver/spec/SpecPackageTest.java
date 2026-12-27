/*
 * Copyright (c) 2023 QMJY.
 *
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *
 *        https://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package io.github.qmjy.mapserver.spec;

import io.github.qmjy.mapserver.spec.esri.CompactCacheV1;
import io.github.qmjy.mapserver.spec.esri.CompactCacheV2;
import io.github.qmjy.mapserver.spec.esri.EsriTilePackageSpec;
import io.github.qmjy.mapserver.spec.esri.EsriVectorTilePackage;
import io.github.qmjy.mapserver.spec.mapbox.TileJSON;
import io.github.qmjy.mapserver.spec.mapbox.TileJSONV2;
import io.github.qmjy.mapserver.spec.mapbox.TileJSONV3;
import io.github.qmjy.mapserver.spec.mapbox.VectorLayer;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** spec 包按厂商分子包、每个定义类都带规范文档地址，且二进制布局常量与规范一致。 */
public class SpecPackageTest {

    private static final Path SRC = Path.of("src/main/java/io/github/qmjy/mapserver/spec");

    @Test
    void protocolClassesLiveInVendorSubPackages() {
        assertEquals("io.github.qmjy.mapserver.spec.mapbox", TileJSON.class.getPackageName());
        assertEquals("io.github.qmjy.mapserver.spec.mapbox", TileJSONV2.class.getPackageName());
        assertEquals("io.github.qmjy.mapserver.spec.mapbox", TileJSONV3.class.getPackageName());
        assertEquals("io.github.qmjy.mapserver.spec.mapbox", VectorLayer.class.getPackageName());

        assertEquals("io.github.qmjy.mapserver.spec.esri", EsriTilePackageSpec.class.getPackageName());
        assertEquals("io.github.qmjy.mapserver.spec.esri", EsriVectorTilePackage.class.getPackageName());
        assertEquals("io.github.qmjy.mapserver.spec.esri", CompactCacheV1.class.getPackageName());
        assertEquals("io.github.qmjy.mapserver.spec.esri", CompactCacheV2.class.getPackageName());
    }

    @Test
    void everySpecClassExposesItsDocumentationUrl() {
        assertSpecUrl(TileJSON.SPEC_URL, "mapbox/tilejson-spec");
        assertSpecUrl(TileJSONV2.SPEC_URL, "2.2.0");
        assertSpecUrl(TileJSONV3.SPEC_URL, "3.0.0");
        assertSpecUrl(VectorLayer.SPEC_URL, "tilejson-spec");

        assertSpecUrl(EsriTilePackageSpec.SPEC_URL, "Esri/tile-package-spec");
        assertSpecUrl(EsriTilePackageSpec.ROOT_JSON_URL, "docs/root.md");
        assertSpecUrl(EsriTilePackageSpec.COMPACT_CACHE_V2_URL, "CompactCacheV2.md");
        assertSpecUrl(EsriVectorTilePackage.SPEC_URL, "Esri/tile-package-spec");
        assertSpecUrl(CompactCacheV1.SPEC_URL, "Esri/raster-tiles-compactcache");
        assertSpecUrl(CompactCacheV2.SPEC_URL, "CompactCacheV2.md");
    }

    @Test
    void javadocOfEverySpecClassLinksToDocument() throws IOException {
        for (String file : new String[]{
                "package-info.java",
                "mapbox/TileJSON.java", "mapbox/TileJSONV2.java", "mapbox/TileJSONV3.java", "mapbox/VectorLayer.java",
                "esri/EsriTilePackageSpec.java", "esri/EsriVectorTilePackage.java",
                "esri/CompactCacheV1.java", "esri/CompactCacheV2.java"}) {
            String source = Files.readString(SRC.resolve(file));
            assertTrue(source.contains("https://"), file + " 的类注释必须给出规范文档地址");
        }
        assertTrue(Files.exists(SRC.resolve("package-info.java")));
    }

    @Test
    void compactCacheLayoutsFollowTheEsriSpec() {
        assertEquals(128, CompactCacheV2.PACKET_SIZE);
        assertEquals(16384, CompactCacheV2.INDEX_ENTRIES);
        assertEquals(64, CompactCacheV2.HEADER_SIZE);
        assertEquals(131136, CompactCacheV2.DATA_START);
        assertEquals(40, CompactCacheV2.SIZE_SHIFT);
        assertEquals(16, CompactCacheV1.INDEX_HEADER_SIZE);
        assertEquals(5, CompactCacheV1.INDEX_ENTRY_SIZE);
        assertEquals(4, CompactCacheV1.TILE_SIZE_PREFIX);

        // V2 row-major；V1 column-major（这是瓦片拼接错位的高频根因）
        assertEquals(128 * 3 + 7, CompactCacheV2.indexOf(3, 7, 0, 0));
        assertEquals(128 * 7 + 3, CompactCacheV1.indexOf(3, 7, 0, 0));
        assertFalse(CompactCacheV2.indexOf(3, 7, 0, 0) == CompactCacheV1.indexOf(3, 7, 0, 0));
        assertEquals(3, CompactCacheV2.rowOf(CompactCacheV2.indexOf(3, 7, 0, 0)));
        assertEquals(3, CompactCacheV1.rowOf(CompactCacheV1.indexOf(3, 7, 0, 0)));

        long record = (1234L << CompactCacheV2.SIZE_SHIFT) | 200000L;
        assertEquals(1234, CompactCacheV2.sizeOf(record));
        assertEquals(200000, CompactCacheV2.offsetOf(record));
        assertTrue(CompactCacheV2.isValid(record, 400000));
        assertFalse(CompactCacheV2.isValid((5L << CompactCacheV2.SIZE_SHIFT) | 16L, 400000));
    }

    @Test
    void vtpkResourceDefinitionParsesEntryNames() {
        assertEquals("Arial Bold",
                EsriVectorTilePackage.fontStackOf("p12/resources/fonts/Arial Bold/0-255.pbf"));
        assertEquals("sprite@2x",
                EsriVectorTilePackage.spriteNameOf("p12/resources/sprites/sprite@2x.json"));
        assertNull(EsriVectorTilePackage.fontStackOf("p12/tile/L00/R0000C0000.bundle"));
        assertEquals("resources/styles/root.json", EsriVectorTilePackage.STYLE_ROOT);
        assertEquals("../fonts/{fontstack}/{range}.pbf", EsriVectorTilePackage.STYLE_GLYPHS);
    }

    private static void assertSpecUrl(String url, String expectedFragment) {
        assertFalse(url.isBlank());
        assertTrue(url.startsWith("https://"), url);
        assertTrue(url.contains(expectedFragment), url + " 应指向 " + expectedFragment);
    }
}
