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

package io.github.qmjy.mapserver.data;

import lombok.Getter;

/**
 * 由 SPI 工厂声明的数据源类型。
 *
 * <p>格式与具体的加载实现解耦：{@link MapDataSourceFinder} 只按
 * {@code META-INF/services} 中注册的工厂与参数做发现，不硬编码任何 {@code if (endsWith(...))} 分支。</p>
 */
@Getter
public enum DataSourceKind {

    MBTILES("MBTiles", "mbtiles"),
    /** 同时覆盖 .tpk 与 .tpkx（开放式 tile package 规范）。 */
    TPK("Esri Tile Package", "tpk"),
    VTPK("Esri Vector Tile Package", "vtpk"),
    SHAPEFILE("Shapefile", "shp"),
    GPKG("GeoPackage", "gpkg"),
    GEOJSON("GeoJSON", "geojson"),
    OSM_PBF("OSM PBF", "osm.pbf");

    private final String displayName;
    private final String format;

    DataSourceKind(String displayName, String format) {
        this.displayName = displayName;
        this.format = format;
    }
}
