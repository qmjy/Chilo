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

package io.github.qmjy.mapserver;

import com.graphhopper.GraphHopper;
import io.github.qmjy.mapserver.config.AppConfig;
import io.github.qmjy.mapserver.data.DataSourceHandle;
import io.github.qmjy.mapserver.data.DataSourceKind;
import io.github.qmjy.mapserver.data.MapDataSourceFinder;
import io.github.qmjy.mapserver.model.*;
import io.github.qmjy.mapserver.spec.mapbox.TileJSON;
import jakarta.annotation.PreDestroy;
import lombok.Getter;
import lombok.Setter;
import org.geotools.api.data.DataStore;
import org.geotools.api.data.SimpleFeatureSource;
import org.geotools.api.feature.simple.SimpleFeature;
import org.geotools.data.simple.SimpleFeatureIterator;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.MultiPolygon;
import org.locationtech.jts.geom.Polygon;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 地图数据库服务工具
 */
@Component
public class MapServerDataCenter {

    private static final Logger logger = LoggerFactory.getLogger(MapServerDataCenter.class);


    /**
     * 瓦片数据库文件模型
     */
    @Getter
    private final Map<String, AbstractTile> tilesMap = new ConcurrentHashMap<>();
    /**
     * 不会再被加载的文件列表
     */
    private final Set<String> removedTiles = ConcurrentHashMap.newKeySet();

    /**
     * 重建期间暂时屏蔽的文件名；与「永久失效文件」{@link #removedTiles} 分开，
     * 避免产物生成后无法登记。
     */
    private final Set<String> rebuilding = ConcurrentHashMap.newKeySet();

    /** 按文件名加锁，保证「去重检查 → SPI 打开 → 登记」与释放操作互斥。 */
    private final Map<String, Object> dataSourceLocks = new ConcurrentHashMap<>();

    /**
     * 由 GeoTools SPI 工厂创建的要素数据源（shapefile / gpkg / geojson）。
     * 按 {@code DataAccess#dispose()} 约定，在应用关闭时统一释放。
     */
    private final Map<String, DataStore> shpDataStores = new ConcurrentHashMap<>();

    /**
     * 由 SPI 发现并接管的全部数据源句柄（含 osm.pbf 这类不产生 DataStore 的格式）。
     */
    @Getter
    private final Map<String, DataSourceHandle> dataSources = new ConcurrentHashMap<>();

    /**
     * 字体文件模型
     */
    @Getter
    private final Map<String, FontsFileModel> fontsMap = new ConcurrentHashMap<>();

    /**
     * 行政区划数据。key:行政级别、value:区划对象列表
     */
    @Getter
    private final Map<Integer, List<SimpleFeature>> administrativeDivisionLevel = new HashMap<>();

    /**
     * 行政区划数据。key:区划ID、value:区划对象
     */
    @Getter
    private final Map<Integer, SimpleFeature> administrativeDivision = new HashMap<>();
    /**
     * 行政区划层级树
     */
    @Getter
    private AdministrativeDivisionNode simpleAdminDivision;

    @Getter
    private final Map<String, GraphHopper> hopperMap = new HashMap<>();

    @Getter
    @Setter
    private boolean mapnikReady = false;

    /**
     * 初始化完成后再启动扫描
     */
    @Getter
    @Setter
    private boolean initialized = false;


    /**
     * 通过 GeoTools SPI 加载一个数据源并登记到数据中心。
     *
     * @param file 数据文件
     * @return 是否成功登记
     */
    public boolean loadDataSource(File file) {
        String name = file.getName();
        synchronized (lockFor(name)) {
            // 去重必须早于 SPI 打开：瓦片包模型在构造函数里就会打印日志并解析包内元数据，
            // 若等到 registerDataSource() 再判断，定时扫描的每一轮都会重复加载后立即丢弃。
            // 同时按文件名加锁，避免切片重建与 10 秒增量扫描并发打开同一文件后互相释放连接。
            if (tilesMap.containsKey(name) || dataSources.containsKey(name)
                    || removedTiles.contains(name) || rebuilding.contains(name)) {
                return false;
            }
            try {
                return MapDataSourceFinder.getDataStore(file).map(this::registerDataSourceLocked).orElse(false);
            } catch (IOException e) {
                logger.error("SPI 数据源加载失败：{}，{}", name, e.getMessage());
                return false;
            } catch (RuntimeException e) {
                logger.warn("SPI 数据源解析异常，已跳过：{}，{}", name, e.getMessage());
                return false;
            }
        }
    }

