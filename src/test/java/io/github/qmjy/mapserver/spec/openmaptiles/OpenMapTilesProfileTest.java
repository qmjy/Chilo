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

package io.github.qmjy.mapserver.spec.openmaptiles;

import com.onthegomap.planetiler.FeatureCollector;
import com.onthegomap.planetiler.config.PlanetilerConfig;
import com.onthegomap.planetiler.reader.SimpleFeature;
import com.onthegomap.planetiler.reader.SourceFeature;
import com.onthegomap.planetiler.stats.Stats;
import org.junit.jupiter.api.Test;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryFactory;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 约束 OpenMapTiles Profile 的要素数量与属性集合：
 * 避免 OSM 节点兜底成 place 点导致 OOM 与瓦片膨胀。
 */
public class OpenMapTilesProfileTest {

    private static final GeometryFactory GEOMETRY = new GeometryFactory();
    private static final OpenMapTilesProfile PROFILE = new OpenMapTilesProfile();

    @Test
    void osmNodesWithoutOpenMapTilesSemanticsAreIgnored() {
        // 无标签、或者只有无关标签的 OSM 节点都不应输出要素
        assertFalse(emit(osmPoint(Map.of())).iterator().hasNext());
        assertFalse(emit(osmPoint(Map.of("created_by", "JOSM", "source:ref", "xyz"))).iterator().hasNext());
    }

    @Test
    void osmSemanticFeatureOnlyKeepsStandardNameTags() {
        Map<String, Object> tags = new LinkedHashMap<>();
        tags.put("amenity", "restaurant");
        tags.put("name", "川菜馆");
        tags.put("name:en", "Sichuan Restaurant");
        tags.put("name:zh", "川菜馆");
        tags.put("name:fr", "Restaurant Sichuanais");
        tags.put("name:ja", "四川料理");
        FeatureCollector features = emit(osmPoint(tags));
        List<FeatureCollector.Feature> list = new java.util.ArrayList<>();
        features.iterator().forEachRemaining(list::add);
        assertEquals(1, list.size());
        Map<String, Object> attrs = list.getFirst().getAttrsAtZoom(14);
        assertEquals("restaurant", attrs.get("class"));
        assertEquals("川菜馆", attrs.get("name"));
        assertEquals("Sichuan Restaurant", attrs.get("name_en"));
        assertEquals("川菜馆", attrs.get("name:zh"));
        assertFalse(attrs.containsKey("name:fr"), "非规范语言标签不应写入瓦片");
        assertFalse(attrs.containsKey("name:ja"), "非规范语言标签不应写入瓦片");
    }

    @Test
    void customVectorDataStillFallsBackToRenderableLayer() {
        SourceFeature point = SimpleFeature.create(
                GEOMETRY.createPoint(new Coordinate(104.06, 30.66)),
                Map.of("fclass", "custom_poi", "name", "自定义点"),
                OpenMapTilesProfile.SHAPEFILE_SOURCE, null, 1);
        FeatureCollector features = emit(point);
        assertTrue(features.iterator().hasNext());
        assertEquals(OpenMapTilesProfile.LAYER_PLACE, features.iterator().next().getLayer());
    }

    private static SourceFeature osmPoint(Map<String, Object> tags) {
        Geometry point = GEOMETRY.createPoint(new Coordinate(104.06, 30.66));
        return SimpleFeature.create(point, tags, OpenMapTilesProfile.OSM_SOURCE, null, 1);
    }

    private static FeatureCollector emit(SourceFeature feature) {
        Stats stats = Stats.inMemory();
        FeatureCollector.Factory factory = new FeatureCollector.Factory(PlanetilerConfig.defaults(), stats);
        FeatureCollector features = factory.get(feature);
        PROFILE.processFeature(feature, features);
        return features;
    }
}
