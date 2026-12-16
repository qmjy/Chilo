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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

@Component
@Order(value = 1)
public class DataSourceApplicationRunner implements ApplicationRunner {
    private static final Logger logger = LoggerFactory.getLogger(DataSourceApplicationRunner.class);

    /** 数据目录下按 README 约定存放各类数据源的子目录。 */
    private static final List<String> DATA_FOLDERS = List.of(
            "tilesets", "gpkg", "osm.pbf", "shapefile", "geojson", "OSMB");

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
     */
    private void wrapMapFile(File dataFolder) {
        Set<String> extensions = MapDataSourceFinder.getFileExtensions();
        for (String folderName : DATA_FOLDERS) {
            File folder = new File(dataFolder, folderName);
            File[] files = folder.listFiles();
            if (files == null) {
                continue;
            }
            for (File file : files) {
                if (file.isDirectory()) {
                    // 松散式瓦片目录不是文件型 SPI 数据源，保留原有目录模型
                    if ("tilesets".equals(folderName)) {
                        dataCenter.initTilesOfDir(file);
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
        dataCenter.setInitialized(true);
    }

    private void loadViaSpi(File file) {
        try {
            Optional<DataSourceHandle> found = MapDataSourceFinder.getDataStore(file);
            if (found.isEmpty()) {
                return;
            }
            DataSourceHandle handle = found.get();
            if (!dataCenter.registerDataSource(handle)) {
                handle.close();
                return;
            }
            afterLoaded(handle);
        } catch (IOException e) {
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
