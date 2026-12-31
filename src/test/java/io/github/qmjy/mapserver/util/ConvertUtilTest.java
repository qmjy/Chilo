/*
 * Copyright (c) 2024 QMJY.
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

package io.github.qmjy.mapserver.util;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.qmjy.mapserver.support.TestDataPath;
import org.geotools.api.feature.simple.SimpleFeature;
import org.geotools.api.feature.simple.SimpleFeatureType;
import org.geotools.data.geojson.GeoJSONReader;
import org.geotools.data.simple.SimpleFeatureIterator;
import org.geotools.feature.DefaultFeatureCollection;
import org.geotools.feature.FeatureCollection;
import org.geotools.feature.simple.SimpleFeatureImpl;
import org.geotools.feature.simple.SimpleFeatureTypeBuilder;
import org.geotools.filter.identity.FeatureIdImpl;
import org.geotools.geojson.feature.FeatureJSON;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.locationtech.jts.geom.Geometry;
import org.springframework.boot.json.BasicJsonParser;

import java.io.FileInputStream;
import java.io.IOException;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * 行政区划 GeoJSON 合并用例（江西省：-913109）。
 *
 * <p>所有输入/输出路径由全局参数 {@code CHILO_DATA_PATH} 与测试配置解析，仓库中不保留任何
 * 本机绝对路径或用户名；数据不存在时自动跳过。</p>
 */
public class ConvertUtilTest {

    private Path osmbFile() {
        return TestDataPath.file("OSMB", config("osmb.file", "OSMB-China.geojson")).orElse(null);
    }

    private Path originFile() {
        return TestDataPath.file(config("origin.file", "xingguo.json")).orElse(null);
    }

    private Path targetFile() {
        return TestDataPath.file("temp", config("output.file", "OSMB-China-JiangXi.geojson")).orElse(null);
    }

    private static String config(String key, String fallback) {
        return Objects.requireNonNullElse(TestDataPath.config(key), fallback);
    }

    @Test
    public void convert() throws IOException {
        Assumptions.assumeTrue(TestDataPath.isConfigured(), "未配置 CHILO_DATA_PATH，跳过数据转换用例");
        Path osmb = osmbFile();
        Path origin = originFile();
        Path target = targetFile();
        Assumptions.assumeTrue(TestDataPath.isRegularFile(osmb) && TestDataPath.isRegularFile(origin),
                "缺少行政区划输入数据，跳过数据转换用例");

        List<SimpleFeature> originFeatures = getChildrenAndParents(-913109, osmb);

        String json = Files.readString(origin);
        List<Object> objects = new BasicJsonParser().parseList(json);
        List<SimpleFeature> features = getSimpleFeatures(objects);

        features.addAll(originFeatures);

        FeatureJSON featureJson = new FeatureJSON();
        StringWriter stringWriter = new StringWriter();
        featureJson.writeFeatureCollection(getFeatures(features), stringWriter);

        Files.createDirectories(target.getParent());
        Files.writeString(target, stringWriter.toString());
    }

    private FeatureCollection<SimpleFeatureType, SimpleFeature> getFeatures(List<SimpleFeature> features) {
        DefaultFeatureCollection featureCollection = new DefaultFeatureCollection("internal", null);
        featureCollection.addAll(features);
        return featureCollection;
    }


    private List<SimpleFeature> getSimpleFeatures(List<Object> objects) {
        int i = 10000;

        SimpleFeatureTypeBuilder ftb = new SimpleFeatureTypeBuilder();
        ftb.setName("feature");
        ftb.add("admin_level", Integer.class);
        ftb.add("osm_id", Integer.class);
        ftb.add("parents", String.class);
        ftb.add("geometry", Geometry.class);
        ftb.add("local_name", String.class);
        ftb.add("name_en", String.class);
        ftb.add("name", String.class);
        ftb.add("boundary", String.class);
        SimpleFeatureType ft = ftb.buildFeatureType();

        List<SimpleFeature> list = new ArrayList<>();
        for (Object object : objects) {
            if (object instanceof LinkedHashMap<?, ?> map) {
                Optional<Geometry> geometryOptional = getGeometry((Map) map.get("areainfo"));
                if (geometryOptional.isPresent()) {
                    list.add(new SimpleFeatureImpl(new Object[]{7, i++, "-3180943,-3180745,-913109,-270056", geometryOptional.get(), map.get("areaname"), "", map.get("areaname"), "boundary"}, ft, new FeatureIdImpl(String.valueOf(i++)), false));
                }
            }
        }
        return list;
    }

    private Optional<Geometry> getGeometry(Map<String, Object> areaInfo) {
        ObjectMapper mapper = new ObjectMapper();
        try {
            String geoJson = mapper.writeValueAsString(areaInfo);
            return GeometryUtils.toGeometryFromGeojson(geoJson);
        } catch (JsonProcessingException e) {
            return Optional.empty();
        }
    }


    private List<SimpleFeature> getChildrenAndParents(Integer root, Path osmb) throws IOException {
        List<SimpleFeature> dataList = new ArrayList<>();

        for (SimpleFeature feature : readFeatures(osmb)) {
            if (feature.getAttribute("parents") != null && feature.getAttribute("parents").toString().contains(String.valueOf(root))) {
                dataList.add(feature);
                continue;
            }

            if (feature.getAttribute("osm_id").toString().equals(String.valueOf(root))) {
                dataList.add(feature);
                dataList.addAll(getParents(feature.getAttribute("parents").toString(), osmb));
            }
        }
        return dataList;
    }

    private List<SimpleFeature> getParents(String parents, Path osmb) throws IOException {
        List<String> list = Arrays.asList(parents.split(","));
        List<SimpleFeature> objects = new ArrayList<>();

        for (SimpleFeature feature : readFeatures(osmb)) {
            if (list.contains(feature.getAttribute("osm_id").toString())) {
                objects.add(feature);
            }
        }
        return objects;
    }

    /** GeoTools 约定：GeoJSONReader 与 SimpleFeatureIterator 都必须在 try-with-resources 中关闭。 */
    private List<SimpleFeature> readFeatures(Path osmb) throws IOException {
        List<SimpleFeature> features = new ArrayList<>();
        try (GeoJSONReader reader = new GeoJSONReader(new FileInputStream(osmb.toFile()));
             SimpleFeatureIterator iterator = reader.getFeatures().features()) {
            while (iterator.hasNext()) {
                features.add(iterator.next());
            }
        }
        return features;
    }
}
