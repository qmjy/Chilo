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

package io.github.qmjy.mapserver.tilepkg;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.w3c.dom.Document;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.zip.ZipEntry;

/**
 * 解析 tile package 的元数据。
 *
 * <p>按 Esri/tile-package-spec 与 Esri/raster-tiles-compactcache 的约定，元数据可能来自：</p>
 * <ul>
 *     <li>{@code root.json}：tpkx 的规范描述文件，或 vtpk 的 {@code p12/root.json}</li>
 *     <li>{@code conf.xml} / {@code conf.cdi}：ArcGIS compact cache 的切片方案与范围</li>
 *     <li>{@code servicedescriptions/mapserver/mapserver.json}：ArcGIS Pro 生成的补充描述</li>
 * </ul>
 * 解析优先级为 root.json &gt; conf.xml，mapserver.json 仅在缺少 conf.xml 时用于补位。
 */
public final class TilePackageParser {

    private static final Logger LOGGER = LoggerFactory.getLogger(TilePackageParser.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String[] ROOT_JSON_PATHS = {"p12/root.json", "root.json", "p12/resources/info/root.json"};

    private TilePackageParser() {
    }

    public static TilePackageMetadata parse(TilePackageArchive archive, boolean vector) throws IOException {
        TilePackageMetadata metadata = new TilePackageMetadata();
        metadata.setName(baseName(archive.file().getName()));
        metadata.setVector(vector);
        if (vector) {
            metadata.setTileFormat("pbf");
        }

        ZipEntry confXml = archive.findBySuffix("/conf.xml");
        ZipEntry confCdi = archive.findBySuffix("/conf.cdi");
        ZipEntry mapserver = archive.findBySuffix("/mapserver.json");
        ZipEntry rootJson = findRootJson(archive);

        if (confXml != null) {
            parseConfXml(metadata, archive.read(confXml));
        }
        if (confCdi != null) {
            parseConfCdi(metadata, archive.read(confCdi));
        }
        if (confXml == null && mapserver != null) {
            parseServiceDescription(metadata, archive.read(mapserver));
        }
        if (rootJson != null) {
            parseRootJson(metadata, archive.read(rootJson));
        }

        if (metadata.getStorage() == TilePackageStorage.UNKNOWN) {
            metadata.setStorage(detectStorage(archive));
        }
        if (metadata.getPacketSize() <= 0) {
            metadata.setPacketSize(128);
        }
        // conf.xml / root.json 声明的 LOD 只是切片方案，实际切了哪些层要看 bundle 索引。
        // 用真实层级覆盖，避免 TileJSON 把预览页带到没有瓦片的 z0 或超出数据的 z22。
        TilePackageLevels.Range realLevels = TilePackageLevels.detect(archive, metadata.getPacketSize());
        if (realLevels != null) {
            metadata.setMinZoom(realLevels.minZoom());
            metadata.setMaxZoom(realLevels.maxZoom());
        } else if (metadata.getMaxZoom() < metadata.getMinZoom()) {
            metadata.setMaxZoom(metadata.getMinZoom());
        }
        if (metadata.getExtent() == null) {
            metadata.setWgs84Bounds(new float[]{-180f, -85.0511f, 180f, 85.0511f});
        } else {
            metadata.setWgs84Bounds(TilePackageCrs.toWgs84Bounds(metadata.getExtent(), metadata.getExtentCrs()));
        }
        return metadata;
    }

    private static ZipEntry findRootJson(TilePackageArchive archive) {
        for (String path : ROOT_JSON_PATHS) {
            ZipEntry entry = archive.entry(path);
            if (entry != null) {
                return entry;
            }
        }
        for (ZipEntry entry : archive.findAllBySuffix("/root.json")) {
            String lower = entry.getName().toLowerCase(Locale.ROOT);
            if (!lower.contains("/resources/") && !lower.contains("tilemap") && !lower.contains("/styles/")) {
                return entry;
            }
        }
        return null;
    }

    /** conf.xml：CacheInfo / TileCacheInfo / TileImageInfo / CacheStorageInfo。 */
    private static void parseConfXml(TilePackageMetadata metadata, byte[] bytes) {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(false);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            Document document = factory.newDocumentBuilder()
                    .parse(new InputSource(new StringReader(new String(bytes, StandardCharsets.UTF_8))));
            document.getDocumentElement().normalize();

            String imageFormat = firstText(document, "CacheTileFormat");
            if (imageFormat != null) {
                metadata.setTileFormat(TilePackageFormats.toTileJsonFormat(imageFormat));
            }
            String storageFormat = firstText(document, "StorageFormat");
            if (storageFormat != null) {
                metadata.setStorage(TilePackageStorage.of(storageFormat));
            }
            int packetSize = parseInt(firstText(document, "PacketSize"), 128);
            if (packetSize > 0) {
                metadata.setPacketSize(packetSize);
            }
            metadata.setTileRows(parseInt(firstText(document, "TileRows"), metadata.getTileRows()));
            metadata.setTileCols(parseInt(firstText(document, "TileCols"), metadata.getTileCols()));
            metadata.setDpi(parseInt(firstText(document, "DPI"), metadata.getDpi()));

            NodeList levels = document.getElementsByTagName("LevelID");
            int min = Integer.MAX_VALUE;
            int max = Integer.MIN_VALUE;
            for (int i = 0; i < levels.getLength(); i++) {
                int level = parseInt(levels.item(i).getTextContent(), -1);
                if (level >= 0) {
                    min = Math.min(min, level);
                    max = Math.max(max, level);
                }
            }
            if (min != Integer.MAX_VALUE) {
                metadata.setMinZoom(min);
                metadata.setMaxZoom(max);
            }

            metadata.setExtentCrs(TilePackageCrs.resolve(
                    firstText(document, "WKID"),
                    firstText(document, "LatestWkid"),
                    firstText(document, "WKT")));
        } catch (Exception e) {
            LOGGER.warn("解析 conf.xml 失败：{}", e.getMessage());
        }
    }

