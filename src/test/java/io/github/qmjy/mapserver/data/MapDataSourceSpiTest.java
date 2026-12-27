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

package io.github.qmjy.mapserver.data;

import io.github.qmjy.mapserver.tilepkg.TilePackageFixtures;
import org.geotools.api.data.DataStoreFactorySpi;
import org.geotools.api.data.DataStoreFinder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 验证数据源确实由 GeoTools 规范的 SPI（FactoryRegistry + META-INF/services）加载，
 * 而不是通过硬编码的 {@code endsWith} 分支或 new 实现类。
 */
public class MapDataSourceSpiTest {

    private static final Map<String, DataSourceKind> EXPECTED = Map.of(
            ".mbtiles", DataSourceKind.MBTILES,
            ".tpk", DataSourceKind.TPK,
            ".tpkx", DataSourceKind.TPK,
            ".vtpk", DataSourceKind.VTPK,
            ".shp", DataSourceKind.SHAPEFILE,
            ".gpkg", DataSourceKind.GPKG,
            ".geojson", DataSourceKind.GEOJSON,
            ".osm.pbf", DataSourceKind.OSM_PBF);

    /** 最小 RFC 7946 要素集合，供 SPI 端到端解析使用。 */
    private static final String GEOJSON = """
            {"type":"FeatureCollection","features":[
              {"type":"Feature","properties":{"osm_id":1,"admin_level":2,"name":"demo"},
               "geometry":{"type":"Point","coordinates":[1.0,2.0]}}
            ]}
            """;

    @Test
    void serviceLoaderRegistersEveryFormat() {
        Set<DataSourceKind> kinds = ServiceLoader.load(MapDataSourceFactorySpi.class).stream()
                .map(provider -> provider.get().getKind())
                .collect(Collectors.toSet());
        assertEquals(Set.of(DataSourceKind.values()), kinds, "META-INF/services 必须登记全部数据源工厂");

        Set<DataSourceKind> discovered = MapDataSourceFinder.getAvailableFactories().stream()
                .map(MapDataSourceFactorySpi::getKind)
                .collect(Collectors.toSet());
        assertEquals(Set.of(DataSourceKind.values()), discovered, "FactoryRegistry 应能发现全部工厂");
        assertTrue(MapDataSourceFinder.getFileExtensions().containsAll(EXPECTED.keySet()));
    }

    @Test
    void finderDispatchesByGeoToolsParams(@TempDir Path tempDir) throws IOException {
        for (Map.Entry<String, DataSourceKind> entry : EXPECTED.entrySet()) {
            Path file = tempDir.resolve("sample" + entry.getKey());
            Files.writeString(file, "");

            Map<String, Object> params = MapDataSourceFinder.paramsOf(file.toFile());
            Optional<MapDataSourceFactorySpi> factory = MapDataSourceFinder.findFactory(file.toFile());
            assertTrue(factory.isPresent(), "没有工厂认领 " + entry.getKey());
            assertEquals(entry.getValue(), factory.get().getKind());
            assertTrue(factory.get().canProcess(params), "GeoTools 风格参数应被 canProcess 接受");
            assertTrue(factory.get().isAvailable());
            assertNotNull(factory.get().getParametersInfo());
        }
    }

    @Test
    void unknownExtensionIsNotClaimed(@TempDir Path tempDir) throws IOException {
        Path file = tempDir.resolve("unknown.xyz");
        Files.writeString(file, "");
        assertTrue(MapDataSourceFinder.findFactory(file.toFile()).isEmpty());
        assertTrue(MapDataSourceFinder.getDataStore(file.toFile()).isEmpty());
    }

    @Test
    void geoToolsDataStoreFactoriesAreAvailableForShapefileAndGeopackage() {
        List<String> names = new java.util.ArrayList<>();
        java.util.Iterator<DataStoreFactorySpi> iterator = DataStoreFinder.getAllDataStores();
        while (iterator.hasNext()) {
            names.add(iterator.next().getClass().getSimpleName());
        }
        assertTrue(names.contains("ShapefileDataStoreFactory"), "shapefile 应由 GeoTools SPI 提供");
        assertTrue(names.contains("GeoPkgDataStoreFactory"), "gpkg 应由 GeoTools SPI 提供");
        assertTrue(MapDataSourceFinder.getAvailableFactories().stream()
                .anyMatch(factory -> factory.getKind() == DataSourceKind.SHAPEFILE));
    }

