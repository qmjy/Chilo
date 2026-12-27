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
import com.onthegomap.planetiler.Profile;
import com.onthegomap.planetiler.reader.SourceFeature;
import io.github.qmjy.mapserver.tiling.PlanetilerTileGenerator;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * OpenMapTiles 图层协议（<a href="https://openmaptiles.org/schema">openmaptiles.org/schema</a>）的 Chilo 实现。
 *
 * <p>作为一个 planetiler {@link Profile} 挂到 {@code Planetiler#setProfile}：无论输入是
 * OSM PBF 的 {@code SourceFeature}，还是 GeoTools 读取的 shapefile / gpkg 要素，都归一到
 * OpenMapTiles 的图层名、{@code class}/{@code subclass} 属性与 minzoom 约定，输出的
 * mbtiles 可被 MapLibre / OpenMapTiles 样式直接消费。planetiler 会把实际产出的图层与属性
 * 写进 mbtiles 的 {@code metadata.json}（{@code vector_layers}），供 TileJSON 读取。</p>
 *
 * <p>非 OSM 数据没有 OSM tag，因此先按常见属性名（{@code fclass}/{@code class}/{@code type}
 * 等）归一成 OSM 风格的键，再复用同一套图层映射；无法归类时按几何类型落到
 * {@code landuse} / {@code transportation} / {@code place} 图层，并保留原始属性。</p>
 *
 * <p>{@code building} 图层与 tilemaker 的 {@code process-openmaptiles.lua} 对齐：每个建筑物面
 * 都写出数值型 {@code render_height} / {@code render_min_height}（米），缺省分别按 3.66 米/层与
 * 0 米推导，使 MapLibre 的 {@code fill-extrusion-height} / {@code fill-extrusion-base} 可直接渲染 3D 建筑。</p>
 */
public class OpenMapTilesProfile implements Profile {

    /** Planetiler 源名，与 {@link PlanetilerTileGenerator} 注册源时保持一致。 */
    public static final String OSM_SOURCE = "osm";
    public static final String SHAPEFILE_SOURCE = "shp";
    public static final String GPKG_SOURCE = "gpkg";

    public static final String LAYER_WATER = "water";
    public static final String LAYER_WATERWAY = "waterway";
    public static final String LAYER_LANDCOVER = "landcover";
    public static final String LAYER_LANDUSE = "landuse";
    public static final String LAYER_PARK = "park";
    public static final String LAYER_BOUNDARY = "boundary";
    public static final String LAYER_TRANSPORTATION = "transportation";
    public static final String LAYER_TRANSPORTATION_NAME = "transportation_name";
    public static final String LAYER_BUILDING = "building";
    public static final String LAYER_PLACE = "place";
    public static final String LAYER_POI = "poi";
    public static final String LAYER_HOUSENUMBER = "housenumber";
    public static final String LAYER_MOUNTAIN_PEAK = "mountain_peak";
    public static final String LAYER_AEROWAY = "aeroway";

    /** 本 profile 会输出的 OpenMapTiles 图层。 */
    public static final List<String> LAYERS = List.of(
            LAYER_WATER, LAYER_WATERWAY, LAYER_LANDCOVER, LAYER_LANDUSE, LAYER_PARK,
            LAYER_BOUNDARY, LAYER_TRANSPORTATION, LAYER_TRANSPORTATION_NAME, LAYER_BUILDING,
            LAYER_PLACE, LAYER_POI, LAYER_HOUSENUMBER, LAYER_MOUNTAIN_PEAK, LAYER_AEROWAY);

    private static final Set<String> HIGHWAY_CLASSES = Set.of(
            "motorway", "motorway_link", "trunk", "trunk_link", "primary", "primary_link",
            "secondary", "secondary_link", "tertiary", "tertiary_link", "residential",
            "unclassified", "living_street", "service", "pedestrian", "track", "footway",
            "path", "cycleway", "steps", "bridleway", "road", "raceway");
    private static final Set<String> WATERWAY_CLASSES = Set.of(
            "river", "stream", "canal", "drain", "ditch", "fairway");
    private static final Set<String> RAILWAY_CLASSES = Set.of(
            "rail", "light_rail", "subway", "tram", "narrow_gauge", "monorail", "funicular");
    private static final Set<String> NATURAL_CLASSES = Set.of(
            "water", "wood", "grassland", "glacier", "sand", "wetland", "scrub", "heath",
            "bare_rock", "scree", "beach", "peak", "coastline");
    private static final Set<String> LANDUSE_CLASSES = Set.of(
            "residential", "commercial", "industrial", "retail", "forest", "farmland",
            "grass", "meadow", "cemetery", "railway", "quarry", "recreation_ground",
            "reservoir", "basin", "vineyard", "orchard", "allotments");
    private static final Set<String> PLACE_CLASSES = Set.of(
            "city", "town", "village", "hamlet", "suburb", "neighbourhood", "isolated_dwelling",
            "country", "state", "province", "district", "county");
    private static final Set<String> LANDCOVER_CLASSES = Set.of(
            "wood", "grass", "sand", "ice", "scrub", "wetland", "glacier", "bare_rock", "heath");
    private static final Set<String> AEROWAY_CLASSES = Set.of(
            "runway", "taxiway", "apron", "helipad", "aerodrome");
    private static final Set<String> POI_CLASSES = Set.of(
            "school", "university", "college", "hospital", "restaurant", "cafe", "bank", "hotel",
            "museum", "park", "fuel", "pharmacy", "police", "fire_station", "library", "cinema",
            "theatre", "supermarket", "station", "airport", "bus_station", "place_of_worship",
            "toilets", "post_office", "townhall", "attraction", "viewpoint", "zoo", "stadium",
            "playground", "garden", "shop");

    /** tilemaker {@code BUILDING_FLOOR_HEIGHT}：无 height 标签时每层按 3.66 米估算。 */
    private static final double BUILDING_FLOOR_HEIGHT = 3.66;

    /** tilemaker {@code aerowayBuildings}：这些机场设施按建筑物输出。 */
    private static final Set<String> AEROWAY_BUILDINGS = Set.of("terminal", "gate", "tower");

    /** 高度/层数字符串解析：支持数字、单位后缀（m / ft / 米 / 英尺）。 */
    private static final Pattern HEIGHT_VALUE = Pattern.compile(
            "^([+-]?\\d+(?:\\.\\d+)?)\\s*(m|meter|meters|metre|metres|米|ft|feet|英尺|')?$");

    /** 可从要素属性直接带到 OpenMapTiles 图层的属性名（仅保留规范字段，避免瓦片膨胀）。 */
    private static final Set<String> OUTPUT_ATTRS = Set.of(
            "class", "subclass", "name", "name_en", "name:zh", "ref", "network", "admin_level",
            "capital", "rank", "level", "brunnel", "surface", "oneway", "ramp", "service",
            "toll", "layer", "intermittent", "render_height", "render_min_height", "colour",
            "housenumber", "iso_a2", "ele", "iata", "icao");

    @Override
    public String name() {
        return "Chilo OpenMapTiles";
    }

    @Override
    public String description() {
        return "OpenMapTiles-compatible vector tiles generated from OSM PBF, Shapefile or GeoPackage";
    }

    @Override
    public String attribution() {
        return "<a href=\"https://www.openmaptiles.org/\" target=\"_blank\">&copy; OpenMapTiles</a> " +
                "<a href=\"https://www.openstreetmap.org/copyright\" target=\"_blank\">&copy; OpenStreetMap contributors</a>";
    }

    @Override
    public String version() {
        return "3.16";
    }

    @Override
    public void processFeature(SourceFeature feature, FeatureCollector features) {
        Map<String, Object> tags = OSM_SOURCE.equals(feature.getSource())
                ? feature.tags()
                : normalize(feature);
        emit(feature, features, tags);
    }

    // ---------------------------------------------------------------- 图层映射

    private void emit(SourceFeature feature, FeatureCollector features, Map<String, Object> tags) {
        String highway = str(tags, "highway");
        String waterway = str(tags, "waterway");
        String railway = str(tags, "railway");
        String natural = str(tags, "natural");
        String landuse = str(tags, "landuse");
        String leisure = str(tags, "leisure");
        String aeroway = str(tags, "aeroway");
        String building = str(tags, "building");
        String place = str(tags, "place");
        String boundary = str(tags, "boundary");
        String amenity = str(tags, "amenity");
        String shop = str(tags, "shop");
        String tourism = str(tags, "tourism");
        String name = firstNonBlank(str(tags, "name"), str(tags, "name:en"));
        String brunnel = brunnel(tags);

        // 水域：多边形水面 + 海岸线/水体边界
        boolean waterPolygon = in(natural, "water") || in(waterway, "riverbank", "dock")
                || in(landuse, "reservoir", "basin") || tags.containsKey("water");
        if (waterPolygon && feature.canBePolygon()) {
            FeatureCollector.Feature out = polygon(features, LAYER_WATER, 4);
            attr(out, "class", firstNonBlank(str(tags, "water"), "lake"));
            attr(out, "brunnel", brunnel);
            attr(out, "intermittent", intermittent(tags));
            inherit(out, tags);
        }

        // 水系线
        if (waterway != null && feature.canBeLine()) {
            FeatureCollector.Feature out = line(features, LAYER_WATERWAY, minZoomForWaterway(waterway));
            attr(out, "class", waterway);
            attr(out, "name", name);
            attr(out, "name_en", str(tags, "name:en"));
            attr(out, "brunnel", brunnel);
            attr(out, "intermittent", intermittent(tags));
            inherit(out, tags);
        }

        // 地表覆盖 / 土地利用 / 公园
        if (feature.canBePolygon()) {
            String landcoverClass = landcoverClass(natural, landuse, leisure);
            if (landcoverClass != null) {
                FeatureCollector.Feature out = polygon(features, LAYER_LANDCOVER, 5);
                attr(out, "class", landcoverClass);
                attr(out, "subclass", firstNonBlank(str(tags, "subclass"), leafClass(natural, landuse)));
                inherit(out, tags);
            }
            if (landuse != null && !in(landuse, "reservoir", "basin")) {
                FeatureCollector.Feature out = polygon(features, LAYER_LANDUSE, 4);
                attr(out, "class", landuse);
                attr(out, "name", name);
                inherit(out, tags);
            }
            if (in(leisure, "park", "garden", "nature_reserve") || in(boundary, "national_park")) {
                FeatureCollector.Feature out = polygon(features, LAYER_PARK, 4);
                attr(out, "class", firstNonBlank(leisure, "national_park"));
                attr(out, "name", name);
                inherit(out, tags);
            }
            if (building != null || (aeroway != null && AEROWAY_BUILDINGS.contains(aeroway)) || in(waterway, "dam")) {
                FeatureCollector.Feature out = polygon(features, LAYER_BUILDING, 13);
                attr(out, "colour", str(tags, "colour"));
                inherit(out, tags);
                // OpenMapTiles building.hide_3d：仅在显式标注时输出，避免瓦片膨胀
                if (in(str(tags, "hide_3d"), "yes", "true", "1")) {
                    out.setAttr("hide_3d", true);
                }
                // 数值型属性最后写入，覆盖源数据里可能存在的字符串 render_height / render_min_height
                setBuildingHeightAttributes(out, tags);
            }
        }

        // 行政边界
        if (boundary != null && feature.canBeLine()) {
            FeatureCollector.Feature out = line(features, LAYER_BOUNDARY, 2);
            attr(out, "admin_level", str(tags, "admin_level"));
            attr(out, "name", name);
            inherit(out, tags);
        }

        // 交通网络
        String transportClass = transportationClass(highway, railway, aeroway, str(tags, "route"),
                str(tags, "man_made"), OSM_SOURCE.equals(feature.getSource()) ? null : str(tags, "class"));
        if (transportClass != null && feature.canBeLine()) {
            FeatureCollector.Feature out = line(features, LAYER_TRANSPORTATION,
                    minZoomForTransportation(transportClass));
            attr(out, "class", transportClass);
            attr(out, "subclass", firstNonBlank(str(tags, "subclass"), str(tags, "service")));
            attr(out, "brunnel", brunnel);
            attr(out, "surface", str(tags, "surface"));
            attr(out, "oneway", str(tags, "oneway"));
            attr(out, "layer", str(tags, "layer"));
            attr(out, "service", str(tags, "service"));
            inherit(out, tags);
        }
        if (name != null && transportClass != null && feature.canBeLine()) {
            FeatureCollector.Feature out = line(features, LAYER_TRANSPORTATION_NAME, 6);
            attr(out, "name", name);
            attr(out, "name_en", str(tags, "name:en"));
            attr(out, "class", transportClass);
            attr(out, "subclass", str(tags, "subclass"));
            attr(out, "ref", str(tags, "ref"));
            attr(out, "network", firstNonBlank(str(tags, "network"), str(tags, "route")));
            attr(out, "brunnel", brunnel);
            inherit(out, tags);
        }

        // 机场设施
        if (aeroway != null && AEROWAY_CLASSES.contains(aeroway) && feature.canBeLine()) {
            FeatureCollector.Feature out = line(features, LAYER_AEROWAY, 10);
            attr(out, "class", aeroway);
            attr(out, "name", name);
            attr(out, "ref", str(tags, "ref"));
            inherit(out, tags);
        }

        // 居民点 / POI / 门牌 / 山峰：点或面取中心点
        if (place != null && (feature.isPoint() || feature.canBePolygon())) {
            FeatureCollector.Feature out = pointOrCentroid(features, feature, LAYER_PLACE, 3);
            attr(out, "class", place);
            attr(out, "name", name);
            attr(out, "name_en", str(tags, "name:en"));
            attr(out, "capital", str(tags, "capital"));
            attr(out, "rank", str(tags, "rank"));
            attr(out, "iso_a2", str(tags, "ISO3166-1:alpha2"));
            inherit(out, tags);
        }
        String poiClass = poiClass(amenity, shop, tourism, leisure, str(tags, "class"));
        if (poiClass != null) {
            FeatureCollector.Feature out = pointOrCentroid(features, feature, LAYER_POI, 12);
            attr(out, "class", poiClass);
            attr(out, "subclass", firstNonBlank(amenity, shop, tourism, leisure));
            attr(out, "name", name);
            attr(out, "rank", str(tags, "rank"));
            attr(out, "level", str(tags, "level"));
            inherit(out, tags);
        }
        String housenumber = str(tags, "addr:housenumber");
        if (housenumber != null) {
            FeatureCollector.Feature out = pointOrCentroid(features, feature, LAYER_HOUSENUMBER, 14);
            attr(out, "housenumber", housenumber);
        }
        if (in(natural, "peak") && feature.isPoint()) {
            FeatureCollector.Feature out = pointOrCentroid(features, feature, LAYER_MOUNTAIN_PEAK, 7);
            attr(out, "class", "peak");
            attr(out, "name", name);
            attr(out, "ele", str(tags, "ele"));
            inherit(out, tags);
        }

        // 自定义矢量数据（shapefile/gpkg）没有任何 OSM 语义、或未产出任何要素时，
        // 按几何类型给出可渲染的默认图层，保证数据不会静默丢失。
        // OSM 源绝不能走这个兜底：PBF 中绝大多数节点只有坐标或无关标签，
        // 兜底会把上千万个节点输出成 place 点要素，导致切片极慢、内存暴涨、瓦片臃肿。
        if (!OSM_SOURCE.equals(feature.getSource()) && !features.iterator().hasNext()) {
            fallback(feature, features, tags);
        }
    }

    /** 几何类型兜底：面 → landuse，线 → transportation，点 → place。 */
    private void fallback(SourceFeature feature, FeatureCollector features, Map<String, Object> tags) {
        String clazz = firstNonBlank(str(tags, "class"), str(tags, "fclass"), str(tags, "type"), "generic");
        FeatureCollector.Feature out;
        if (feature.canBePolygon()) {
            out = polygon(features, LAYER_LANDUSE, 4);
        } else if (feature.canBeLine()) {
            out = line(features, LAYER_TRANSPORTATION, 6);
        } else if (feature.isPoint()) {
            out = pointOrCentroid(features, feature, LAYER_PLACE, 4);
        } else {
            return;
        }
        attr(out, "class", clazz);
        attr(out, "name", str(tags, "name"));
        inherit(out, tags);
    }

    // ---------------------------------------------------------------- 构建器小工具

    private static FeatureCollector.Feature polygon(FeatureCollector features, String layer, int minZoom) {
        return features.polygon(layer).setMinZoom(minZoom).setBufferPixels(4);
    }

    private static FeatureCollector.Feature line(FeatureCollector features, String layer, int minZoom) {
        return features.line(layer).setMinZoom(minZoom).setBufferPixels(4);
    }

    private static FeatureCollector.Feature pointOrCentroid(FeatureCollector features, SourceFeature feature,
                                                            String layer, int minZoom) {
        FeatureCollector.Feature out = feature.isPoint()
                ? features.point(layer)
                : features.centroid(layer);
        return out.setMinZoom(minZoom).setBufferPixels(64);
    }

    private static void attr(FeatureCollector.Feature out, String key, Object value) {
        if (value != null && !value.toString().isBlank()) {
            out.setAttr(key, value);
        }
    }

    /** 把源数据里符合 OpenMapTiles 命名的属性一并带入图层，避免丢字段。 */
    private static void inherit(FeatureCollector.Feature out, Map<String, Object> tags) {
        Map<String, Object> attrs = new LinkedHashMap<>();
        tags.forEach((key, value) -> {
            if (value == null || key == null) {
                return;
            }
            String lower = key.toLowerCase(Locale.ROOT);
            // class / subclass 由各图层映射显式赋值，避免被源属性覆盖；
            // name:* 仅保留规范允许的 name:en / name:zh，全语言透传会让每个瓦片携带上百个字段。
            if (!lower.equals("class") && !lower.equals("subclass")
                    && (OUTPUT_ATTRS.contains(lower) || lower.equals("name:en"))) {
                attrs.put(lower.equals("name:en") ? "name_en" : lower, value);
            }
        });
        if (!attrs.isEmpty()) {
            out.putAttrs(attrs);
        }
    }

    /**
     * 与 tilemaker {@code SetBuildingHeightAttributes} 对齐：为每个建筑物写出数值型
     * {@code render_height} / {@code render_min_height}（米），供 MapLibre 3D 建筑直接消费。
     *
     * <p>顶部高度优先级：{@code height}（或已计算好的 {@code render_height}）>
     * {@code building:levels} × 3.66 > 默认 3.66；
     * 底部高度优先级：{@code min_height}（或 {@code render_min_height}）>
     * {@code building:min_level} × 3.66 > 默认 0。当顶部低于底部时按 tilemaker 的做法修正倒置建筑。</p>
     */
    static void setBuildingHeightAttributes(FeatureCollector.Feature out, Map<String, Object> tags) {
        Double height = firstNonNull(parseHeight(tags.get("height")), parseHeight(tags.get("render_height")));
        Double minHeight = firstNonNull(parseHeight(tags.get("min_height")), parseHeight(tags.get("render_min_height")));
        Double levels = parseHeight(tags.get("building:levels"));
        Double minLevel = parseHeight(tags.get("building:min_level"));

        double renderHeight = BUILDING_FLOOR_HEIGHT;
        if (height != null || levels != null) {
            renderHeight = height != null ? height : levels * BUILDING_FLOOR_HEIGHT;
        }
        double renderMinHeight = 0;
        if (minHeight != null || minLevel != null) {
            renderMinHeight = minHeight != null ? minHeight : minLevel * BUILDING_FLOOR_HEIGHT;
        }
        if (renderHeight < renderMinHeight) {
            renderHeight += renderMinHeight;
        }
        out.setAttr("render_height", renderHeight);
        out.setAttr("render_min_height", renderMinHeight);
    }

    /** 解析 OSM 高度/层数字段，兼容 {@code 15}、{@code 12.5 m}、{@code 50ft} 等写法。 */
    private static Double parseHeight(Object value) {
        if (value instanceof Number number) {
            double parsed = number.doubleValue();
            return Double.isFinite(parsed) ? parsed : null;
        }
        if (value == null) {
            return null;
        }
        Matcher matcher = HEIGHT_VALUE.matcher(value.toString().trim().toLowerCase(Locale.ROOT));
        if (!matcher.matches()) {
            return null;
        }
        double parsed = Double.parseDouble(matcher.group(1));
        String unit = matcher.group(2);
        if (unit != null && (unit.equals("ft") || unit.equals("feet") || unit.equals("英尺") || unit.equals("'"))) {
            parsed *= 0.3048;
        }
        return Double.isFinite(parsed) ? parsed : null;
    }

    private static <T> T firstNonNull(T first, T second) {
        return first != null ? first : second;
    }

    // ---------------------------------------------------------------- 属性归一

    /** shapefile / gpkg 的属性名统一小写，并把常见 {@code fclass}/{@code class} 值映射成 OSM 风格键。 */
    public static Map<String, Object> normalize(SourceFeature feature) {
        Map<String, Object> tags = new LinkedHashMap<>();
        feature.tags().forEach((key, value) -> {
            if (key != null) {
                tags.put(key.toLowerCase(Locale.ROOT), value);
            }
        });
        String clazz = firstNonBlank(str(tags, "fclass"), str(tags, "class"), str(tags, "type"));
        if (clazz != null) {
            boolean buildingLike = in(clazz, "building", "house", "apartments", "dormitory")
                    || (in(clazz, "yes") && feature.getSourceLayer() != null
                        && feature.getSourceLayer().toLowerCase(Locale.ROOT).contains("building"));
            if (buildingLike) {
                tags.putIfAbsent("building", "yes");
            } else {
                String key = osmKeyFor(clazz);
                if (key != null) {
                    tags.putIfAbsent(key, clazz);
                }
            }
            tags.putIfAbsent("class", clazz);
        }
        if (feature.getSourceLayer() != null) {
            tags.putIfAbsent("subclass", feature.getSourceLayer());
        }
        return tags;
    }

    /** 把 OSM 派生 shapefile 的 fclass 值还原到产生它的 OSM 键。 */
    static String osmKeyFor(String clazz) {
        String value = clazz.toLowerCase(Locale.ROOT);
        if (HIGHWAY_CLASSES.contains(value)) {
            return "highway";
        }
        if (WATERWAY_CLASSES.contains(value)) {
            return "waterway";
        }
        if (RAILWAY_CLASSES.contains(value)) {
            return "railway";
        }
        if (NATURAL_CLASSES.contains(value)) {
            return "natural";
        }
        if (LANDUSE_CLASSES.contains(value)) {
            return "landuse";
        }
        if (PLACE_CLASSES.contains(value)) {
            return "place";
        }
        if (AEROWAY_CLASSES.contains(value)) {
            return "aeroway";
        }
        return null;
    }

    private static String transportationClass(String highway, String railway, String aeroway,
                                              String route, String manMade, String clazz) {
        if (highway != null) {
            return highway;
        }
        if (railway != null) {
            return "rail";
        }
        if (in(route, "ferry")) {
            return "ferry";
        }
        if (in(manMade, "pier")) {
            return "pier";
        }
        if (aeroway != null && AEROWAY_CLASSES.contains(aeroway)) {
            return "aeroway";
        }
        return clazz;
    }

    private static String landcoverClass(String natural, String landuse, String leisure) {
        if (natural != null && LANDCOVER_CLASSES.contains(natural)) {
            return natural;
        }
        if (in(landuse, "forest", "grass", "meadow", "vineyard", "orchard", "allotments")) {
            return in(landuse, "forest") ? "wood" : "grass";
        }
        if (in(leisure, "park", "garden", "nature_reserve")) {
            return "grass";
        }
        return null;
    }

    private static String poiClass(String amenity, String shop, String tourism, String leisure, String clazz) {
        if (amenity != null || shop != null || tourism != null || in(leisure, "park", "garden")) {
            return firstNonBlank(amenity, shop, tourism, leisure, "poi");
        }
        return clazz != null && POI_CLASSES.contains(clazz.toLowerCase(Locale.ROOT)) ? clazz : null;
    }

    private static int minZoomForWaterway(String clazz) {
        return in(clazz, "river", "canal") ? 6 : 9;
    }

    private static int minZoomForTransportation(String clazz) {
        if (in(clazz, "motorway", "motorway_link", "trunk", "trunk_link", "rail", "ferry")) {
            return 4;
        }
        if (in(clazz, "primary", "primary_link", "secondary", "secondary_link")) {
            return 7;
        }
        if (in(clazz, "tertiary", "tertiary_link")) {
            return 9;
        }
        return 11;
    }

    private static String brunnel(Map<String, Object> tags) {
        if (hasKey(tags, "bridge") && !in(str(tags, "bridge"), "no")) {
            return "bridge";
        }
        if (hasKey(tags, "tunnel") && !in(str(tags, "tunnel"), "no")) {
            return "tunnel";
        }
        return null;
    }

    private static String intermittent(Map<String, Object> tags) {
        return in(str(tags, "intermittent"), "yes") ? "1" : null;
    }

    private static String leafClass(String... values) {
        for (String value : values) {
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }

    private static boolean in(String value, String... candidates) {
        if (value == null) {
            return false;
        }
        for (String candidate : candidates) {
            if (value.equalsIgnoreCase(candidate)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasKey(Map<String, Object> tags, String key) {
        return tags.get(key) != null;
    }

    private static String str(Map<String, Object> tags, String key) {
        Object value = tags.get(key);
        return value == null ? null : value.toString();
    }
}