    /** conf.cdi：EnvelopeN，缓存坐标系下的数据范围。 */
    private static void parseConfCdi(TilePackageMetadata metadata, byte[] bytes) {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(false);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            Document document = factory.newDocumentBuilder()
                    .parse(new InputSource(new StringReader(new String(bytes, StandardCharsets.UTF_8))));

            double xmin = parseDouble(firstText(document, "XMin"), Double.NaN);
            double ymin = parseDouble(firstText(document, "YMin"), Double.NaN);
            double xmax = parseDouble(firstText(document, "XMax"), Double.NaN);
            double ymax = parseDouble(firstText(document, "YMax"), Double.NaN);
            if (!Double.isNaN(xmin) && !Double.isNaN(ymin) && !Double.isNaN(xmax) && !Double.isNaN(ymax)) {
                metadata.setExtent(new double[]{xmin, ymin, xmax, ymax});
            }
            String wkid = firstText(document, "WKID");
            if (wkid != null) {
                metadata.setExtentCrs(TilePackageCrs.resolve(wkid,
                        firstText(document, "LatestWkid"), firstText(document, "WKT")));
            }
        } catch (Exception e) {
            LOGGER.warn("解析 conf.cdi 失败：{}", e.getMessage());
        }
    }

    private static void parseServiceDescription(TilePackageMetadata metadata, byte[] bytes) {
        try {
            applyServiceJson(metadata, MAPPER.readTree(bytes));
        } catch (IOException e) {
            LOGGER.warn("解析 mapserver.json 失败：{}", e.getMessage());
        }
    }

    /** root.json（tpkx / vtpk）或 mapserver.json 的公共字段。 */
    private static void parseRootJson(TilePackageMetadata metadata, byte[] bytes) {
        try {
            applyServiceJson(metadata, MAPPER.readTree(bytes));
        } catch (IOException e) {
            LOGGER.warn("解析 root.json 失败：{}", e.getMessage());
        }
    }

    private static void applyServiceJson(TilePackageMetadata metadata, JsonNode root) {
        String name = text(root, "name");
        if (name != null) {
            metadata.setName(name);
        }

        JsonNode tileInfo = root.path("tileInfo");
        String format = text(root, "tileImageInfo", "format");
        if (format == null) {
            format = text(tileInfo, "format");
        }
        JsonNode tiles = root.path("tiles");
        if (tiles.isArray()) {
            for (JsonNode template : tiles) {
                String value = template.asText();
                if (metadata.getTilesTemplate() == null) {
                    metadata.setTilesTemplate(value);
                }
                if (format == null) {
                    format = extensionOf(value);
                }
            }
        }
        if (format != null) {
            metadata.setTileFormat(TilePackageFormats.toTileJsonFormat(format));
        }

        JsonNode lods = tileInfo.path("lods");
        if (lods.isArray() && !lods.isEmpty()) {
            int min = Integer.MAX_VALUE;
            int max = Integer.MIN_VALUE;
            for (JsonNode lod : lods) {
                int level = lod.path("level").asInt(-1);
                if (level >= 0) {
                    min = Math.min(min, level);
                    max = Math.max(max, level);
                }
            }
            if (min != Integer.MAX_VALUE) {
                metadata.setMinZoom(min);
                metadata.setMaxZoom(max);
            }
        } else if (root.has("minLOD") || root.has("maxLOD")) {
            metadata.setMinZoom(root.path("minLOD").asInt(metadata.getMinZoom()));
            metadata.setMaxZoom(root.path("maxLOD").asInt(metadata.getMaxZoom()));
        }
        metadata.setTileRows(tileInfo.path("rows").asInt(metadata.getTileRows()));
        metadata.setTileCols(tileInfo.path("cols").asInt(metadata.getTileCols()));
        metadata.setDpi(tileInfo.path("dpi").asInt(metadata.getDpi()));

        String storage = text(root, "storageInfo", "storageformat");
        if (storage == null) {
            storage = text(root, "storageInfo", "storageFormat");
        }
        if (storage == null) {
            storage = text(root, "resourceInfo", "cacheInfo", "storageInfo", "storageFormat");
        }
        TilePackageStorage detected = TilePackageStorage.of(storage);
        if (detected != TilePackageStorage.UNKNOWN) {
            metadata.setStorage(detected);
        }
        int packetSize = root.path("storageInfo").path("packetsize").asInt(-1);
        if (packetSize <= 0) {
            packetSize = root.path("resourceInfo").path("cacheInfo").path("storageInfo").path("packetSize").asInt(-1);
        }
        if (packetSize > 0) {
            metadata.setPacketSize(packetSize);
        }
        String compression = text(root, "resourceInfo", "tileCompression");
        if (compression != null) {
            metadata.setTileCompression(compression);
        }

        Extent extent = extentOf(root.path("fullExtent"));
        if (extent == null) {
            extent = extentOf(root.path("initialExtent"));
        }
        if (extent != null) {
            metadata.setExtent(extent.coords());
            if (extent.crs() != null) {
                metadata.setExtentCrs(extent.crs());
            } else {
                String wkid = text(root, "spatialReference", "wkid");
                String latest = text(root, "spatialReference", "latestWkid");
                if (wkid != null || latest != null) {
                    metadata.setExtentCrs(TilePackageCrs.resolve(wkid, latest, null));
                }
            }
        }
    }

    private record Extent(double[] coords, org.geotools.api.referencing.crs.CoordinateReferenceSystem crs) {
    }

    private static Extent extentOf(JsonNode node) {
        if (node == null || node.isMissingNode() || !node.has("xmin")) {
            return null;
        }
        double[] coords = {
                node.path("xmin").asDouble(), node.path("ymin").asDouble(),
                node.path("xmax").asDouble(), node.path("ymax").asDouble()};
        JsonNode sr = node.path("spatialReference");
        org.geotools.api.referencing.crs.CoordinateReferenceSystem crs = null;
        if (sr.isObject()) {
            crs = TilePackageCrs.resolve(text(sr, "wkid"), text(sr, "latestWkid"), text(sr, "wkt"));
        }
        return new Extent(coords, crs);
    }

    private static TilePackageStorage detectStorage(TilePackageArchive archive) {
        if (!archive.findAllBySuffix(".bundlx").isEmpty()) {
            return TilePackageStorage.COMPACT_V1;
        }
        if (!archive.findAllBySuffix(".bundle").isEmpty()) {
            return TilePackageStorage.COMPACT_V2;
        }
        for (ZipEntry entry : archive.entries()) {
            String name = entry.getName().toLowerCase(Locale.ROOT);
            if (name.matches(".*/l\\d{1,3}/r[0-9a-f]+/c[0-9a-f]+\\.[a-z0-9]+")) {
                return TilePackageStorage.LOOSE;
            }
        }
        return TilePackageStorage.UNKNOWN;
    }

    private static String firstText(Document document, String tag) {
        NodeList nodes = document.getElementsByTagName(tag);
        return nodes.getLength() == 0 ? null : nodes.item(0).getTextContent().trim();
    }

    private static String text(JsonNode node, String... path) {
        JsonNode current = node;
        for (String field : path) {
            if (current == null) {
                return null;
            }
            current = current.path(field);
        }
        if (current == null || current.isMissingNode() || current.isNull()) {
            return null;
        }
        String value = current.asText("").trim();
        return value.isEmpty() ? null : value;
    }

    private static String extensionOf(String template) {
        if (template == null) {
            return null;
        }
        String candidate = template;
        int query = candidate.indexOf('?');
        if (query >= 0) {
            candidate = candidate.substring(0, query);
        }
        int dot = candidate.lastIndexOf('.');
        if (dot < 0 || dot == candidate.length() - 1) {
            return null;
        }
        String ext = candidate.substring(dot + 1);
        return ext.matches("[A-Za-z0-9]+") ? ext.toLowerCase(Locale.ROOT) : null;
    }

    private static int parseInt(String value, int fallback) {
        try {
            return value == null ? fallback : Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static double parseDouble(String value, double fallback) {
        try {
            return value == null ? fallback : Double.parseDouble(value.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static String baseName(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot <= 0 ? fileName : fileName.substring(0, dot);
    }
}
