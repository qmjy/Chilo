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

import java.util.ArrayList;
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
        // 与 tilemaker GetPOIRank 一致：poiClasses 无映射时 class=OSM 键，subclass=标签值
        assertEquals("amenity", attrs.get("class"));
        assertEquals("restaurant", attrs.get("subclass"));
        assertEquals(25, attrs.get("rank"));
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

    @Test
    void buildingAlwaysHasNumericRenderHeights() {
        Map<String, Object> attrs = buildingAttrs(osmPolygon(Map.of("building", "yes")));
        assertEquals(3.66, ((Number) attrs.get("render_height")).doubleValue(), 1e-9);
        assertEquals(0.0, ((Number) attrs.get("render_min_height")).doubleValue(), 1e-9);
        assertFalse(attrs.containsKey("hide_3d"));

        Map<String, Object> hidden = buildingAttrs(osmPolygon(Map.of("building", "yes", "hide_3d", "yes")));
        assertEquals(Boolean.TRUE, hidden.get("hide_3d"));
    }

    @Test
    void buildingHeightsFollowTilemakerPrecedenceAndFixUpsideDown() {
        Map<String, Object> explicit = buildingAttrs(osmPolygon(Map.of(
                "building", "yes", "height", "30", "min_height", "5",
                "building:levels", "4", "building:min_level", "2")));
        assertEquals(30.0, ((Number) explicit.get("render_height")).doubleValue(), 1e-9);
        assertEquals(5.0, ((Number) explicit.get("render_min_height")).doubleValue(), 1e-9);

        Map<String, Object> byLevels = buildingAttrs(osmPolygon(Map.of(
                "building", "residential", "building:levels", "4", "building:min_level", "2")));
        assertEquals(4 * 3.66, ((Number) byLevels.get("render_height")).doubleValue(), 1e-9);
        assertEquals(2 * 3.66, ((Number) byLevels.get("render_min_height")).doubleValue(), 1e-9);

        Map<String, Object> upsideDown = buildingAttrs(osmPolygon(Map.of(
                "building", "yes", "height", "10", "min_height", "20")));
        assertEquals(30.0, ((Number) upsideDown.get("render_height")).doubleValue(), 1e-9);
        assertEquals(20.0, ((Number) upsideDown.get("render_min_height")).doubleValue(), 1e-9);

        Map<String, Object> units = buildingAttrs(osmPolygon(Map.of(
                "building", "yes", "height", "15 m", "min_height", "50ft")));
        assertEquals(15.0 + 50 * 0.3048, ((Number) units.get("render_height")).doubleValue(), 1e-9);
        assertEquals(50 * 0.3048, ((Number) units.get("render_min_height")).doubleValue(), 1e-9);
    }

    @Test
    void aerowayBuildingsAndDamEmitBuildingLayer() {
        Map<String, Object> terminal = buildingAttrs(osmPolygon(Map.of("aeroway", "terminal")));
        assertEquals(3.66, ((Number) terminal.get("render_height")).doubleValue(), 1e-9);
        assertEquals(0.0, ((Number) terminal.get("render_min_height")).doubleValue(), 1e-9);

        Map<String, Object> dam = buildingAttrs(osmPolygon(Map.of("waterway", "dam", "height", "12")));
        assertEquals(12.0, ((Number) dam.get("render_height")).doubleValue(), 1e-9);
    }

    @Test
    void customVectorBuildingsNormalizeHeightColumnsToNumericAttributes() {
        Map<String, Object> upper = buildingAttrs(SimpleFeature.create(polygon(),
                Map.of("FCLASS", "building", "HEIGHT", "25", "BUILDING:LEVELS", "6"),
                OpenMapTilesProfile.SHAPEFILE_SOURCE, "buildings", 1));
        assertEquals(25.0, ((Number) upper.get("render_height")).doubleValue(), 1e-9);
        assertEquals(0.0, ((Number) upper.get("render_min_height")).doubleValue(), 1e-9);

        Map<String, Object> precomputed = buildingAttrs(SimpleFeature.create(polygon(),
                Map.of("fclass", "building", "render_height", "18", "render_min_height", "3"),
                OpenMapTilesProfile.GPKG_SOURCE, "buildings", 1));
        assertEquals(18.0, ((Number) precomputed.get("render_height")).doubleValue(), 1e-9);
        assertEquals(3.0, ((Number) precomputed.get("render_min_height")).doubleValue(), 1e-9);
    }

    private static SourceFeature osmPoint(Map<String, Object> tags) {
        Geometry point = GEOMETRY.createPoint(new Coordinate(104.06, 30.66));
        return SimpleFeature.create(point, tags, OpenMapTilesProfile.OSM_SOURCE, null, 1);
    }

    private static SourceFeature osmPolygon(Map<String, Object> tags) {
        return SimpleFeature.create(polygon(), tags, OpenMapTilesProfile.OSM_SOURCE, null, 1);
    }

    private static Geometry polygon() {
        return GEOMETRY.createPolygon(new Coordinate[]{
                new Coordinate(104.06, 30.66), new Coordinate(104.08, 30.66),
                new Coordinate(104.08, 30.68), new Coordinate(104.06, 30.68),
                new Coordinate(104.06, 30.66)});
    }

    private static Map<String, Object> buildingAttrs(SourceFeature feature) {
        FeatureCollector features = emit(feature);
        List<FeatureCollector.Feature> list = new ArrayList<>();
        features.iterator().forEachRemaining(list::add);
        return list.stream()
                .filter(item -> OpenMapTilesProfile.LAYER_BUILDING.equals(item.getLayer()))
                .findFirst().orElseThrow()
                .getAttrsAtZoom(14);
    }

    private static FeatureCollector emit(SourceFeature feature) {
        Stats stats = Stats.inMemory();
        FeatureCollector.Factory factory = new FeatureCollector.Factory(PlanetilerConfig.defaults(), stats);
        FeatureCollector features = factory.get(feature);
        PROFILE.processFeature(feature, features);
        return features;
    }
}
