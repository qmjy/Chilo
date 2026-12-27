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

package io.github.qmjy.mapserver.tiling;

import com.onthegomap.planetiler.FeatureCollector;
import com.onthegomap.planetiler.config.PlanetilerConfig;
import com.onthegomap.planetiler.reader.SimpleFeature;
import com.onthegomap.planetiler.reader.SourceFeature;
import com.onthegomap.planetiler.stats.Stats;
import io.github.qmjy.mapserver.data.DataSourceKind;
import io.github.qmjy.mapserver.spec.openmaptiles.OpenMapTilesProfile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryFactory;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * source 目录扫描、同名 mbtiles 输出规则与 OpenMapTiles 图层映射的看护用例。
 */
public class TileGenerationScanTest {

    private static final GeometryFactory GEOMETRY = new GeometryFactory();

    @Test
    void baseNameOnlySwapsExtension() {
        assertEquals("Chengdu", SourceLayout.baseName("Chengdu.osm.pbf"));
        assertEquals("roads", SourceLayout.baseName("roads.shp"));
        assertEquals("city", SourceLayout.baseName("city.gpkg"));
        assertEquals("world", SourceLayout.baseName("world.mbtiles"));
        assertEquals("custom", SourceLayout.baseName("custom.xyz"));
    }

    @Test
    void scansSourceFolderAndNamesOutputs(@TempDir Path datapath) throws IOException {
        Files.createDirectories(datapath.resolve("source/osm.pbf"));
        Files.createDirectories(datapath.resolve("source/gpkg"));
        Files.createDirectories(datapath.resolve("source/shapefile/chengdu"));
        Files.writeString(datapath.resolve("source/osm.pbf/Chengdu.osm.pbf"), "fake");
        Files.writeString(datapath.resolve("source/gpkg/city.gpkg"), "fake");
        Files.writeString(datapath.resolve("source/shapefile/roads.shp"), "fake");
        Files.writeString(datapath.resolve("source/shapefile/roads.dbf"), "fake");
        Files.writeString(datapath.resolve("source/shapefile/chengdu/a.shp"), "fake");
        Files.writeString(datapath.resolve("source/shapefile/chengdu/b.shp"), "fake");
        // 不在 source 下、或没有 SPI 工厂认领的文件不参与切片
        Files.writeString(datapath.resolve("source/unknown.xyz"), "fake");

        List<TileSource> sources = TileSourceScanner.scan(datapath.toFile());
        Map<String, TileSource> byName = new LinkedHashMap<>();
        sources.forEach(source -> byName.put(source.name(), source));
        assertEquals(java.util.Set.of("Chengdu", "city", "roads", "chengdu"), byName.keySet());
        assertEquals(DataSourceKind.OSM_PBF, byName.get("Chengdu").kind());
        assertEquals(DataSourceKind.GPKG, byName.get("city").kind());
        assertEquals(DataSourceKind.SHAPEFILE, byName.get("roads").kind());
        assertEquals(2, byName.get("chengdu").files().size(), "成套 shapefile 目录应作为一个数据集");

        for (TileSource source : sources) {
            assertEquals(SourceLayout.outputFile(datapath.toFile(), source.name()), source.output(datapath.toFile()));
            assertTrue(source.output(datapath.toFile()).getName().endsWith(".mbtiles"));
            assertEquals("tilesets", source.output(datapath.toFile()).getParentFile().getName());
        }
        assertTrue(SourceLayout.scanRoots(datapath.toFile()).contains(
                SourceLayout.sourceTypeDirectory(datapath.toFile(), SourceLayout.OSM_PBF_FOLDER)));
        assertTrue(SourceLayout.scanRoots(datapath.toFile()).contains(
                datapath.resolve("source/shapefile/chengdu").toFile()));
    }

