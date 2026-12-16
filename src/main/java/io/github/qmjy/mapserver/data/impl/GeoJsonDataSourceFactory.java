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

package io.github.qmjy.mapserver.data.impl;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import io.github.qmjy.mapserver.data.AbstractMapDataSourceFactory;
import io.github.qmjy.mapserver.data.DataSourceHandle;
import io.github.qmjy.mapserver.data.DataSourceKind;
import org.geotools.api.feature.simple.SimpleFeature;
import org.geotools.api.feature.simple.SimpleFeatureType;
import org.geotools.data.collection.ListFeatureCollection;
import org.geotools.data.geojson.GeoJSONReader;
import org.geotools.data.memory.MemoryDataStore;
import org.geotools.data.simple.SimpleFeatureCollection;
import org.geotools.data.simple.SimpleFeatureIterator;
import org.geotools.feature.simple.SimpleFeatureBuilder;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * GeoJSON 数据源工厂，由 {@code META-INF/services} 注册。
 *
 * <p>GeoTools 33.x 的 {@code gt-geojson-core} 没有提供 {@code DataStoreFactorySpi}，
 * 只提供 {@link GeoJSONReader}（{@code AutoCloseable}）；因此本工厂负责按 Chilo 的
 * SPI 接口认领文件，内部仍完全使用 GeoTools 的类：把 reader 解析出的
 * {@link SimpleFeatureCollection} 交给标准 {@link MemoryDataStore}，向上返回统一的
 * {@link DataSourceHandle}，由数据中心按 {@code DataAccess#dispose()} 约定释放。</p>
 *
 * <p>{@code .geojson} 按后缀认领；{@code .json} 则按 RFC 7946 的顶层 {@code type}
 * 做内容嗅探，避免把 {@code metadata.json} / {@code style.json} 之类的普通 JSON 误当作数据源。</p>
 */
public class GeoJsonDataSourceFactory extends AbstractMapDataSourceFactory {

    private static final Set<String> GEOJSON_TYPES = Set.of(
            "featurecollection", "feature", "point", "multipoint", "linestring",
            "multilinestring", "polygon", "multipolygon", "geometrycollection");

    /** 内容嗅探只读取文件头部，避免扫描阶段把大文件整个读进内存。 */
    private static final int PROBE_BYTES = 8192;

    @Override
    public String getDisplayName() {
        return "GeoJSON";
    }

    @Override
    public String getDescription() {
        return "RFC 7946 GeoJSON (via GeoTools GeoJSONReader / MemoryDataStore)";
    }

    @Override
    public DataSourceKind getKind() {
        return DataSourceKind.GEOJSON;
    }

    @Override
    public String[] getFileExtensions() {
        return new String[]{".geojson", ".json"};
    }

    /**
     * 与 {@code DataAccessFactory#isAvailable()} 同语义：确认运行期依赖齐备。
     */
    @Override
    public boolean isAvailable() {
        try {
            Class.forName("org.geotools.data.geojson.GeoJSONReader");
            Class.forName("org.geotools.data.memory.MemoryDataStore");
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    @Override
    public boolean canProcess(Map<String, ?> params) {
        if (!super.canProcess(params)) {
            return false;
        }
        try {
            File file = fileOf(params);
            // 只有 .json 需要内容识别；.geojson 后缀本身即为格式声明。
            return !file.getName().toLowerCase(Locale.ROOT).endsWith(".json")
                    || looksLikeGeoJson(file);
        } catch (IOException e) {
            return false;
        }
    }

    @Override
    public DataSourceHandle createDataSource(Map<String, ?> params) throws IOException {
        File file = fileOf(params);
        return DataSourceHandle.ofDataStore(getKind(), file, new MemoryDataStore(readFeatures(file)));
    }

    /**
     * 读取要素并归一到同一个 {@link SimpleFeatureType} 实例。
     *
     * <p>OSM-Boundaries 导出的 GeoJSON 中，各要素的可选属性并不一致（例如 {@code name_en}、
     * {@code local_name}、{@code all_tags} 只出现在部分要素上），几何类型也会在 Polygon 与
     * MultiPolygon 之间切换。{@link GeoJSONReader} 遇到新属性或几何类型变化时会重建 schema，
     * 返回的集合里因此可能混有多个结构相同、但实例不同的 featureType。
     * {@link MemoryDataStore} 的 {@code entry(SimpleFeatureType)} 用 {@code FeatureTypes.equals}
     * 校验（含 type id），遇到第二套实例会抛 IOException，而 {@code addFeatureInternal} 只记录
     * FINER 日志并跳过该要素——结果是整份边界文件只剩前几十个要素。</p>
     *
     * <p>按 GeoTools 惯例用 {@link SimpleFeatureBuilder#retype(SimpleFeature, SimpleFeatureBuilder)}
     * 把所有要素重建成集合声明的 schema，再交给 {@link MemoryDataStore}，可保证无要素丢失。</p>
     */
    private static SimpleFeatureCollection readFeatures(File file) throws IOException {
        try (GeoJSONReader reader = new GeoJSONReader(new FileInputStream(file))) {
            SimpleFeatureCollection parsed = reader.getFeatures();
            if (parsed == null) {
                throw new IOException("GeoJSON 未解析出要素集合：" + file.getName());
            }
            SimpleFeatureType schema = parsed.getSchema();
            SimpleFeatureBuilder builder = new SimpleFeatureBuilder(schema);
            List<SimpleFeature> features = new ArrayList<>(parsed.size());
            try (SimpleFeatureIterator iterator = parsed.features()) {
                while (iterator.hasNext()) {
                    features.add(SimpleFeatureBuilder.retype(iterator.next(), builder));
                }
            }
            return new ListFeatureCollection(schema, features);
        }
    }

    /** 用 Jackson 流解析文件头，判断顶层 {@code type} 是否为 GeoJSON 类型。 */
    private static boolean looksLikeGeoJson(File file) {
        byte[] head = new byte[PROBE_BYTES];
        int length;
        try (InputStream in = Files.newInputStream(file.toPath())) {
            length = in.readNBytes(head, 0, PROBE_BYTES);
        } catch (IOException e) {
            return false;
        }
        if (length == 0) {
            return false;
        }
        try (JsonParser parser = new JsonFactory().createParser(Arrays.copyOf(head, length))) {
            int depth = 0;
            while (parser.nextToken() != null) {
                JsonToken token = parser.currentToken();
                if (token == JsonToken.START_OBJECT) {
                    depth++;
                } else if (token == JsonToken.END_OBJECT) {
                    depth--;
                } else if (token == JsonToken.FIELD_NAME && depth == 1
                        && "type".equalsIgnoreCase(parser.currentName())) {
                    return parser.nextToken() == JsonToken.VALUE_STRING
                            && GEOJSON_TYPES.contains(parser.getText().toLowerCase(Locale.ROOT));
                }
            }
            return false;
        } catch (IOException | IllegalArgumentException e) {
            // 头部被截断或不是合法 JSON：交给 createDataSource 决定是否报错，扫描阶段不认领
            return false;
        }
    }
}
