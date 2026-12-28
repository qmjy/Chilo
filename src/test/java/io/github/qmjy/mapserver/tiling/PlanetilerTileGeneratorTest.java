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

import com.google.protobuf.ByteString;
import crosby.binary.Fileformat;
import crosby.binary.Osmformat;
import vector_tile.VectorTileProto;
import io.github.qmjy.mapserver.config.AppConfig;
import org.geotools.api.data.SimpleFeatureStore;
import org.geotools.api.feature.simple.SimpleFeature;
import org.geotools.api.feature.simple.SimpleFeatureType;
import org.geotools.data.DataUtilities;
import org.geotools.data.collection.ListFeatureCollection;
import org.geotools.data.shapefile.ShapefileDataStore;
import org.geotools.data.shapefile.ShapefileDataStoreFactory;
import org.geotools.feature.simple.SimpleFeatureBuilder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.GeometryFactory;

import java.io.ByteArrayInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.Deflater;
import java.util.zip.GZIPInputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 端到端：用 GeoTools 造一个最小 shapefile，交给 Planetiler 切成 OpenMapTiles mbtiles。
 */
public class PlanetilerTileGeneratorTest {

    @Test
    void shapefileBecomesOpenMapTilesMbtiles(@TempDir Path datapath) throws Exception {
        File shp = writeShapefile(datapath);
        TileSource source = TileSourceScanner.scan(datapath.toFile()).stream()
                .filter(item -> "roads".equals(item.name()))
                .findFirst().orElseThrow();

        File output = PlanetilerTileGenerator.generate(source, datapath.toFile(), config(datapath));
        assertEquals(SourceLayout.outputFile(datapath.toFile(), "roads"), output);
        assertTrue(output.length() > 0);
        assertEquals("roads.mbtiles", output.getName());
        assertEquals("tilesets", output.getParentFile().getName());
        assertTrue(shp.isFile());

        Map<String, String> metadata = new LinkedHashMap<>();
        int tileCount = 0;
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + output.getAbsolutePath());
             Statement statement = connection.createStatement()) {
            try (ResultSet rs = statement.executeQuery("SELECT name, value FROM metadata")) {
                while (rs.next()) {
                    metadata.put(rs.getString(1), rs.getString(2));
                }
            }
            try (ResultSet rs = statement.executeQuery("SELECT count(*) FROM tiles")) {
                tileCount = rs.next() ? rs.getInt(1) : 0;
            }
        }
        assertEquals("pbf", metadata.get("format"), "MBTiles 应为 MVT(pbf) 格式");
        assertEquals("Chilo OpenMapTiles", metadata.get("name"));
        assertTrue(tileCount > 0, "应写出瓦片");
        if (metadata.get("json") != null) {
            assertTrue(metadata.get("json").contains("transportation"),
                    "metadata.json 的 vector_layers 应声明 OpenMapTiles 图层");
        }
    }

    /** 没有 .prj 的 shapefile 也要能切（生成器会补 WGS84 lon/lat 轴序）。 */
    @Test
    void shapefileWithoutProjectionStillProducesTiles(@TempDir Path datapath) throws Exception {
        writeShapefile(datapath);
        Files.deleteIfExists(datapath.resolve("source/shapefile/roads.prj"));
        TileSource source = TileSourceScanner.scan(datapath.toFile()).getFirst();
        File output = PlanetilerTileGenerator.generate(source, datapath.toFile(), config(datapath));
        assertTrue(output.isFile() && output.length() > 0);
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + output.getAbsolutePath());
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT count(*) FROM tiles")) {
            assertTrue(rs.next() && rs.getInt(1) > 0, "无投影 shapefile 也应写出瓦片");
        }
    }

    /**
     * OSM PBF 链路端到端：Planetiler 在 osm_pass1 的 {@code checkDiskSpace} 中依赖
     * {@code com.carrotsearch.hppc.Accountable}（HPPC 0.10.0），旧版 0.8.1 会直接抛
     * {@code NoClassDefFoundError} 并使任务卡在 RUNNING，此用例锁定该依赖仲裁。
     */
    @Test
    void osmPbfBecomesOpenMapTilesMbtiles(@TempDir Path datapath) throws Exception {
        writeOsmPbf(datapath);
        TileSource source = TileSourceScanner.scan(datapath.toFile()).stream()
                .filter(item -> "demo".equals(item.name()))
                .findFirst().orElseThrow();
        assertEquals("osm.pbf", source.kind().getFormat());

        File output = PlanetilerTileGenerator.generate(source, datapath.toFile(), config(datapath));
        assertEquals(SourceLayout.outputFile(datapath.toFile(), "demo"), output);
        assertTrue(output.isFile() && output.length() > 0);
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + output.getAbsolutePath());
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT count(*) FROM tiles")) {
            assertTrue(rs.next() && rs.getInt(1) > 0, "OSM PBF 应写出瓦片");
        }
    }

    /**
     * 端到端验证 building 图层的 render_height / render_min_height 在 MVT 瓦片中是数值类型，
     * 而不是字符串：MapLibre 的 fill-extrusion-height / base 只接受数值。
     */
    @Test
    void buildingHeightsAreEncodedAsNumericMvtAttributes(@TempDir Path datapath) throws Exception {
        writeBuildingShapefile(datapath);
        TileSource source = TileSourceScanner.scan(datapath.toFile()).stream()
                .filter(item -> "buildings".equals(item.name()))
                .findFirst().orElseThrow();

        File output = PlanetilerTileGenerator.generate(source, datapath.toFile(), config(datapath, 14));
        Map<String, VectorTileProto.Tile.Value> values = new LinkedHashMap<>();
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + output.getAbsolutePath());
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT tile_data FROM tiles WHERE zoom_level = 14")) {
            assertTrue(rs.next(), "z14 应产出包含建筑物的瓦片");
            VectorTileProto.Tile tile = parseMvtTile(rs.getBytes(1));
            for (VectorTileProto.Tile.Layer layer : tile.getLayersList()) {
                if (!"building".equals(layer.getName())) {
                    continue;
                }
                for (VectorTileProto.Tile.Feature feature : layer.getFeaturesList()) {
                    for (int i = 0; i + 1 < feature.getTagsCount(); i += 2) {
                        String key = layer.getKeys(feature.getTags(i));
                        if ("render_height".equals(key) || "render_min_height".equals(key)) {
                            values.put(key, layer.getValues(feature.getTags(i + 1)));
                        }
                    }
                }
            }
        }
        VectorTileProto.Tile.Value height = values.get("render_height");
        VectorTileProto.Tile.Value minHeight = values.get("render_min_height");
        assertTrue(height != null && (height.hasDoubleValue() || height.hasIntValue()),
                "render_height 必须以 MVT 数值类型编码");
        assertTrue(minHeight != null && (minHeight.hasDoubleValue() || minHeight.hasIntValue()),
                "render_min_height 必须以 MVT 数值类型编码");
        assertEquals(24.0, height.hasDoubleValue() ? height.getDoubleValue() : height.getIntValue(), 1e-9);
        assertEquals(3.0, minHeight.hasDoubleValue() ? minHeight.getDoubleValue() : minHeight.getIntValue(), 1e-9);
    }

    /**
     * Windows 会为运行中的进程持有当前目录句柄：若切片子进程 CWD 落在 Planetiler tmpdir 内，
     * Planetiler.run() 启动时的 FileUtils.delete(tmpDir, ...) 会因共享冲突报
     * "The process cannot access the file because it is being used by another process"。
     */
    @Test
    void childWorkingDirIsOutsidePlanetilerTmpDir(@TempDir Path datapath) {
        File tmpDir = new File(datapath.toFile(), ".planetiler" + File.separator + "china-261226");
        File workingDir = PlanetilerTileGenerator.childWorkingDir(tmpDir);
        assertEquals(datapath.resolve(".planetiler").toFile().getAbsolutePath(), workingDir.getAbsolutePath());
        assertNotEquals(tmpDir.getAbsolutePath(), workingDir.getAbsolutePath());
    }

    /** 手工构造只含一条 highway=primary 道路的最小合法 .osm.pbf。 */
    static File writeOsmPbf(Path datapath) throws Exception {
        Path folder = Files.createDirectories(datapath.resolve("source").resolve("osm.pbf"));
        File file = folder.resolve("demo.osm.pbf").toFile();
        Osmformat.StringTable strings = Osmformat.StringTable.newBuilder()
                .addS(ByteString.EMPTY) // PBF 约定 0 号字符串为空
                .addS(ByteString.copyFromUtf8("highway"))
                .addS(ByteString.copyFromUtf8("primary"))
                .addS(ByteString.copyFromUtf8("name"))
                .addS(ByteString.copyFromUtf8("测试路"))
                .build();
        int granularity = 100; // 100 nanodegrees；Node 的 id/lat/lon 均为相对上一点的增量
        int lat1 = (int) Math.round(30.66 / 1e-7);
        int lon1 = (int) Math.round(104.06 / 1e-7);
        int lat2 = (int) Math.round(30.68 / 1e-7);
        int lon2 = (int) Math.round(104.08 / 1e-7);
        Osmformat.Node n1 = Osmformat.Node.newBuilder()
                .setId(1).setLat(lat1).setLon(lon1).build();
        Osmformat.Node n2 = Osmformat.Node.newBuilder()
                .setId(2).setLat(lat2 - lat1).setLon(lon2 - lon1).build();
        Osmformat.Way road = Osmformat.Way.newBuilder()
                .setId(10)
                .addKeys(1).addVals(2)
                .addKeys(3).addVals(4)
                .addRefs(1).addRefs(1) // Way.refs 为增量编码：1 -> 节点 1，+1 -> 节点 2
                .build();
        Osmformat.PrimitiveBlock block = Osmformat.PrimitiveBlock.newBuilder()
                .setStringtable(strings)
                .setGranularity(granularity)
                .addPrimitivegroup(Osmformat.PrimitiveGroup.newBuilder().addNodes(n1).addNodes(n2).build().toByteString())
                .addPrimitivegroup(Osmformat.PrimitiveGroup.newBuilder().addWays(road).build().toByteString())
                .build();
        Osmformat.HeaderBlock header = Osmformat.HeaderBlock.newBuilder()
                .addRequiredFeatures("OsmSchema-V0.6")
                .build();
        try (DataOutputStream out = new DataOutputStream(Files.newOutputStream(file.toPath()))) {
            writePbfBlob(out, "OSMHeader", header.toByteArray());
            writePbfBlob(out, "OSMData", block.toByteArray());
        }
        return file;
    }

    private static void writePbfBlob(OutputStream out, String type, byte[] raw) throws IOException {
        byte[] compressed;
        Deflater deflater = new Deflater();
        try {
            deflater.setInput(raw);
            deflater.finish();
            compressed = new byte[raw.length + 1024];
            int size = deflater.deflate(compressed);
            compressed = java.util.Arrays.copyOf(compressed, size);
        } finally {
            deflater.end();
        }
        Fileformat.Blob blob = Fileformat.Blob.newBuilder()
                .setRawSize(raw.length)
                .setZlibData(ByteString.copyFrom(compressed))
                .build();
        byte[] blobBytes = blob.toByteArray();
        Fileformat.BlobHeader header = Fileformat.BlobHeader.newBuilder()
                .setType(type)
                .setDatasize(blobBytes.length)
                .build();
        out.write(java.nio.ByteBuffer.allocate(4).putInt(header.getSerializedSize()).array());
        header.writeTo(out);
        out.write(blobBytes);
    }

    private static File writeShapefile(Path datapath) throws Exception {
        Path folder = Files.createDirectories(datapath.resolve("source").resolve("shapefile"));
        File file = folder.resolve("roads.shp").toFile();
        Map<String, Object> params = new HashMap<>();
        params.put(ShapefileDataStoreFactory.URLP.key, file.toURI().toURL());
        params.put(ShapefileDataStoreFactory.CREATE_SPATIAL_INDEX.key, Boolean.FALSE);
        ShapefileDataStoreFactory factory = new ShapefileDataStoreFactory();
        ShapefileDataStore store = (ShapefileDataStore) factory.createNewDataStore(params);
        try {
            store.createSchema(DataUtilities.createType("roads",
                    "the_geom:LineString:srid=4326,fclass:String,name:String"));
            // 用 store 回读出来的 schema 建要素，保证默认几何属性名与 shapefile 一致
            SimpleFeatureType type = store.getFeatureSource(store.getTypeNames()[0]).getSchema();
            GeometryFactory geometry = new GeometryFactory();
            SimpleFeatureBuilder builder = new SimpleFeatureBuilder(type);
            List<SimpleFeature> features = new ArrayList<>();
            builder.add(geometry.createLineString(new Coordinate[]{
                    new Coordinate(104.06, 30.66), new Coordinate(104.08, 30.68)}));
            builder.add("primary");
            builder.add("人民路");
            features.add(builder.buildFeature("roads.1"));
            SimpleFeatureStore featureStore = (SimpleFeatureStore) store.getFeatureSource(store.getTypeNames()[0]);
            featureStore.addFeatures(new ListFeatureCollection(type, features));
        } finally {
            store.dispose();
        }
        // 显式写入 lon/lat 轴序的 .prj，避免 GeoTools 默认 EPSG:4326 的 lat/lon 轴序导致坐标互换
        Files.writeString(folder.resolve("roads.prj"), """
                GEOGCS["WGS 84",DATUM["WGS_1984",SPHEROID["WGS 84",6378137,298.257223563]],
                PRIMEM["Greenwich",0],UNIT["degree",0.0174532925199433],
                AXIS["Longitude",EAST],AXIS["Latitude",NORTH],AUTHORITY["EPSG","4326"]]
                """);
        return file;
    }

    private static VectorTileProto.Tile parseMvtTile(byte[] raw) throws IOException {
        byte[] bytes = raw;
        if (raw.length >= 2 && (raw[0] & 0xff) == 0x1f && (raw[1] & 0xff) == 0x8b) {
            try (GZIPInputStream gzip = new GZIPInputStream(new ByteArrayInputStream(raw))) {
                bytes = gzip.readAllBytes();
            }
        }
        return VectorTileProto.Tile.parseFrom(bytes);
    }

    private static File writeBuildingShapefile(Path datapath) throws Exception {
        Path folder = Files.createDirectories(datapath.resolve("source").resolve("shapefile"));
        File file = folder.resolve("buildings.shp").toFile();
        Map<String, Object> params = new HashMap<>();
        params.put(ShapefileDataStoreFactory.URLP.key, file.toURI().toURL());
        params.put(ShapefileDataStoreFactory.CREATE_SPATIAL_INDEX.key, Boolean.FALSE);
        ShapefileDataStoreFactory factory = new ShapefileDataStoreFactory();
        ShapefileDataStore store = (ShapefileDataStore) factory.createNewDataStore(params);
        try {
            store.createSchema(DataUtilities.createType("buildings",
                    "the_geom:Polygon:srid=4326,fclass:String,height:String,min_height:String"));
            SimpleFeatureType type = store.getFeatureSource(store.getTypeNames()[0]).getSchema();
            GeometryFactory geometry = new GeometryFactory();
            SimpleFeatureBuilder builder = new SimpleFeatureBuilder(type);
            List<SimpleFeature> features = new ArrayList<>();
            builder.add(geometry.createPolygon(new Coordinate[]{
                    new Coordinate(104.0600, 30.6600), new Coordinate(104.0620, 30.6600),
                    new Coordinate(104.0620, 30.6620), new Coordinate(104.0600, 30.6620),
                    new Coordinate(104.0600, 30.6600)}));
            builder.add("building");
            builder.add("24");
            builder.add("3");
            features.add(builder.buildFeature("buildings.1"));
            SimpleFeatureStore featureStore = (SimpleFeatureStore) store.getFeatureSource(store.getTypeNames()[0]);
            featureStore.addFeatures(new ListFeatureCollection(type, features));
        } finally {
            store.dispose();
        }
        Files.writeString(folder.resolve("buildings.prj"), """
                GEOGCS["WGS 84",DATUM["WGS_1984",SPHEROID["WGS 84",6378137,298.257223563]],
                PRIMEM["Greenwich",0],UNIT["degree",0.0174532925199433],
                AXIS["Longitude",EAST],AXIS["Latitude",NORTH],AUTHORITY["EPSG","4326"]]
                """);
        return file;
    }

    static AppConfig config(Path datapath) throws Exception {
        return config(datapath, 10);
    }

    static AppConfig config(Path datapath, int maxzoom) throws Exception {
        Constructor<AppConfig> constructor = AppConfig.class.getDeclaredConstructor();
        constructor.setAccessible(true);
        AppConfig config = constructor.newInstance();
        for (Map.Entry<String, Object> entry : Map.<String, Object>of(
                "dataPath", datapath.toString(), "tilegenMinzoom", 0, "tilegenMaxzoom", maxzoom,
                "tilegenThreads", 1).entrySet()) {
            Field field = AppConfig.class.getDeclaredField(entry.getKey());
            field.setAccessible(true);
            field.set(config, entry.getValue());
        }
        return config;
    }
}
