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

package io.github.qmjy.mapserver.config;

import io.github.qmjy.mapserver.MapServerDataCenter;
import io.github.qmjy.mapserver.data.DataSourceKind;
import io.github.qmjy.mapserver.tilepkg.TilePackageFixtures;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 启动扫描链路验收：{@code datapath} 由配置注入，目录扫描只依赖 SPI 工厂声明的扩展名。
 */
public class DataSourceApplicationRunnerSpiTest {

    private static final String GEOJSON = """
            {"type":"FeatureCollection","features":[
              {"type":"Feature","properties":{"osm_id":%d,"admin_level":2,"name":"demo"},
               "geometry":{"type":"Point","coordinates":[1.0,2.0]}}
            ]}
            """;

    @Test
    void runnerIndexesDatapathViaSpi(@TempDir Path datapath) throws Exception {
        Path tilesets = Files.createDirectories(datapath.resolve("tilesets"));
        Map.Entry<byte[], byte[]> v1 = TilePackageFixtures.compactV1Bundle(0, TilePackageFixtures.JPEG_TILE);
        LinkedHashMap<String, byte[]> entries = TilePackageFixtures.entries();
        entries.put("v101/Layers/conf.xml", TilePackageFixtures.bytes(
                TilePackageFixtures.confXml("esriMapCacheStorageModeCompact", "JPEG", 1)));
        entries.put("v101/Layers/conf.cdi", TilePackageFixtures.bytes(
                TilePackageFixtures.confCdi(-20037508.342787, -20037508.342787,
                        20037508.342787, 20037508.342787)));
        entries.put("v101/Layers/_alllayers/L00/R0000C0000.bundle", v1.getKey());
        entries.put("v101/Layers/_alllayers/L00/R0000C0000.bundlx", v1.getValue());
        TilePackageFixtures.writeZip(tilesets.resolve("spi-runner.tpk"), entries);

        Path source = Files.createDirectories(datapath.resolve("source"));
        Path osmPbf = Files.createDirectories(source.resolve("osm.pbf"));
        Files.writeString(osmPbf.resolve("sample.osm.pbf"), "not-a-real-pbf");

        Files.writeString(source.resolve("points.geojson"), GEOJSON.formatted(2));
        Files.writeString(source.resolve("boundary.geojson"), GEOJSON.formatted(1));
        // 普通 JSON 不应被扫描链路误认领
        Files.writeString(source.resolve("metadata.json"), "{\"name\":\"metadata\"}");

        MapServerDataCenter center = new MapServerDataCenter();
        DataSourceApplicationRunner runner = new DataSourceApplicationRunner(config(datapath), null, center);
        try {
            runner.run(null);

            assertTrue(center.isInitialized(), "扫描结束应标记 initialized");
            assertNotNull(center.getTilesMap().get("spi-runner.tpk"), "tilesets 下的 tpk 应由 SPI 工厂加载");
            assertEquals(DataSourceKind.TPK, center.getDataSources().get("spi-runner.tpk").getKind());
            assertEquals(DataSourceKind.OSM_PBF, center.getDataSources().get("sample.osm.pbf").getKind(),
                    "osm.pbf 子目录也应被 SPI 工厂认领");
            assertEquals(DataSourceKind.GEOJSON, center.getDataSources().get("points.geojson").getKind(),
                    "source 下的 geojson 应由 SPI 工厂认领");
            assertEquals(DataSourceKind.GEOJSON, center.getDataSources().get("boundary.geojson").getKind(),
                    "source 下的 geojson 边界文件应由 SPI 工厂认领");
            assertTrue(center.getDataSources().get("metadata.json") == null,
                    "普通 JSON 不应进入数据源登记");
            assertTrue(center.getAdministrativeDivision().containsKey(1),
                    "SPI 认领后的边界要素应建立行政区划索引");
        } finally {
            // 关闭打开的 zip 句柄，否则 @TempDir 无法清理
            center.shutdown();
        }
    }