    /**
     * 接管 SPI 句柄的所有权：瓦片包进 {@link #tilesMap}，GeoTools {@link DataStore} 进要素数据源表。
     */
    public boolean registerDataSource(DataSourceHandle handle) {
        if (handle == null) {
            return false;
        }
        synchronized (lockFor(handle.getName())) {
            return registerDataSourceLocked(handle);
        }
    }

    private boolean registerDataSourceLocked(DataSourceHandle handle) {
        if (handle == null || !handle.isValid()) {
            if (handle != null) {
                handle.close();
            }
            return false;
        }
        String name = handle.getName();
        if (handle.getTileModel().isPresent()) {
            if (tilesMap.containsKey(name)) {
                handle.close();
                return false;
            }
            removedTiles.remove(name);
            rebuilding.remove(name);
            tilesMap.put(name, handle.getTileModel().get());
        } else if (handle.getDataStore().isPresent()) {
            DataStore previous = shpDataStores.put(name, handle.getDataStore().get());
            if (previous != null) {
                previous.dispose();
            }
        }
        handle.retain();
        dataSources.put(name, handle);
        logger.info("SPI 数据源已加载 [{}]：{}", handle.getKind().getFormat(), name);
        return true;
    }

    private Object lockFor(String name) {
        return dataSourceLocks.computeIfAbsent(name, ignored -> new Object());
    }

    public void initJdbcTemplate(File mbtiles) {
        if (!tilesMap.containsKey(mbtiles.getName())) {
            logger.info("Try to load tile of mbtiles: {}", mbtiles.getName());
            loadDataSource(mbtiles);
        }
    }

    public void initTilesOfDir(File file) {
        if (!tilesMap.containsKey(file.getName())) {
            logger.info("Try to load tile from folder: {}", file.getName());
            TileOfDir dbFileModel = new TileOfDir(file);
            if (dbFileModel.isValid()) {
                tilesMap.put(file.getName(), dbFileModel);
            }
        }
    }


    /**
     * 按 SPI 工厂认领的结果索引 Esri 瓦片包（tpk / tpkx / vtpk）。
     */
    public void indexArcgisTpk(File tilesetsFolder) {
        File[] files = tilesetsFolder.listFiles(File::isFile);
        if (files == null) {
            return;
        }
        for (File candidate : files) {
            MapDataSourceFinder.findFactory(candidate)
                    .filter(factory -> factory.getKind() == DataSourceKind.TPK
                            || factory.getKind() == DataSourceKind.VTPK)
                    .ifPresent(factory -> indexTpk(candidate));
        }
    }

    /**
     * 预加载 tpk
     *
     * @param tpk tpk 文件
     */
    public void indexTpk(File tpk) {
        synchronized (lockFor(tpk.getName())) {
            if (tilesMap.containsKey(tpk.getName()) || removedTiles.contains(tpk.getName())) {
                return;
            }
        }
        logger.info("Try to load tile of tpk: {}", tpk.getName());
        if (!loadDataSource(tpk)) {
            removedTiles.add(tpk.getName());
        }
    }

    public void initShapefile(File shapefile) {
        loadDataSource(shapefile);
    }

    public DataStore getShpDataStores(String shapefile) {
        return shpDataStores.get(shapefile);
    }

    /**
     * 应用关闭时按 GeoTools 约定释放所有 DataStore 与瓦片包资源。
     */
    @PreDestroy
    public void shutdown() {
        shpDataStores.values().forEach(DataStore::dispose);
        shpDataStores.clear();
        tilesMap.values().forEach(AbstractTile::releaseResource);
        tilesMap.clear();
        dataSources.clear();
    }

    public void initHopper(String fileName, GraphHopper hopper) {
        hopperMap.put(fileName, hopper);
    }

    public void initMapnik(boolean ready) {
        setMapnikReady(ready);
    }


    /**
     * 初始化字体库文件
     *
     * @param fontFolder 字体文件目录
     */
    public void initFontsFile(File fontFolder) {
        fontsMap.put(fontFolder.getName(), new FontsFileModel(fontFolder));
    }

