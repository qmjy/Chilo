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
import io.github.qmjy.mapserver.controller.MapServerOsmBController;
import io.github.qmjy.mapserver.data.DataSourceHandle;
import io.github.qmjy.mapserver.data.DataSourceKind;
import io.github.qmjy.mapserver.data.MapDataSourceFinder;
import io.github.qmjy.mapserver.support.TestDataPath;
import io.github.qmjy.mapserver.util.ResponseMapUtil;
import org.geotools.api.data.DataStore;
import org.geotools.api.data.SimpleFeatureSource;
import org.geotools.api.feature.simple.SimpleFeature;
import org.geotools.api.feature.simple.SimpleFeatureType;
import org.geotools.data.simple.SimpleFeatureIterator;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * OSM-Boundaries 行政区划 GeoJSON 加载链路的看护用例。
 *
 * <p>回归背景：{@code GeoJSONReader} 会随几何类型 / 属性变化重建 SimpleFeatureType，返回的集合中
 * 同时存在多个结构相同但实例不同的 schema；{@code MemoryDataStore} 的 {@code entry(SimpleFeatureType)}
 * 会拒绝第二套实例并静默丢弃后续要素（真实 23050 个要素只剩 77 个），导致
 * {@code initRootNode} 取不到父级要素抛 NPE，应用启动失败。</p>
 *
 * <p>全部夹具在 {@link TempDir} 内构造，不依赖本机路径；真实数据集用例通过 {@code CHILO_DATA_PATH}
 * 注入，缺省时自动跳过。</p>
 */
public class OsmbGeoJsonLoadingTest {

    private static final String POLYGON = "\"type\":\"Polygon\",\"coordinates\":[[[0,0],[10,0],[10,10],[0,10],[0,0]]]";
    private static final String MULTI_POLYGON = "\"type\":\"MultiPolygon\",\"coordinates\":[[[[0,0],[10,0],[10,10],[0,10],[0,0]]]]";

    /**
     * 模拟 OSMB 导出：前半部分是 Polygon + 完整属性，第 3 个要素切到 MultiPolygon，
     * 最后一个要素缺少 name_en / local_name / all_tags，必然触发 GeoJSONReader 重建 schema。
     */
    private static String osmbFixture() {
        return collection(
                feature(100, 2, "", "国", "Country", true, POLYGON),
                feature(200, 4, "100", "省", "Province", true, POLYGON),
                feature(300, 6, "200,100", "市", "City", true, MULTI_POLYGON),
                feature(400, 8, "300,200,100", "区", "District", true, POLYGON),
                feature(500, 8, "300,200,100", "县", null, false, POLYGON));
    }

    /** 要素数量与 SPI DataStore 中的要素数量必须一致，且共用同一个 schema 实例。 */
    @Test
    void evolvingSchemaKeepsEveryFeature(@TempDir Path tempDir) throws IOException {
        Path file = tempDir.resolve("OSMB-China.geojson");
        Files.writeString(file, osmbFixture());

        Optional<DataSourceHandle> found = MapDataSourceFinder.getDataStore(file.toFile());
        assertTrue(found.isPresent(), "OSMB geojson 应由 GeoJSON SPI 工厂认领");
        try (DataSourceHandle handle = found.get()) {
            assertEquals(DataSourceKind.GEOJSON, handle.getKind());
            DataStore store = handle.getDataStore().orElseThrow();
            SimpleFeatureSource source = store.getFeatureSource(store.getTypeNames()[0]);
            assertEquals(5, source.getFeatures().size(), "schema 变化后不得丢弃后续要素");

            Set<SimpleFeatureType> schemas = Collections.newSetFromMap(new IdentityHashMap<>());
            try (SimpleFeatureIterator features = source.getFeatures().features()) {
                while (features.hasNext()) {
                    schemas.add(features.next().getFeatureType());
                }
            }
            assertEquals(1, schemas.size(), "MemoryDataStore 要求所有要素共用同一个 SimpleFeatureType 实例");
            assertEquals(source.getSchema(), schemas.iterator().next());
        }
    }