    /** 新增的 source 目录是数据源扫描入口，仍由 SPI 工厂按扩展名认领。 */
    @Test
    void runnerIndexesSourceDirectory(@TempDir Path datapath) throws Exception {
        Path osmPbf = Files.createDirectories(datapath.resolve("source").resolve("osm.pbf"));
        Files.writeString(osmPbf.resolve("sample.osm.pbf"), "not-a-real-pbf");
        Files.createDirectories(datapath.resolve("source").resolve("shapefile"));
        Files.createDirectories(datapath.resolve("source").resolve("gpkg"));

        MapServerDataCenter center = new MapServerDataCenter();
        DataSourceApplicationRunner runner = new DataSourceApplicationRunner(config(datapath), null, center);
        try {
            runner.run(null);
            assertTrue(center.isInitialized());
            assertEquals(DataSourceKind.OSM_PBF, center.getDataSources().get("sample.osm.pbf").getKind());
        } finally {
            center.shutdown();
        }
    }

    /** 旧版直接放在 datapath 下的 osm.pbf / shapefile / gpkg / geojson / OSMB 目录不再参与启动扫描。 */
    @Test
    void legacyTopLevelFoldersAreIgnored(@TempDir Path datapath) throws Exception {
        Path source = Files.createDirectories(datapath.resolve("source").resolve("osm.pbf"));
        Files.writeString(source.resolve("current.osm.pbf"), "not-a-real-pbf");
        for (String legacy : List.of("osm.pbf", "shapefile", "gpkg", "geojson", "OSMB")) {
            Path folder = Files.createDirectories(datapath.resolve(legacy));
            Files.writeString(folder.resolve("legacy-" + legacy + ".osm.pbf"), "not-a-real-pbf");
            Files.writeString(folder.resolve("boundary.geojson"), GEOJSON.formatted(9));
        }

        MapServerDataCenter center = new MapServerDataCenter();
        DataSourceApplicationRunner runner = new DataSourceApplicationRunner(config(datapath), null, center);
        try {
            runner.run(null);
            assertTrue(center.isInitialized());
            assertEquals(DataSourceKind.OSM_PBF, center.getDataSources().get("current.osm.pbf").getKind(),
                    "source 下的数据源仍应正常加载");
            assertFalse(center.getDataSources().keySet().stream().anyMatch(name -> name.startsWith("legacy-")),
                    "顶层旧版目录里的 osm.pbf 不应被认领");
            assertNull(center.getDataSources().get("boundary.geojson"), "顶层旧版目录里的 geojson 不应被认领");
            assertFalse(center.getAdministrativeDivision().containsKey(9),
                    "顶层旧版目录里的边界要素不应进入行政区划索引");
        } finally {
            center.shutdown();
        }
    }

    /** 单个损坏的 mbtiles 不应中断启动扫描，后续存量瓦片仍要全部登记。 */
    @Test
    void brokenTilesetDoesNotStopScanningRemainingTilesets(@TempDir Path datapath) throws Exception {
        Path tilesets = Files.createDirectories(datapath.resolve("tilesets"));
        Files.writeString(tilesets.resolve("a-broken.mbtiles"), "this is not a sqlite database");
        try (java.sql.Connection connection = DriverManager.getConnection(
                "jdbc:sqlite:" + tilesets.resolve("z-good.mbtiles").toAbsolutePath());
             java.sql.Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE metadata (name text, value text)");
            statement.execute("INSERT INTO metadata VALUES ('format', 'pbf')");
            statement.execute("CREATE TABLE tiles (zoom_level integer, tile_column integer, tile_row integer, tile_data blob)");
        }

        MapServerDataCenter center = new MapServerDataCenter();
        DataSourceApplicationRunner runner = new DataSourceApplicationRunner(config(datapath), null, center);
        try {
            runner.run(null);
            assertTrue(center.isInitialized());
            assertNotNull(center.getTilesMap().get("z-good.mbtiles"), "损坏文件之后的存量瓦片仍应加载");
            assertNull(center.getTilesMap().get("a-broken.mbtiles"));
        } finally {
            center.shutdown();
        }
    }

    private static AppConfig config(Path datapath) throws Exception {
        Constructor<AppConfig> constructor = AppConfig.class.getDeclaredConstructor();
        constructor.setAccessible(true);
        AppConfig config = constructor.newInstance();
        Field field = AppConfig.class.getDeclaredField("dataPath");
        field.setAccessible(true);
        field.set(config, datapath.toString());
        return config;
    }
}
