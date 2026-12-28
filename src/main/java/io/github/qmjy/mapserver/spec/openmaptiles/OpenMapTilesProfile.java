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
import com.onthegomap.planetiler.geo.GeometryException;
import com.onthegomap.planetiler.reader.SourceFeature;
import com.onthegomap.planetiler.reader.WithTags;
import com.onthegomap.planetiler.reader.osm.OsmRelationInfo;
import io.github.qmjy.mapserver.tiling.PlanetilerTileGenerator;
import org.locationtech.jts.geom.Geometry;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * OpenMapTiles 图层协议（<a href="https://openmaptiles.org/schema">openmaptiles.org/schema</a>）的 Chilo 实现，
 * 图层划分、每缩放层级的采集门槛与属性字段严格对齐 tilemaker 的
 * {@code config-openmaptiles.json} + {@code process-openmaptiles.lua}。
 *
 * <p>作为 planetiler {@link Profile} 挂到 {@code Planetiler#setProfile}：OSM PBF、shapefile、gpkg
 * 统一归一到 OpenMapTiles 图层名、{@code class}/{@code subclass} 与 minzoom 约定。
 *
 * <p>控制瓦片体积的关键约定（与 tilemaker 一致）：</p>
 * <ul>
 *   <li>每层只写规范字段，绝不把源 OSM tag 整包透传到所有图层；</li>
 *   <li>按面积（{@code SetMinZoomByArea}）、道路等级、行政等级、人口、POI rank 动态决定要素出现的
 *       minzoom，低缩放级别只保留重要要素；</li>
 *   <li>{@code building} 图层输出数值型 {@code render_height} / {@code render_min_height}（默认 3.66 / 0 米），
 *       供 MapLibre 渲染 3D 建筑。</li>
 * </ul>
 */
public class OpenMapTilesProfile implements Profile {

    /** Planetiler 源名，与 {@link PlanetilerTileGenerator} 注册源时保持一致。 */
    public static final String OSM_SOURCE = "osm";
    public static final String SHAPEFILE_SOURCE = "shp";
    public static final String GPKG_SOURCE = "gpkg";

    public static final String LAYER_WATER = "water";
    public static final String LAYER_WATERWAY = "waterway";
    public static final String LAYER_WATER_NAME = "water_name";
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
    public static final String LAYER_AERODROME_LABEL = "aerodrome_label";

    /** 本 profile 会输出的 OpenMapTiles 图层（与 tilemaker config-openmaptiles.json 一致）。 */
    public static final List<String> LAYERS = List.of(
            LAYER_PLACE, LAYER_BOUNDARY, LAYER_POI, LAYER_HOUSENUMBER, LAYER_WATERWAY,
            LAYER_TRANSPORTATION, LAYER_TRANSPORTATION_NAME, LAYER_BUILDING, LAYER_WATER,
            LAYER_WATER_NAME, LAYER_AEROWAY, LAYER_AERODROME_LABEL, LAYER_PARK,
            LAYER_LANDUSE, LAYER_LANDCOVER, LAYER_MOUNTAIN_PEAK);

    /** tilemaker {@code BUILDING_FLOOR_HEIGHT}：无 height 标签时每层按 3.66 米估算。 */
    private static final double BUILDING_FLOOR_HEIGHT = 3.66;

    /** tilemaker {@code aerowayBuildings}：这些机场设施按建筑物输出。 */
    private static final Set<String> AEROWAY_BUILDINGS = values("terminal,gate,tower");

    /** tilemaker ZRES5..ZRES12 的平方（米²），用于 SetMinZoomByArea。 */
    private static final double[] AREA_THRESHOLD = {
            0, 0, 0, 0, 0,
            4891.97 * 4891.97, 2445.98 * 2445.98, 1222.99 * 1222.99, 611.5 * 611.5,
            305.7 * 305.7, 152.9 * 152.9, 76.4 * 76.4, 38.2 * 38.2
    };

    private static final Set<String> MAJOR_ROADS = values("motorway,trunk,primary");
    private static final Set<String> MAIN_ROADS = values("secondary,motorway_link,trunk_link,primary_link,secondary_link");
    private static final Set<String> MID_ROADS = values("tertiary,tertiary_link");
    private static final Set<String> MINOR_ROADS = values("unclassified,residential,road,living_street");
    private static final Set<String> TRACK_ROADS = values("track");
    private static final Set<String> PATH_ROADS = values("footway,cycleway,bridleway,path,steps,pedestrian");
    private static final Set<String> LINK_ROADS = values("motorway_link,trunk_link,primary_link,secondary_link,tertiary_link");
    private static final Set<String> CONSTRUCTION_VALUES = values("primary,secondary,tertiary,motorway,service,trunk,track");
    private static final Set<String> PAVED_VALUES = values(
            "paved,asphalt,cobblestone,concrete,concrete:lanes,concrete:plates,metal,paving_stones,sett,unhewn_cobblestone,wood");
    private static final Set<String> UNPAVED_VALUES = values(
            "unpaved,compacted,dirt,earth,fine_gravel,grass,grass_paver,gravel,gravel_turf,ground,ice,mud,pebblestone,salt,sand,snow,woodchips");

    private static final Set<String> WATER_CLASSES = values("river,riverbank,stream,canal,drain,ditch,dock");
    private static final Set<String> WATERWAY_CLASSES = values("stream,river,canal,drain,ditch");
    private static final Set<String> AERODROME_VALUES = values("international,public,regional,military,private");

    /** tilemaker landuseKeys / landcoverKeys。 */
    private static final Set<String> LANDUSE_KEYS = values(
            "school,university,kindergarten,college,library,hospital,railway,cemetery,military,residential,"
                    + "commercial,industrial,retail,stadium,pitch,playground,theme_park,bus_station,zoo");
    private static final Map<String, String> LANDCOVER_KEYS = pairs(
            "wood=wood,forest=wood,wetland=wetland,beach=sand,sand=sand,farmland=farmland,farm=farmland,"
                    + "orchard=farmland,vineyard=farmland,plant_nursery=farmland,glacier=ice,ice_shelf=ice,"
                    + "grassland=grass,grass=grass,meadow=grass,allotments=grass,park=grass,village_green=grass,"
                    + "recreation_ground=grass,garden=grass,golf_course=grass");

    /** OSM 键 -> 归一后的 OSM 键（用于 shapefile / gpkg 的 fclass 值）。 */
    private static final Set<String> HIGHWAY_CLASSES = values(
            "motorway,motorway_link,trunk,trunk_link,primary,primary_link,secondary,secondary_link,"
                    + "tertiary,tertiary_link,residential,unclassified,living_street,service,pedestrian,"
                    + "track,footway,path,cycleway,steps,bridleway,road,raceway");
    private static final Set<String> RAILWAY_CLASSES = values("rail,light_rail,subway,tram,narrow_gauge,monorail,funicular");
    private static final Set<String> NATURAL_CLASSES = values(
            "water,wood,grassland,glacier,sand,wetland,scrub,heath,bare_rock,scree,beach,peak,volcano,coastline,bay");
    private static final Set<String> LANDUSE_CLASSES = values(
            "residential,commercial,industrial,retail,forest,farmland,grass,meadow,cemetery,railway,quarry,"
                    + "recreation_ground,reservoir,basin,vineyard,orchard,allotments,school,university,hospital,stadium,zoo");
    private static final Set<String> PLACE_CLASSES = values(
            "continent,city,town,village,hamlet,suburb,neighbourhood,locality,country,state,province,district,county");

    /** tilemaker poiTags（按 key 分组的合法 value 集合）。 */
    private static final Map<String, Set<String>> POI_TAG_VALUES = Map.ofEntries(
            Map.entry("aerialway", values("station")),
            Map.entry("amenity", values(
                    "arts_centre,bank,bar,bbq,bicycle_parking,bicycle_rental,biergarten,bus_station,cafe,cinema,"
                            + "clinic,college,community_centre,courthouse,dentist,doctors,embassy,fast_food,"
                            + "ferry_terminal,fire_station,food_court,fuel,grave_yard,hospital,ice_cream,"
                            + "kindergarten,library,marketplace,motorcycle_parking,nightclub,nursing_home,parking,"
                            + "pharmacy,place_of_worship,police,post_box,post_office,prison,pub,public_building,"
                            + "recycling,restaurant,school,shelter,swimming_pool,taxi,telephone,theatre,toilets,"
                            + "townhall,university,veterinary,waste_basket")),
            Map.entry("barrier", values("bollard,border_control,cycle_barrier,gate,lift_gate,sally_port,stile,toll_booth")),
            Map.entry("building", values("dormitory")),
            Map.entry("highway", values("bus_stop")),
            Map.entry("historic", values("monument,castle,ruins")),
            Map.entry("landuse", values("basin,brownfield,cemetery,reservoir,winter_sports")),
            Map.entry("leisure", values(
                    "dog_park,escape_game,garden,golf_course,ice_rink,hackerspace,marina,miniature_golf,park,"
                            + "pitch,playground,sports_centre,stadium,swimming_area,swimming_pool,water_park")),
            Map.entry("railway", values("halt,station,subway_entrance,train_station_entrance,tram_stop")),
            Map.entry("shop", values(
                    "accessories,alcohol,antiques,art,bag,bakery,beauty,bed,beverages,bicycle,books,boutique,"
                            + "butcher,camera,car,car_repair,carpet,charity,chemist,chocolate,clothes,coffee,"
                            + "computer,confectionery,convenience,copyshop,cosmetics,deli,delicatessen,"
                            + "department_store,doityourself,dry_cleaning,electronics,erotic,fabric,florist,"
                            + "frozen_food,furniture,garden_centre,general,gift,greengrocer,hairdresser,hardware,"
                            + "hearing_aids,hifi,ice_cream,interior_decoration,jewelry,kiosk,lamps,laundry,mall,"
                            + "massage,mobile_phone,motorcycle,music,musical_instrument,newsagent,optician,outdoor,"
                            + "perfume,perfumery,pet,photo,second_hand,shoes,sports,stationery,supermarket,"
                            + "tailor,tattoo,ticket,tobacco,toys,travel_agency,video,video_games,watches,weapons,"
                            + "wholesale,wine")),
            Map.entry("sport", values(
                    "american_football,archery,athletics,australian_football,badminton,baseball,basketball,"
                            + "beachvolleyball,billiards,bmx,boules,bowls,boxing,canadian_football,canoe,chess,"
                            + "climbing,climbing_adventure,cricket,cricket_nets,croquet,curling,cycling,disc_golf,"
                            + "diving,dog_racing,equestrian,fatsal,field_hockey,free_flying,gaelic_games,golf,"
                            + "gymnastics,handball,hockey,horse_racing,horseshoes,ice_hockey,ice_stock,judo,"
                            + "karting,korfball,long_jump,model_aerodrome,motocross,motor,multi,netball,"
                            + "orienteering,paddle_tennis,paintball,paragliding,pelota,racquet,rc_car,rowing,"
                            + "rugby,rugby_league,rugby_union,running,sailing,scuba_diving,shooting,"
                            + "shooting_range,skateboard,skating,skiing,soccer,surfing,swimming,table_soccer,"
                            + "table_tennis,team_handball,tennis,toboggan,volleyball,water_ski,yoga")),
            Map.entry("tourism", values(
                    "alpine_hut,aquarium,artwork,attraction,bed_and_breakfast,camp_site,caravan_site,chalet,"
                            + "gallery,guest_house,hostel,hotel,information,motel,museum,picnic_site,theme_park,"
                            + "viewpoint,zoo")),
            Map.entry("waterway", values("dock")));

    /** tilemaker Lua pairs(poiTags) 的实际匹配优先级（后插入的键先命中）。 */
    private static final List<String> POI_KEY_ORDER = List.of(
            "waterway", "tourism", "sport", "shop", "railway", "leisure", "landuse",
            "historic", "highway", "building", "barrier", "amenity", "aerialway");

    /** tilemaker poiClasses / poiClassRanks。 */
    private static final Map<String, String> POI_CLASSES = pairs(
            "townhall=town_hall,public_building=town_hall,courthouse=town_hall,community_centre=town_hall,"
                    + "golf=golf,golf_course=golf,miniature_golf=golf,fast_food=fast_food,food_court=fast_food,"
                    + "park=park,bbq=park,bus_stop=bus,bus_station=bus,subway_entrance=entrance,"
                    + "train_station_entrance=entrance,camp_site=campsite,caravan_site=campsite,"
                    + "laundry=laundry,dry_cleaning=laundry,supermarket=grocery,deli=grocery,"
                    + "delicatessen=grocery,department_store=grocery,greengrocer=grocery,marketplace=grocery,"
                    + "books=library,library=library,university=college,college=college,hotel=lodging,"
                    + "motel=lodging,bed_and_breakfast=lodging,guest_house=lodging,hostel=lodging,chalet=lodging,"
                    + "alpine_hut=lodging,dormitory=lodging,chocolate=ice_cream,confectionery=ice_cream,"
                    + "post_box=post,post_office=post,cafe=cafe,school=school,kindergarten=school,"
                    + "alcohol=alcohol_shop,beverages=alcohol_shop,wine=alcohol_shop,bar=bar,nightclub=bar,"
                    + "marina=harbor,dock=harbor,car=car,car_repair=car,taxi=car,hospital=hospital,"
                    + "nursing_home=hospital,clinic=hospital,grave_yard=cemetery,cemetery=cemetery,"
                    + "attraction=attraction,viewpoint=attraction,biergarten=beer,pub=beer,music=music,"
                    + "musical_instrument=music,american_football=stadium,stadium=stadium,soccer=stadium,"
                    + "art=art_gallery,artwork=art_gallery,gallery=art_gallery,arts_centre=art_gallery,"
                    + "bag=clothing_store,clothes=clothing_store,swimming_area=swimming,swimming=swimming,"
                    + "castle=castle,ruins=castle");
    private static final Map<String, Integer> POI_CLASS_RANKS = Map.ofEntries(
            Map.entry("hospital", 1), Map.entry("railway", 2), Map.entry("bus", 3),
            Map.entry("attraction", 4), Map.entry("harbor", 5), Map.entry("college", 6),
            Map.entry("school", 7), Map.entry("stadium", 8), Map.entry("zoo", 9),
            Map.entry("town_hall", 10), Map.entry("campsite", 11), Map.entry("cemetery", 12),
            Map.entry("park", 13), Map.entry("library", 14), Map.entry("police", 15),
            Map.entry("post", 16), Map.entry("golf", 17), Map.entry("shop", 18),
            Map.entry("grocery", 19), Map.entry("fast_food", 20), Map.entry("clothing_store", 21),
            Map.entry("bar", 22));

    /** 高度/层数字符串解析：支持数字、单位后缀（m / ft / 米 / 英尺）。 */
    private static final Pattern HEIGHT_VALUE = Pattern.compile(
            "^([+-]?\\d+(?:\\.\\d+)?)\\s*(m|meter|meters|metre|metres|米|ft|feet|英尺|')?$");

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
        emit(feature, features, preprocess(tags));
    }

    /** tilemaker way_function 的 Miscellaneous preprocessing（开口 way 跳过 disused / proposed）。 */
    private static boolean skipWay(SourceFeature feature, Map<String, Object> tags) {
        return !feature.isPoint() && (in(str(tags, "disused"), "yes") || in(str(tags, "highway"), "proposed"));
    }

    /** tilemaker way_function 的标签归一：aerowayBuildings → building，field/agricultural meadow → farmland。 */
    private static Map<String, Object> preprocess(Map<String, Object> tags) {
        String aeroway = str(tags, "aeroway");
        String landuse = str(tags, "landuse");
        boolean buildingLikeAeroway = contains(AEROWAY_BUILDINGS, aeroway);
        boolean farmland = in(landuse, "field")
                || (in(landuse, "meadow") && in(str(tags, "meadow"), "agricultural"));
        if (!buildingLikeAeroway && !farmland) {
            return tags;
        }
        Map<String, Object> result = new LinkedHashMap<>(tags);
        if (buildingLikeAeroway) {
            result.put("building", "yes");
            result.remove("aeroway");
        }
        if (farmland) {
            result.put("landuse", "farmland");
        }
        return result;
    }

    // ---------------------------------------------------------------- 图层映射（按 tilemaker way/node_function 顺序）

    private void emit(SourceFeature feature, FeatureCollector features, Map<String, Object> tags) {
        if (skipWay(feature, tags)) {
            return;
        }
        boolean osm = OSM_SOURCE.equals(feature.getSource());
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
        String manMade = str(tags, "man_made");
        String route = str(tags, "route");
        String name = firstNonBlank(str(tags, "name"), str(tags, "name:en"));
        String brunnel = brunnel(tags);

        // tilemaker way_function 的 l 优先级：landuse > natural > leisure > amenity > tourism
        String primaryCover = firstNonBlank(landuse, natural, leisure);
        String landcover = primaryCover != null && LANDCOVER_KEYS.containsKey(primaryCover) ? primaryCover : null;
        String landuseValue = primaryCover != null ? primaryCover
                : firstNonBlank(str(tags, "amenity"), str(tags, "tourism"));
        boolean emitLanduse = landcover == null && contains(LANDUSE_KEYS, landuseValue);

        // aerodrome_label：tilemaker node_function + way_function 的 LayerAsCentroid（z10）
        if (in(aeroway, "aerodrome") && (feature.isPoint() || feature.canBePolygon())) {
            FeatureCollector.Feature out = pointOrCentroid(features, feature, LAYER_AERODROME_LABEL, 10);
            setNameAttrs(out, tags);
            attr(out, "iata", str(tags, "iata"));
            attr(out, "icao", str(tags, "icao"));
            setEleAttributes(out, tags);
            String aerodromeValue = str(tags, "aerodrome");
            attr(out, "class", contains(AERODROME_VALUES, aerodromeValue) ? aerodromeValue : "other");
        }

        // place：仅 OSM 节点（面在 tilemaker 中不输出 place）；按类别与人口分级
        if (place != null && (osm ? feature.isPoint() : (feature.isPoint() || feature.canBePolygon()))) {
            Double population = parseHeight(tags.get("population"));
            FeatureCollector.Feature out = pointOrCentroid(features, feature, LAYER_PLACE, minZoomForPlace(place, population));
            attr(out, "class", place);
            setNameAttrs(out, tags);
            if (in(place, "country")) {
                int rank = population != null && population > 50_000_000 ? 1
                        : population != null && population > 20_000_000 ? 2 : 3;
                out.setAttr("rank", rank);
                attr(out, "iso_a2", str(tags, "ISO3166-1:alpha2"));
            }
        }

        // mountain_peak：节点 peak / volcano（z11）
        if (in(natural, "peak", "volcano") && (osm ? feature.isPoint() : (feature.isPoint() || feature.canBePolygon()))) {
            FeatureCollector.Feature out = pointOrCentroid(features, feature, LAYER_MOUNTAIN_PEAK, 11);
            attr(out, "class", natural);
            setNameAttrs(out, tags);
            setEleAttributes(out, tags);
            out.setAttr("rank", 1);
        }

        // water_name（节点 bay）
        if (osm && feature.isPoint() && in(natural, "bay")) {
            FeatureCollector.Feature out = pointOrCentroid(features, feature, LAYER_WATER_NAME, 14);
            setNameAttrs(out, tags);
        }

        // POI：按 tilemaker GetPOIRank / WritePOI，rank<=4 在 z12，其余在 z14
        Poi poi = poiRank(tags);
        if (poi != null) {
            FeatureCollector.Feature out = pointOrCentroid(features, feature, LAYER_POI, poi.rank <= 4 ? 12 : 14);
            setNameAttrs(out, tags);
            out.setAttr("rank", poi.rank);
            attr(out, "class", poi.clazz);
            attr(out, "subclass", poi.subclass);
        } else if (osm && feature.canBePolygon() && name != null
                && (building != null || landcover != null || emitLanduse)) {
            // tilemaker way_function 末尾 Catch-all：有名称的建筑/土地利用面输出无 class 的 POI
            FeatureCollector.Feature out = pointOrCentroid(features, feature, LAYER_POI, 14);
            setNameAttrs(out, tags);
            out.setAttr("rank", emitLanduse ? 6 : 25);
        }

        // housenumber（z14）
        String housenumber = str(tags, "addr:housenumber");
        if (housenumber != null) {
            FeatureCollector.Feature out = pointOrCentroid(features, feature, LAYER_HOUSENUMBER, 14);
            attr(out, "housenumber", housenumber);
        }

        // 行政边界：按 admin_level 分级（z4/8/10/12），不写名称
        if (in(boundary, "administrative") && !in(str(tags, "maritime"), "yes") && feature.canBeLine()) {
            int adminLevel = adminLevel(feature, tags);
            FeatureCollector.Feature out = line(features, LAYER_BOUNDARY, minZoomForAdminLevel(adminLevel));
            out.setAttr("admin_level", adminLevel);
            out.setAttr("disputed", in(str(tags, "disputed"), "yes") ? 1 : 0);
            out.setPixelToleranceBelowZoom(12, 0.5);
        }

        // 道路：transportation + transportation_name（按道路等级动态 minzoom）
        if (highway != null && feature.canBeLine()) {
            emitHighway(features, feature, tags, highway, brunnel);
        }

        // 铁路 / 码头 / 轮渡
        if (railway != null && feature.canBeLine()) {
            String service = str(tags, "service");
            FeatureCollector.Feature out = line(features, LAYER_TRANSPORTATION, service != null ? 12 : 9);
            attr(out, "class", railway);
            attr(out, "brunnel", brunnel);
            attr(out, "service", service);
            out.setSortKey(zOrder(tags, railway));
            out.setPixelToleranceBelowZoom(13, 0.5);
            if (name != null) {
                FeatureCollector.Feature nameOut = line(features, LAYER_TRANSPORTATION_NAME, 14);
                setNameAttrs(nameOut, tags);
                nameOut.setAttr("class", "rail");
            }
        }
        if (in(manMade, "pier") && feature.canBePolygon()) {
            FeatureCollector.Feature out = polygon(features, LAYER_TRANSPORTATION, minZoomByArea(areaMeters(feature)));
            out.setAttr("class", "pier");
            out.setSortKey(zOrder(tags, null));
        }
        if (in(route, "ferry") && feature.canBeLine()) {
            FeatureCollector.Feature out = line(features, LAYER_TRANSPORTATION, 9);
            out.setAttr("class", "ferry");
            attr(out, "brunnel", brunnel);
            out.setSortKey(zOrder(tags, null));
            if (name != null) {
                FeatureCollector.Feature nameOut = line(features, LAYER_TRANSPORTATION_NAME, 12);
                setNameAttrs(nameOut, tags);
                nameOut.setAttr("class", "ferry");
            }
        }

        // 水系线：仅 waterwayClasses 且非闭合；命名河 z8，其余 z12
        if (contains(WATERWAY_CLASSES, waterway) && feature.canBeLine()) {
            boolean namedRiver = in(waterway, "river") && name != null;
            FeatureCollector.Feature out = line(features, LAYER_WATERWAY, namedRiver ? 8 : 12);
            out.setAttr("class", waterway);
            out.setAttr("intermittent", in(str(tags, "intermittent"), "yes") ? 1 : 0);
            if (namedRiver) {
                setNameAttrs(out, tags);
            } else {
                attr(out, "brunnel", brunnel);
            }
            out.setPixelToleranceBelowZoom(12, 0.5);

            // tilemaker water_name / water_name_detail：z14 水系名称线
            FeatureCollector.Feature nameOut = line(features, LAYER_WATER_NAME, 14);
            setNameAttrs(nameOut, tags);
            nameOut.setAttr("class", waterway);
        }

        // 机场设施：z11，不写进 transportation
        if (aeroway != null && !contains(AEROWAY_BUILDINGS, aeroway)) {
            FeatureCollector.Feature out = feature.canBePolygon()
                    ? polygon(features, LAYER_AEROWAY, 11)
                    : feature.canBeLine() ? line(features, LAYER_AEROWAY, 11) : null;
            if (out != null) {
                attr(out, "class", aeroway);
                attr(out, "ref", str(tags, "ref"));
            }
        }

        if (feature.canBePolygon()) {
            double area = areaMeters(feature);

            // 水域：闭合水面，按面积分级
            boolean isWater = in(natural, "water", "bay") || in(leisure, "swimming_pool")
                    || in(landuse, "reservoir", "basin") || contains(WATER_CLASSES, waterway);
            if (isWater && !in(str(tags, "covered"), "yes") && !in(str(tags, "wikidata"), "Q192770")) {
                int mz = minZoomByArea(area);
                FeatureCollector.Feature out = polygon(features, LAYER_WATER, mz);
                out.setAttr("class", in(natural, "bay") ? "ocean"
                        : contains(WATER_CLASSES, waterway) ? "river" : "lake");
                if (in(str(tags, "intermittent"), "yes")) {
                    out.setAttr("intermittent", "1");
                }
                if (name != null && in(natural, "water") && !in(str(tags, "water"), "basin", "wastewater")) {
                    FeatureCollector.Feature nameOut = centroid(features, LAYER_WATER_NAME, 14);
                    setNameAttrs(nameOut, tags);
                    nameOut.setAttr("class", "lake");
                }
            }

            // landcover / landuse / park：按面积或固定 minzoom 分级（landcover 优先，二者互斥）
            if (landcover != null) {
                int mz = minZoomByArea(area);
                FeatureCollector.Feature out = polygon(features, LAYER_LANDCOVER, mz);
                out.setAttr("class", LANDCOVER_KEYS.get(landcover));
                out.setAttr("subclass", in(landcover, "wetland") ? firstNonBlank(str(tags, "wetland"), "wetland") : landcover);
                out.setPixelToleranceBelowZoom(13, 0.5);
            }
            if (emitLanduse) {
                int mz = in(landuseValue, "residential")
                        ? (area < 611.5 * 611.5 ? 8 : minZoomByArea(area))
                        : 11;
                FeatureCollector.Feature out = polygon(features, LAYER_LANDUSE, mz);
                out.setAttr("class", landuseValue);
                out.setPixelToleranceBelowZoom(13, 0.5);
            }
            if (in(boundary, "national_park") || in(leisure, "nature_reserve")) {
                FeatureCollector.Feature out = polygon(features, LAYER_PARK, 11);
                attr(out, "class", in(leisure, "nature_reserve") ? leisure : boundary);
                setNameAttrs(out, tags);
            }

            // building：按面积 z13/z14，数值型 3D 高度属性
            if (building != null || (aeroway != null && contains(AEROWAY_BUILDINGS, aeroway)) || in(waterway, "dam")) {
                int mz = minZoomByArea(area);
                FeatureCollector.Feature out = polygon(features, LAYER_BUILDING, Math.max(13, mz));
                attr(out, "colour", str(tags, "colour"));
                if (in(str(tags, "hide_3d"), "yes", "true", "1")) {
                    out.setAttr("hide_3d", true);
                }
                setBuildingHeightAttributes(out, tags);
            }
        }

        // 自定义矢量数据（shapefile/gpkg）无 OSM 语义时兜底，保证不静默丢数据
        if (!osm && !features.iterator().hasNext()) {
            fallback(feature, features, tags);
        }
    }

    /** 道路及其名称（对齐 tilemaker way_function 的 highway 分支）。 */
    private void emitHighway(FeatureCollector features, SourceFeature feature, Map<String, Object> tags,
                             String highway, String brunnel) {
        String construction = str(tags, "construction");
        String access = str(tags, "access");
        String surface = str(tags, "surface");
        String service = str(tags, "service");
        String h = highway;
        String nameClass = highway;
        int minzoom = 99;
        boolean ramp = false;

        if (in(highway, "motorway", "trunk")) {
            minzoom = in(highway, "trunk") ? 5 : 4;
        } else if (in(highway, "primary")) {
            minzoom = 7;
        }
        if (contains(MAIN_ROADS, highway)) {
            minzoom = 9;
        }
        if (contains(MID_ROADS, highway)) {
            minzoom = 11;
        }
        if (contains(MINOR_ROADS, highway)) {
            h = "minor";
            minzoom = 12;
        }
        if (contains(TRACK_ROADS, highway)) {
            h = "track";
            minzoom = 14;
        }
        if (contains(PATH_ROADS, highway)) {
            h = "path";
            minzoom = 14;
        }
        if (in(highway, "service")) {
            minzoom = 12;
        }
        if (contains(LINK_ROADS, highway)) {
            String base = highway.split("_")[0];
            h = base;
            nameClass = base;
            ramp = true;
            minzoom = 11;
        }
        if (in(highway, "construction")) {
            if (contains(CONSTRUCTION_VALUES, construction)) {
                h = construction + "_construction";
                minzoom = in(construction, "service", "track") ? 12 : 11;
            } else {
                h = "minor_construction";
                minzoom = 14;
            }
            nameClass = h;
        }
        if (minzoom > 14) {
            return;
        }

        FeatureCollector.Feature out = line(features, LAYER_TRANSPORTATION, minzoom);
        out.setAttr("class", h);
        attr(out, "brunnel", brunnel);
        if (ramp) {
            out.setAttr("ramp", 1);
        }
        if (in(access, "private", "no")) {
            out.setAttr("access", "no");
        }
        if (contains(PAVED_VALUES, surface)) {
            out.setAttr("surface", "paved");
        } else if (contains(UNPAVED_VALUES, surface)) {
            out.setAttr("surface", "unpaved");
        }
        if (in(highway, "service")) {
            attr(out, "service", service);
        }
        if (in(str(tags, "oneway"), "yes", "1")) {
            out.setAttr("oneway", 1);
        }
        out.setSortKey(zOrder(tags, h));
        out.setPixelToleranceBelowZoom(13, 0.5);

        // transportation_name（config: _name z8 / _name_mid z12 / _name_detail z14）
        int nameMinZoom = in(highway, "motorway", "trunk") ? Math.max(8, minzoom)
                : in(h, "minor", "track", "path", "service") ? 14
                : Math.max(12, minzoom);
        FeatureCollector.Feature nameOut = line(features, LAYER_TRANSPORTATION_NAME, nameMinZoom);
        setNameAttrs(nameOut, tags);
        nameOut.setAttr("class", h);
        nameOut.setAttr("network", "road");
        if (!h.equals(nameClass)) {
            nameOut.setAttr("subclass", nameClass);
        }
        String ref = str(tags, "ref");
        if (ref != null) {
            nameOut.setAttr("ref", ref);
            nameOut.setAttr("ref_length", ref.length());
        }
    }

    /** 几何类型兜底：面 → landuse，线 → transportation，点 → place（仅非 OSM 源）。 */
    private void fallback(SourceFeature feature, FeatureCollector features, Map<String, Object> tags) {
        String clazz = firstNonBlank(str(tags, "class"), str(tags, "fclass"), str(tags, "type"), "generic");
        FeatureCollector.Feature out;
        if (feature.canBePolygon()) {
            out = polygon(features, LAYER_LANDUSE, Math.max(11, minZoomByArea(areaMeters(feature))));
        } else if (feature.canBeLine()) {
            out = line(features, LAYER_TRANSPORTATION, 11);
        } else if (feature.isPoint()) {
            out = pointOrCentroid(features, feature, LAYER_PLACE, 13);
        } else {
            return;
        }
        attr(out, "class", clazz);
        setNameAttrs(out, tags);
    }

    // ---------------------------------------------------------------- 动态 minzoom 规则

    /** 与 tilemaker SetMinZoomByArea 一致：按面积（米²）决定要素出现的最小层级（6～14）。 */
    static int minZoomByArea(double area) {
        for (int zoom = 6; zoom <= 13; zoom++) {
            if (area > AREA_THRESHOLD[zoom - 1]) {
                return zoom;
            }
        }
        return 14;
    }

    private static double areaMeters(SourceFeature feature) {
        try {
            return Math.max(0, feature.areaMeters());
        } catch (GeometryException e) {
            return 0;
        }
    }

    private static int minZoomForPlace(String place, Double population) {
        double pop = population != null ? population : 0;
        return switch (place) {
            case "continent" -> 0;
            case "country" -> pop > 50_000_000 ? 1 : pop > 20_000_000 ? 2 : 3;
            case "state" -> 4;
            case "city" -> 5;
            case "town" -> pop > 8000 ? 7 : 8;
            case "village" -> pop > 2000 ? 9 : 10;
            case "suburb" -> 11;
            case "hamlet" -> 12;
            default -> 13;
        };
    }

    private static int minZoomForAdminLevel(int adminLevel) {
        if (adminLevel >= 3 && adminLevel < 5) {
            return 4;
        }
        if (adminLevel >= 5 && adminLevel < 7) {
            return 8;
        }
        if (adminLevel == 7) {
            return 10;
        }
        if (adminLevel >= 8) {
            return 12;
        }
        return 2;
    }

    private static int adminLevel(SourceFeature feature, Map<String, Object> tags) {
        int level = 11;
        Double own = parseHeight(tags.get("admin_level"));
        if (own != null) {
            level = Math.min(level, own.intValue());
        }
        if (feature.hasRelationInfo()) {
            for (var member : feature.relationInfo(OsmRelationInfo.class)) {
                if (member.relation() instanceof WithTags relation) {
                    Map<String, Object> relTags = relation.tags();
                    if (in(str(relTags, "type"), "boundary") && in(str(relTags, "boundary"), "administrative")) {
                        Double relLevel = parseHeight(relTags.get("admin_level"));
                        if (relLevel != null) {
                            level = Math.min(level, relLevel.intValue());
                        }
                    }
                }
            }
        }
        return level;
    }

    private record Poi(int rank, String clazz, String subclass) {
    }

    /** 与 tilemaker GetPOIRank 一致：命中 poiTags 或 shop 时给出 rank/class/subclass。 */
    private static Poi poiRank(Map<String, Object> tags) {
        for (String key : POI_KEY_ORDER) {
            String value = str(tags, key);
            if (value != null && contains(POI_TAG_VALUES.get(key), value)) {
                String clazz = POI_CLASSES.getOrDefault(value, key);
                return new Poi(POI_CLASS_RANKS.getOrDefault(clazz, 25), clazz, value);
            }
        }
        String shop = str(tags, "shop");
        if (shop != null && !shop.isBlank()) {
            return new Poi(POI_CLASS_RANKS.get("shop"), "shop", shop);
        }
        return null;
    }

    private static int zOrder(Map<String, Object> tags, String highwayClass) {
        int order = 0;
        if (in(str(tags, "bridge"), "yes")) {
            order += 10;
        } else if (in(str(tags, "tunnel"), "yes")) {
            order -= 10;
        }
        Double layer = parseHeight(tags.get("layer"));
        if (layer != null) {
            order += Math.max(-7, Math.min(7, layer.intValue())) * 10;
        }
        int hwClass = 3;
        if (in(highwayClass, "motorway")) {
            hwClass = 9;
        } else if (in(highwayClass, "trunk")) {
            hwClass = 8;
        } else if (in(highwayClass, "primary")) {
            hwClass = 6;
        } else if (in(highwayClass, "secondary")) {
            hwClass = 5;
        } else if (in(highwayClass, "tertiary")) {
            hwClass = 4;
        }
        return order + hwClass;
    }

    // ---------------------------------------------------------------- 构建器与属性工具

    private static FeatureCollector.Feature polygon(FeatureCollector features, String layer, int minZoom) {
        return features.polygon(layer).setMinZoom(minZoom).setBufferPixels(4);
    }

    private static FeatureCollector.Feature line(FeatureCollector features, String layer, int minZoom) {
        return features.line(layer).setMinZoom(minZoom).setBufferPixels(4);
    }

    /**
     * 点要素不设 buffer（对齐 tilemaker 的 node:Layer）；面质心保留 16px buffer
     * （近似 tilemaker 的 way:LayerAsCentroid 跨瓦片重复，避免接缝处标签丢失且不显著增大瓦片）。
     */
    private static FeatureCollector.Feature centroid(FeatureCollector features, String layer, int minZoom) {
        return features.centroid(layer).setMinZoom(minZoom).setBufferPixels(16);
    }

    private static FeatureCollector.Feature pointOrCentroid(FeatureCollector features, SourceFeature feature,
                                                            String layer, int minZoom) {
        return feature.isPoint()
                ? features.point(layer).setMinZoom(minZoom).setBufferPixels(0)
                : centroid(features, layer, minZoom);
    }

    private static void attr(FeatureCollector.Feature out, String key, Object value) {
        if (value != null && !value.toString().isBlank()) {
            out.setAttr(key, value);
        }
    }

    /** tilemaker SetNameAttributes（preferred_language=nil，仅写 name；保留 name_en/name:zh 兼容旧样式）。 */
    private static void setNameAttrs(FeatureCollector.Feature out, Map<String, Object> tags) {
        attr(out, "name", firstNonBlank(str(tags, "name"), str(tags, "name:en")));
        attr(out, "name_en", str(tags, "name:en"));
        attr(out, "name:zh", str(tags, "name:zh"));
    }

    /** tilemaker SetEleAttributes：ele / ele_ft 均为整数数值。 */
    private static void setEleAttributes(FeatureCollector.Feature out, Map<String, Object> tags) {
        Double ele = parseHeight(tags.get("ele"));
        if (ele != null) {
            long meter = (long) Math.floor(ele);
            out.setAttr("ele", meter);
            out.setAttr("ele_ft", (long) Math.floor(meter * 3.2808399));
        }
    }

    /**
     * 与 tilemaker {@code SetBuildingHeightAttributes} 对齐：为每个建筑物写出数值型
     * {@code render_height} / {@code render_min_height}（米），供 MapLibre 3D 建筑直接消费。
     */
    static void setBuildingHeightAttributes(FeatureCollector.Feature out, Map<String, Object> tags) {
        Double height = parseHeight(tags.get("height"));
        Double minHeight = parseHeight(tags.get("min_height"));
        Double levels = parseHeight(tags.get("building:levels"));
        Double minLevel = parseHeight(tags.get("building:min_level"));
        if (height == null) {
            height = parseHeight(tags.get("render_height"));
        }
        if (minHeight == null) {
            minHeight = parseHeight(tags.get("render_min_height"));
        }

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

    // ---------------------------------------------------------------- 属性归一（非 OSM 数据源）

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
        if (contains(HIGHWAY_CLASSES, value)) {
            return "highway";
        }
        if (contains(WATERWAY_CLASSES, value)) {
            return "waterway";
        }
        if (contains(RAILWAY_CLASSES, value)) {
            return "railway";
        }
        if (contains(NATURAL_CLASSES, value)) {
            return "natural";
        }
        if (contains(LANDUSE_CLASSES, value)) {
            return "landuse";
        }
        if (contains(PLACE_CLASSES, value)) {
            return "place";
        }
        return null;
    }

    // ---------------------------------------------------------------- 通用函数

    private static String brunnel(Map<String, Object> tags) {
        if (in(str(tags, "bridge"), "yes")) {
            return "bridge";
        }
        if (in(str(tags, "tunnel"), "yes")) {
            return "tunnel";
        }
        if (in(str(tags, "ford"), "yes")) {
            return "ford";
        }
        return null;
    }

    private static Set<String> values(String csv) {
        return Arrays.stream(csv.split(","))
                .map(String::trim)
                .filter(value -> !value.isEmpty())
                .collect(Collectors.toUnmodifiableSet());
    }

    private static Map<String, String> pairs(String csv) {
        Map<String, String> result = new LinkedHashMap<>();
        for (String pair : csv.split(",")) {
            String[] kv = pair.trim().split("=", 2);
            if (kv.length == 2) {
                result.put(kv[0].trim(), kv[1].trim());
            }
        }
        return Map.copyOf(result);
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }

    private static boolean contains(Set<String> set, String value) {
        return value != null && set.contains(value);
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

    private static String str(Map<String, Object> tags, String key) {
        Object value = tags.get(key);
        return value == null ? null : value.toString();
    }
}