    /** 启动扫描 source 目录后，行政区划索引与层级树都应完整建立，接口可返回数据。 */
    @Test
    void sourceDirectoryBuildsAdministrativeDivisionTree(@TempDir Path datapath) throws Exception {
        Path source = Files.createDirectories(datapath.resolve("source"));
        Files.writeString(source.resolve("boundaries.geojson"), osmbFixture());

        MapServerDataCenter center = new MapServerDataCenter();
        try {
            DataSourceApplicationRunner runner = new DataSourceApplicationRunner(config(datapath), null, center);
            assertDoesNotThrow(() -> runner.run(null));
            assertTrue(center.isInitialized());
            assertEquals(DataSourceKind.GEOJSON, center.getDataSources().get("boundaries.geojson").getKind());
            assertEquals(5, center.getAdministrativeDivision().size(), "全部要素都应进入行政区划索引");
            assertEquals(Set.of(2, 4, 6, 8), center.getAdministrativeDivisionLevel().keySet());
            assertEquals(1, center.getAdministrativeDivisionLevel().get(2).size(),
                    "admin_level=2 的国家层应存在");
            assertNotNull(center.getSimpleAdminDivision(), "parents 链路应构建出根节点");
            assertEquals(100, center.getSimpleAdminDivision().getId());
            assertEquals("国", center.getSimpleAdminDivision().getName());

            MapServerOsmBController controller = new MapServerOsmBController(center);
            ResponseEntity<Map<String, Object>> response = controller.loadAdministrativeDivision(0, 0, 0);
            assertEquals(HttpStatus.OK, response.getStatusCode());
            assertEquals(ResponseMapUtil.STATUS_OK, response.getBody().get("code"));
            assertNotNull(response.getBody().get("data"));
        } finally {
            center.shutdown();
        }
    }

    /** parents 链中缺个别父级要素时，不应中断启动，也不应让接口抛 NPE。 */
    @Test
    void partialParentsChainIsTolerated(@TempDir Path datapath) throws Exception {
        String json = collection(
                feature(100, 2, "", "国", "Country", true, POLYGON),
                feature(200, 4, "100", "省", "Province", true, POLYGON),
                feature(300, 6, "200,100", "市", "City", true, MULTI_POLYGON),
                feature(777, 8, "999,200,100", "孤区", "Orphan", false, POLYGON));
        Path source = Files.createDirectories(datapath.resolve("source"));
        Files.writeString(source.resolve("partial.geojson"), json);

        MapServerDataCenter center = new MapServerDataCenter();
        try {
            DataSourceApplicationRunner runner = new DataSourceApplicationRunner(config(datapath), null, center);
            assertDoesNotThrow(() -> runner.run(null));
            assertEquals(4, center.getAdministrativeDivision().size());
            assertNotNull(center.getSimpleAdminDivision());
            assertEquals(100, center.getSimpleAdminDivision().getId());
            assertEquals(HttpStatus.OK,
                    new MapServerOsmBController(center).loadAdministrativeDivision(0, 0, 0).getStatusCode());
        } finally {
            center.shutdown();
        }
    }

    /** parents 链全部不完整时允许树为空，但启动与接口都必须优雅降级。 */
    @Test
    void brokenParentsChainDoesNotAbortStartup(@TempDir Path datapath) throws Exception {
        String json = collection(
                feature(100, 2, "999", "国", "Country", true, POLYGON),
                feature(200, 4, "998,999", "省", "Province", true, POLYGON));
        Path source = Files.createDirectories(datapath.resolve("source"));
        Files.writeString(source.resolve("broken.geojson"), json);

        MapServerDataCenter center = new MapServerDataCenter();
        try {
            DataSourceApplicationRunner runner = new DataSourceApplicationRunner(config(datapath), null, center);
            assertDoesNotThrow(() -> runner.run(null));
            assertTrue(center.isInitialized());
            assertEquals(2, center.getAdministrativeDivision().size());
            assertNull(center.getSimpleAdminDivision(), "无完整链路时不应构造出半棵树");

            ResponseEntity<Map<String, Object>> response =
                    new MapServerOsmBController(center).loadAdministrativeDivision(0, 0, 0);
            assertEquals(HttpStatus.OK, response.getStatusCode());
            assertEquals(ResponseMapUtil.STATUS_NOT_FOUND, response.getBody().get("code"));
        } finally {
            center.shutdown();
        }
    }