    /** 端到端：用最小 tpk 夹具走完整 SPI 加载链路，并读出真实瓦片字节。 */
    @Test
    void tilePackageIsReallyLoadedThroughSpi(@TempDir Path tempDir) throws IOException {
        Map.Entry<byte[], byte[]> v1 = TilePackageFixtures.compactV1Bundle(0, TilePackageFixtures.JPEG_TILE);
        LinkedHashMap<String, byte[]> entries = TilePackageFixtures.entries();
        entries.put("v101/Layers/conf.xml", TilePackageFixtures.bytes(
                TilePackageFixtures.confXml("esriMapCacheStorageModeCompact", "JPEG", 1)));
        entries.put("v101/Layers/conf.cdi", TilePackageFixtures.bytes(
                TilePackageFixtures.confCdi(-20037508.342787, -20037508.342787,
                        20037508.342787, 20037508.342787)));
        entries.put("v101/Layers/_alllayers/L00/R0000C0000.bundle", v1.getKey());
        entries.put("v101/Layers/_alllayers/L00/R0000C0000.bundlx", v1.getValue());
        Path file = tempDir.resolve("spi-sample.tpk");
        TilePackageFixtures.writeZip(file, entries);

        Optional<DataSourceHandle> found = MapDataSourceFinder.getDataStore(file.toFile());
        assertTrue(found.isPresent(), "SPI 应能加载符合规范的 tpk");
        try (DataSourceHandle handle = found.get()) {
            assertEquals(DataSourceKind.TPK, handle.getKind());
            assertTrue(handle.getTileModel().isPresent());
            assertTrue(handle.getTileModel().get().isValid());
            assertEquals("jpg", handle.getTileModel().get().getTileJSON().getFormat());
            assertArrayEquals(TilePackageFixtures.JPEG_TILE, handle.getTileModel().get().getTile(0, 0, 0));
        }
    }

    /** GeoJSON 由 SPI 认领后，应产出可用的 GeoTools DataStore（内存要素源）。 */
    @Test
    void geoJsonIsLoadedThroughSpi(@TempDir Path tempDir) throws IOException {
        Path file = tempDir.resolve("boundary.geojson");
        Files.writeString(file, GEOJSON);

        Optional<DataSourceHandle> found = MapDataSourceFinder.getDataStore(file.toFile());
        assertTrue(found.isPresent(), "SPI 应能加载符合 RFC 7946 的 geojson");
        try (DataSourceHandle handle = found.get()) {
            assertEquals(DataSourceKind.GEOJSON, handle.getKind());
            assertTrue(handle.getDataStore().isPresent(), "geojson 应交由 GeoTools DataStore 承载");
            var store = handle.getDataStore().get();
            String[] typeNames = store.getTypeNames();
            assertEquals(1, typeNames.length);
            assertEquals(1, store.getFeatureSource(typeNames[0]).getFeatures().size());
        }
    }

    /** .json 只有内容符合 GeoJSON 才被认领，普通 JSON 配置不进入扫描结果。 */
    @Test
    void jsonExtensionRequiresGeoJsonContent(@TempDir Path tempDir) throws IOException {
        Path geoJson = tempDir.resolve("points.json");
        Files.writeString(geoJson, GEOJSON);
        assertEquals(DataSourceKind.GEOJSON,
                MapDataSourceFinder.findFactory(geoJson.toFile()).orElseThrow().getKind());
        assertTrue(MapDataSourceFinder.getDataStore(geoJson.toFile()).isPresent());

        Path plainJson = tempDir.resolve("metadata.json");
        Files.writeString(plainJson, "{\"name\":\"metadata\",\"tiles\":[\"a\"]}");
        assertTrue(MapDataSourceFinder.findFactory(plainJson.toFile()).isEmpty(),
                "普通 JSON 不能被 GeoJSON 工厂误认领");
        assertTrue(MapDataSourceFinder.getDataStore(plainJson.toFile()).isEmpty());
    }

    /** 与 GeoTools DataStoreFactorySpi 的参数契约保持一致：每个工厂都声明必需的 url 参数。 */
    @Test
    void factoriesDeclareRequiredUrlParameter() {
        for (MapDataSourceFactorySpi factory : MapDataSourceFinder.getAvailableFactories()) {
            assertEquals(1, factory.getParametersInfo().length);
            assertEquals(AbstractMapDataSourceFactory.URLP.key, factory.getParametersInfo()[0].key);
            assertTrue(factory.getParametersInfo()[0].required);
            assertFalse(factory.canProcess(Map.of("unexpected", "value")));
        }
    }
}
