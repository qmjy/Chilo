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

package io.github.qmjy.mapserver.config;

import io.github.qmjy.mapserver.MapServerDataCenter;
import io.github.qmjy.mapserver.data.DataSourceHandle;
import io.github.qmjy.mapserver.data.MapDataSourceFinder;
import io.github.qmjy.mapserver.service.AsyncService;
import io.github.qmjy.mapserver.tiling.SourceLayout;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.File;
import java.util.Locale;
import java.util.Set;

@Component
@Order(value = 1)
public class DataSourceApplicationRunner implements ApplicationRunner {
    private static final Logger logger = LoggerFactory.getLogger(DataSourceApplicationRunner.class);

    private final AppConfig appConfig;
    private final AsyncService asyncService;
    private final MapServerDataCenter dataCenter;


    public DataSourceApplicationRunner(AppConfig appConfig, AsyncService asyncService, MapServerDataCenter dataCenter) {
        this.appConfig = appConfig;
        this.asyncService = asyncService;
        this.dataCenter = dataCenter;
    }

    @Override
    public void run(ApplicationArguments args) throws Exception {
        if (StringUtils.hasLength(appConfig.getDataPath())) {
            File dataFolder = new File(appConfig.getDataPath());
            if (dataFolder.isDirectory() && dataFolder.exists()) {
                wrapFontsFile(dataFolder);
                wrapMapFile(dataFolder);
                indexPoi(dataFolder);
            }
        }
    }

    private void indexPoi(File dataFolder) {
        File tilesetsFolder = new File(dataFolder, "poi");
        File[] files = tilesetsFolder.listFiles(file -> file.getName().endsWith(".osm.csv") && !file.isDirectory());
        if (files != null) {
            for (File csvFile : files) {
                logger.info("Index poi file: {}", csvFile.getName());
                asyncService.indexPoi(csvFile);
            }
        }
    }

    /**
     * 按 GeoTools SPI 工厂声明的扩展名扫描数据目录，不再为每种格式写死 {@code endsWith} 分支。
     *
     * <p>扫描根目录由 {@link SourceLayout#scanRoots(File)} 统一给出：{@code source} 根目录、
     * {@code source/osm.pbf}、{@code source/shapefile}、{@code source/gpkg} 及其二级目录，
     * 外加瓦片产物目录 {@code tilesets}；旧版直接放在 datapath 下的格式目录不再扫描。</p>
     */
    private void wrapMapFile(File dataFolder) {
        Set<String> extensions = MapDataSourceFinder.getFileExtensions();
        try {
            for (File folder : SourceLayout.scanRoots(dataFolder)) {
                File[] files = folder.listFiles();
                if (files == null) {
                    continue;
                }
                for (File file : files) {
                    if (file.isDirectory()) {
                        // 松散式瓦片目录不是文件型 SPI 数据源，保留原有目录模型
                        if (SourceLayout.TILESETS_FOLDER.equals(folder.getName())) {
                            try {
                                dataCenter.initTilesOfDir(file);
                            } catch (RuntimeException e) {
                                logger.warn("加载瓦片目录失败 {}：{}", file.getName(), e.getMessage());
                            }
                        }
                        continue;
                    }
                    String name = file.getName().toLowerCase(Locale.ROOT);
                    if (extensions.stream().noneMatch(name::endsWith)) {
                        continue;
                    }
                    loadViaSpi(file);
                }
            }
        } finally {
            dataCenter.setInitialized(true);
        }
    }

    /** 走数据中心的前置去重入口，避免多个扫描根出现同名文件时重复 SPI 打开。 */
    private void loadViaSpi(File file) {
        try {
            if (!dataCenter.loadDataSource(file)) {
                return;
            }
            DataSourceHandle handle = dataCenter.getDataSources().get(file.getName());
            if (handle != null) {
                afterLoaded(handle);
            }
        } catch (RuntimeException e) {
            // 单个损坏/不兼容的数据源不能中断整轮启动扫描，否则后续存量瓦片都不会出现在列表里
            logger.warn("跳过无法加载的数据源 {}：{}", file.getName(), e.getMessage());
        }
    }

    /** 数据源特有、且不属于 SPI 加载职责的后续任务。 */
    private void afterLoaded(DataSourceHandle handle) {
        switch (handle.getKind()) {
            case MBTILES -> {
                if (appConfig.isEnablePoiExtractMvt()) {
                    asyncService.asyncMbtilesToPOI(handle.getFile());
                }
            }
            case GEOJSON -> {
                // data format from https://osm-boundaries.com/：GeoJSON 由 SPI 认领后再建行政区划索引
                logger.info("Load boundary file: {}", handle.getName());
                dataCenter.initBoundaryFile(handle.getFile());
            }
            case OSM_PBF -> {
                if (appConfig.isEnablePlanning()) {
                    asyncService.loadOsmPbfRoute(handle.getFile());
                }
            }
            default -> {
            }
        }
    }

    private void wrapFontsFile(File dataFolder) {
        File[] fontFolders = new File(dataFolder, "fonts").listFiles(File::isDirectory);
        if (fontFolders == null) {
            return;
        }
        for (File fontFolder : fontFolders) {
            dataCenter.initFontsFile(fontFolder);
        }
    }
}