    /**
     * 加载 GeoJSON 格式的行政区划边界数据。
     *
     * <p>文件先由 {@link MapDataSourceFinder} 的 SPI 工厂认领并解析成 GeoTools
     * {@link DataStore}（见 {@link io.github.qmjy.mapserver.data.impl.GeoJsonDataSourceFactory}），
     * 这里只从已登记句柄读取要素，不自行 new reader，避免重复解析与流泄漏。</p>
     *
     * @param boundary 行政区划边界
     */
    public void initBoundaryFile(File boundary) {
        DataSourceHandle handle = dataSources.get(boundary.getName());
        if (handle == null) {
            loadDataSource(boundary);
            handle = dataSources.get(boundary.getName());
        }
        if (handle == null || handle.getKind() != DataSourceKind.GEOJSON || handle.getDataStore().isEmpty()) {
            logger.warn("跳过未由 GeoJSON SPI 工厂认领的边界文件：{}", boundary.getName());
            return;
        }

        DataStore dataStore = handle.getDataStore().get();
        try {
            String[] typeNames = dataStore.getTypeNames();
            if (typeNames.length == 0) {
                logger.warn("GeoJSON 中没有要素：{}", boundary.getName());
                return;
            }
            SimpleFeatureSource source = dataStore.getFeatureSource(typeNames[0]);
            try (SimpleFeatureIterator features = source.getFeatures().features()) {
                while (features.hasNext()) {
                    SimpleFeature feature = features.next();
                    Integer osmId = intAttribute(feature, "osm_id");
                    if (osmId == null) {
                        // 普通 GeoJSON（无 osm_id）只登记数据源，不进入行政区划索引
                        continue;
                    }
                    administrativeDivision.put(osmId, feature);

                    Integer adminLevel = intAttribute(feature, "admin_level");
                    int level = adminLevel == null ? -1 : adminLevel;
                    administrativeDivisionLevel.computeIfAbsent(level, key -> new ArrayList<>()).add(feature);
                }
            }
            packageModel();
        } catch (IOException e) {
            logger.error("Read OSM file failed：{}", boundary.getAbsolutePath());
        }
    }