    /**
     * 真实数据集验收：{@code CHILO_DATA_PATH} 下 OSMB 目录里的任意 geojson，凡带 osm_id 的要素
     * 都必须全部进入索引，且能构建出根节点。本用例直接按文件走 SPI 链路，不依赖启动扫描的
     * 旧版目录兼容；未配置 CHILO_DATA_PATH 时自动跳过。
     */
    @Test
    void realOsmbBoundaryFileIsFullyIndexed() throws IOException {
        Path osmb = TestDataPath.file("OSMB").filter(Files::isDirectory).orElse(null);
        Assumptions.assumeTrue(osmb != null, "未配置 CHILO_DATA_PATH 或 OSMB 目录不存在，跳过真实数据集验收");
        List<Path> files;
        try (Stream<Path> stream = Files.list(osmb)) {
            files = stream.filter(path -> path.getFileName().toString().toLowerCase().endsWith(".geojson"))
                    .filter(Files::isRegularFile).toList();
        }
        Assumptions.assumeTrue(!files.isEmpty(), "OSMB 目录下没有 geojson，跳过真实数据集验收");

        Path file = files.getFirst();
        MapServerDataCenter center = new MapServerDataCenter();
        try {
            DataSourceHandle handle = MapDataSourceFinder.getDataStore(file.toFile()).orElseThrow();
            assertTrue(center.registerDataSource(handle));
            DataStore store = center.getShpDataStores(file.getFileName().toString());
            assertNotNull(store);
            int total = 0;
            int withOsmId = 0;
            try (SimpleFeatureIterator features = store.getFeatureSource(store.getTypeNames()[0])
                    .getFeatures().features()) {
                while (features.hasNext()) {
                    SimpleFeature feature = features.next();
                    total++;
                    if (feature.getAttribute("osm_id") != null) {
                        withOsmId++;
                    }
                }
            }
            Assumptions.assumeTrue(withOsmId > 0, "所选 OSMB 文件不含 osm_id，跳过行政区划验收");

            center.initBoundaryFile(file.toFile());
            assertEquals(withOsmId, center.getAdministrativeDivision().size(),
                    "带 osm_id 的要素应全部进入索引（共 " + total + " 个要素）");
            assertTrue(total > 1, "真实 OSMB 文件应含多个要素");
            assertNotNull(center.getSimpleAdminDivision(), "真实数据应能构建出行政区划根节点");
        } finally {
            center.shutdown();
        }
    }

    private static String collection(String... features) {
        return "{\"type\":\"FeatureCollection\",\"features\":[" + String.join(",", features) + "]}";
    }

    private static String feature(int id, int level, String parents, String name,
                                  String nameEn, boolean rich, String geometry) {
        StringBuilder props = new StringBuilder("\"osm_id\":").append(id)
                .append(",\"admin_level\":").append(level)
                .append(",\"parents\":\"").append(parents).append("\"")
                .append(",\"name\":\"").append(name).append("\"");
        if (rich) {
            props.append(",\"local_name\":\"").append(name).append("\"")
                    .append(",\"name_en\":\"").append(nameEn).append("\"")
                    .append(",\"all_tags\":{\"name\":\"").append(name).append("\"}");
        }
        return "{\"type\":\"Feature\",\"properties\":{" + props + "},\"geometry\":{" + geometry + "}}";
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