    /** 旧版直接放在 datapath 下的格式目录不再进入扫描根，tilesets 产物目录仍要扫描。 */
    @Test
    void legacyFoldersAreNotScanRoots(@TempDir Path datapath) throws IOException {
        Files.createDirectories(datapath.resolve("source"));
        Files.createDirectories(datapath.resolve("tilesets"));
        for (String legacy : List.of("osm.pbf", "shapefile", "gpkg", "geojson", "OSMB")) {
            Files.createDirectories(datapath.resolve(legacy));
        }
        List<File> roots = SourceLayout.scanRoots(datapath.toFile());
        assertTrue(roots.contains(SourceLayout.sourceDirectory(datapath.toFile())));
        assertTrue(roots.contains(SourceLayout.tilesetsDirectory(datapath.toFile())));
        for (String legacy : List.of("osm.pbf", "shapefile", "gpkg", "geojson", "OSMB")) {
            assertFalse(roots.contains(datapath.resolve(legacy).toFile()), legacy + " 不应再作为扫描根");
        }
    }

    @Test
    void osmWayIsMappedToOpenMapTilesLayers() {
        Map<String, Object> tags = new LinkedHashMap<>();
        tags.put("highway", "primary");
        tags.put("name", "人民路");
        tags.put("bridge", "yes");
        SourceFeature feature = SimpleFeature.create(line(), tags, OpenMapTilesProfile.OSM_SOURCE, null, 1);

        List<FeatureCollector.Feature> outputs = collect(feature);
        List<String> layers = outputs.stream().map(FeatureCollector.Feature::getLayer).toList();
        assertTrue(layers.contains(OpenMapTilesProfile.LAYER_TRANSPORTATION));
        assertTrue(layers.contains(OpenMapTilesProfile.LAYER_TRANSPORTATION_NAME));

        FeatureCollector.Feature road = outputs.stream()
                .filter(item -> OpenMapTilesProfile.LAYER_TRANSPORTATION.equals(item.getLayer()))
                .findFirst().orElseThrow();
        assertEquals("primary", road.getAttrsAtZoom(14).get("class"));
        assertEquals("bridge", road.getAttrsAtZoom(14).get("brunnel"));
    }

    @Test
    void shapefileFclassIsNormalizedIntoSameSchema() {
        Map<String, Object> tags = new LinkedHashMap<>();
        tags.put("FCLASS", "river");
        tags.put("NAME", "锦江");
        SourceFeature feature = SimpleFeature.create(line(), tags,
                OpenMapTilesProfile.SHAPEFILE_SOURCE, "waterways", 2);

        Map<String, Object> normalized = OpenMapTilesProfile.normalize(feature);
        assertEquals("river", normalized.get("waterway"));
        assertEquals("waterways", normalized.get("subclass"));

        List<FeatureCollector.Feature> outputs = collect(feature);
        assertTrue(outputs.stream().anyMatch(item -> OpenMapTilesProfile.LAYER_WATERWAY.equals(item.getLayer())));
        FeatureCollector.Feature river = outputs.stream()
                .filter(item -> OpenMapTilesProfile.LAYER_WATERWAY.equals(item.getLayer()))
                .findFirst().orElseThrow();
        assertEquals("river", river.getAttrsAtZoom(14).get("class"));
    }

    @Test
    void unknownVectorDataStillGetsAFallbackLayer() {
        SourceFeature feature = SimpleFeature.create(polygon(), Map.of("code", "A1"),
                OpenMapTilesProfile.GPKG_SOURCE, "parcels", 3);
        List<FeatureCollector.Feature> outputs = collect(feature);
        assertTrue(outputs.stream().anyMatch(item -> OpenMapTilesProfile.LAYER_LANDUSE.equals(item.getLayer())));
        assertTrue(OpenMapTilesProfile.LAYERS.contains(OpenMapTilesProfile.LAYER_BUILDING));
    }

    private static List<FeatureCollector.Feature> collect(SourceFeature feature) {
        FeatureCollector collector = new FeatureCollector.Factory(PlanetilerConfig.defaults(), Stats.inMemory())
                .get(feature);
        new OpenMapTilesProfile().processFeature(feature, collector);
        List<FeatureCollector.Feature> result = new ArrayList<>();
        collector.forEach(result::add);
        return result;
    }

    private static Geometry line() {
        return GEOMETRY.createLineString(new Coordinate[]{
                new Coordinate(104.06, 30.66), new Coordinate(104.08, 30.68)});
    }

    private static Geometry polygon() {
        return GEOMETRY.createPolygon(new Coordinate[]{
                new Coordinate(104.06, 30.66), new Coordinate(104.08, 30.66),
                new Coordinate(104.08, 30.68), new Coordinate(104.06, 30.68),
                new Coordinate(104.06, 30.66)});
    }
}