    /**
     * GeoJSON reader 会把数值解析成 Integer/Long/String，统一转换为 int。
     */
    private static Integer intAttribute(SimpleFeature feature, String name) {
        Object value = feature.getAttribute(name);
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value instanceof String text) {
            try {
                return Integer.valueOf(text.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private void packageModel() {
        // 允许多个边界文件依次加载，每次基于当前全量索引重建树
        simpleAdminDivision = null;
        if (administrativeDivision.isEmpty()) {
            return;
        }
        if (isOldVersion()) {
            // 老版本数据靠 parents 全路径建树：HashMap 迭代顺序不保证第一个要素的链路完整，
            // 需挑选一条父级要素齐备的链路作为根，否则会拿到 null 要素并中断启动。
            for (SimpleFeature feature : administrativeDivision.values()) {
                simpleAdminDivision = initRootNode(feature);
                if (simpleAdminDivision != null) {
                    break;
                }
            }
            if (simpleAdminDivision == null) {
                logger.warn("OSMB parents 链路均不完整，跳过行政区划树构建（要素数：{}）",
                        administrativeDivision.size());
                return;
            }
            administrativeDivision.values().forEach(feature -> {
                Object parentsObj = feature.getAttribute("parents");
                if (parentsObj != null) {
                    packageAdminTreeByParents(feature, parentsObj);
                }
            });
        } else {
            List<Integer> levelList = administrativeDivisionLevel.keySet().stream().sorted().toList();
            for (int i = 0; i < levelList.size(); i++) {
                Integer currentLevel = levelList.get(i);
                List<SimpleFeature> currentLevelFeatures = administrativeDivisionLevel.get(currentLevel);
                if (currentLevelFeatures.isEmpty()) {
                    continue;
                }
                if (i == 0) {
                    //TODO 假设根节点只有一个
                    SimpleFeature first = currentLevelFeatures.getFirst();
                    simpleAdminDivision = new AdministrativeDivisionNode(first, -1);
                } else if (simpleAdminDivision != null) {
                    Integer upperLevel = levelList.get(i - 1);
                    List<SimpleFeature> upperLevelFeatures = administrativeDivisionLevel.get(upperLevel);

                    for (SimpleFeature currentLevelFeature : currentLevelFeatures) {
                        int osmId = getParentId(currentLevelFeature, upperLevelFeatures);
                        if (osmId != -1) {
                            appendToAdminNode(simpleAdminDivision, osmId, currentLevelFeature);
                        }
                    }
                }
            }
        }
    }

    private void appendToAdminNode(AdministrativeDivisionNode simpleAdminDivision, int osmId, SimpleFeature currentLevelFeature) {
        List<AdministrativeDivisionNode> children = simpleAdminDivision.getChildren();
        if (simpleAdminDivision.getId() == osmId) {
            children.add(new AdministrativeDivisionNode(currentLevelFeature, osmId));
            return;
        }
        for (AdministrativeDivisionNode child : children) {
            appendToAdminNode(child, osmId, currentLevelFeature);
        }
    }

    private int getParentId(SimpleFeature currentLevelFeature, List<SimpleFeature> upperLevelFeatures) {
        Object currentGeometry = currentLevelFeature.getAttribute("geometry");
        if (!(currentGeometry instanceof Geometry target)) {
            return -1;
        }
        for (SimpleFeature upperLevelFeature : upperLevelFeatures) {
            Object geometry = upperLevelFeature.getAttribute("geometry");
            if (geometry instanceof Polygon || geometry instanceof MultiPolygon) {
                Geometry g = (Geometry) geometry;
                if (g.covers(target)) {
                    Integer osmId = intAttribute(upperLevelFeature, "osm_id");
                    return osmId == null ? -1 : osmId;
                }
            }
        }
        return -1;
    }


    /**
     * 抽取一个判断数据是否为老版本，老版本数据才有parents属性
     *
     * @return 是否为老版本数据
     */
    private boolean isOldVersion() {
        if (administrativeDivision.isEmpty()) {
            return false;
        }
        Map.Entry<Integer, SimpleFeature> next = administrativeDivision.entrySet().iterator().next();
        return next.getValue().getAttribute("parents") != null;
    }

    private void packageAdminTreeByParents(SimpleFeature feature, Object parentsObj) {
        if (simpleAdminDivision == null) {
            return;
        }
        String[] parents = parentsObj.toString().split(",");
        Integer firstParent = parseInt(parents[0]);
        if (firstParent == null) {
            return;
        }
        AdministrativeDivisionNode tempNode = new AdministrativeDivisionNode(feature, firstParent);
        Integer osmId = intAttribute(feature, "osm_id");
        int featureId = osmId == null ? -1 : osmId;

        for (int i = 0; i < parents.length; i++) {
            Integer parentId = parseInt(parents[i]);
            if (parentId == null) {
                continue;
            }
            Optional<AdministrativeDivisionNode> nodeOpt = findNode(simpleAdminDivision, parentId);
            if (nodeOpt.isPresent()) {
                AdministrativeDivisionNode child = nodeOpt.get();
                //如果父节点已经在早期全路径时构造过了，则不需要再追加此单节点。
                if (!contains(child, featureId)) {
                    child.getChildren().add(tempNode);
                }
                return;
            }
            if (i + 1 >= parents.length) {
                logger.warn("OSMB parents 链路到顶仍未找到父节点 osm_id={}，要素 {} 不挂载", parentId, featureId);
                return;
            }
            Integer upperId = parseInt(parents[i + 1]);
            SimpleFeature upperFeature = upperId == null ? null : administrativeDivision.get(parentId);
            if (upperId == null || upperFeature == null) {
                logger.warn("OSMB parents 链路要素缺失 osm_id={}，要素 {} 不挂载", parentId, featureId);
                return;
            }
            AdministrativeDivisionNode tmp = new AdministrativeDivisionNode(upperFeature, upperId);
            tmp.getChildren().add(tempNode);
            tempNode = tmp;
        }
    }

    private boolean contains(AdministrativeDivisionNode child, int parentId) {
        for (AdministrativeDivisionNode item : child.getChildren()) {
            if (item.getId() == parentId) {
                return true;
            }
        }
        return false;
    }


    /**
     * 由 parents 全路径构造根节点；链路上的父级要素缺失时返回 {@code null}，由调用方换一条链路重试。
     */
    private AdministrativeDivisionNode initRootNode(SimpleFeature feature) {
        Object parents = feature.getAttribute("parents");
        if (parents == null) {
            return new AdministrativeDivisionNode(feature, -1);
        }
        String[] split = parents.toString().split(",");
        List<AdministrativeDivisionNode> children = new ArrayList<>();
        AdministrativeDivisionNode tmp = null;
        for (int i = 0; i < split.length; i++) {
            Integer osmId = parseInt(split[i]);
            SimpleFeature parent = osmId == null ? null : administrativeDivision.get(osmId);
            if (parent == null) {
                logger.warn("OSMB 边界数据缺少 parents 链路中的要素 osm_id={}，跳过该链路", split[i].trim());
                return null;
            }
            boolean isRoot = i + 1 >= split.length;
            Integer nextParent = isRoot ? null : parseInt(split[i + 1]);
            tmp = new AdministrativeDivisionNode(parent, nextParent == null ? -1 : nextParent);
            tmp.setChildren(children);
            if (!isRoot) {
                children = new ArrayList<>();
                children.add(tmp);
            }
        }
        return tmp;
    }

    /**
     * parents 中的 ID 统一按整数解析，容忍空格与非数字片段。
     */
    private static Integer parseInt(String value) {
        try {
            return Integer.valueOf(value.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private Optional<AdministrativeDivisionNode> findNode(AdministrativeDivisionNode tmp, int parentId) {
        if (tmp == null) {
            return Optional.empty();
        }
        if (tmp.getId() == parentId) {
            return Optional.of(tmp);
        }
        List<AdministrativeDivisionNode> children = tmp.getChildren();
        for (AdministrativeDivisionNode item : children) {
            if (item.getId() == parentId) {
                return Optional.of(item);
            } else {
                Optional<AdministrativeDivisionNode> childOpt = findNode(item, parentId);
                if (childOpt.isPresent()) {
                    return childOpt;
                }
            }
        }
        return Optional.empty();
    }


    /**
     * 通过文件名获取数据源
     *
     * @param fileName 数据库文件名称
     * @return 数据库数据源
     */
    public Optional<JdbcTemplate> getDataSource(String fileName) {
        if (StringUtils.hasLength(fileName)) {
            AbstractTile model = tilesMap.get(fileName);
            if (model instanceof TileOfMbtiles m) {
                JdbcTemplate jdbcTemplate = m.ensureJdbcTemplate();
                return jdbcTemplate == null ? Optional.empty() : Optional.of(jdbcTemplate);
            }
        }
        return Optional.empty();
    }

    public void releaseDataSource(String fileName) {
        if (!StringUtils.hasLength(fileName)) {
            return;
        }
        synchronized (lockFor(fileName)) {
            // SPI 句柄已被数据中心接管，这里同步移除登记并释放要素数据源，避免留下失效引用
            DataSourceHandle handle = dataSources.remove(fileName);
            if (handle != null) {
                handle.getDataStore().ifPresent(store -> {
                    shpDataStores.remove(fileName, store);
                    store.dispose();
                });
            }
            if (fileName.endsWith(AppConfig.FILE_EXTENSION_NAME_MBTILES)
                    || fileName.endsWith(AppConfig.FILE_EXTENSION_NAME_TPK)
                    || fileName.endsWith(AppConfig.FILE_EXTENSION_NAME_TPKX)
                    || fileName.endsWith(AppConfig.FILE_EXTENSION_NAME_VTPK)) {
                AbstractTile tileSource = tilesMap.remove(fileName);
                if (tileSource != null) {
                    tileSource.releaseResource();
                }
            }
        }
    }

    /**
     * 重建同名瓦片集前调用：释放旧句柄并暂时屏蔽增量扫描，
     * 避免旧文件重新被打开后锁住 Windows 文件句柄或继续对外提供陈旧瓦片。
     * 成功登记新产物时会自动解除屏蔽；失败时需调用 {@link #clearSuppression(String)}。
     */
    public void suppressUntilRegistered(String fileName) {
        if (!StringUtils.hasLength(fileName)) {
            return;
        }
        synchronized (lockFor(fileName)) {
            releaseDataSource(fileName);
            rebuilding.add(fileName);
        }
    }

    /** 解除重建期间的临时屏蔽，使产物可以被正常登记。 */
    public void clearSuppression(String fileName) {
        if (StringUtils.hasLength(fileName)) {
            synchronized (lockFor(fileName)) {
                rebuilding.remove(fileName);
            }
        }
    }

    /**
     * 返回瓦片文件对象
     *
     * @param fileName 瓦片集文件名称
     * @return 瓦片集文件对象
     */
    public AbstractTile getTilesFileModel(String fileName) {
        return tilesMap.get(fileName);
    }


    /**
     * 返回瓦片数据库文件的元数据
     *
     * @param fileName 瓦片数据库文件名
     * @return 瓦片元数据
     */
    public TileJSON getTileMetaData(String fileName) {
        if (StringUtils.hasLength(fileName)) {
            AbstractTile model = tilesMap.get(fileName);
            if (model != null) {
                return model.getTileJSON();
            }
        }
        return null;
    }


    /**
     * 获取字符文件目录
     *
     * @param fontName 字体文件名
     * @return 字体文件目录
     */
    public Optional<FontsFileModel> getFontFolder(String fontName) {
        if (StringUtils.hasLength(fontName)) {
            FontsFileModel fontsFileModel = fontsMap.get(fontName);
            if (fontsFileModel != null) {
                return Optional.of(fontsFileModel);
            }
        }
        return Optional.empty();
    }
}
