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

package io.github.qmjy.mapserver.config;


import lombok.Getter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;


@Getter
@Component
public class AppConfig {

    public static final String FILE_EXTENSION_NAME_MBTILES = ".mbtiles";
    /**
     * 矢量瓦片包，存储矢量数据而非栅格瓦片
     */
    public static final String FILE_EXTENSION_NAME_TPK = ".tpk";
    public static final String FILE_EXTENSION_NAME_TPKX = ".tpkx";
    public static final String FILE_EXTENSION_NAME_VTPK = ".vtpk";
    /**
     * 地图包，包含地图文档和引用的数据
     */
    public static final String FILE_EXTENSION_NAME_MPK = ".mpk";
    /**
     * 定位器包，包含地理编码数据
     */
    public static final String FILE_EXTENSION_NAME_LPK = ".lpk";
    public static final String FILE_EXTENSION_NAME_SHP = ".shp";
    public static final String FILE_EXTENSION_NAME_PBF = ".pbf";
    public static final String FILE_EXTENSION_NAME_MVT = ".mvt";
    /**
     * 矢量瓦片（MVT）对外提供服务时的瓦片扩展名，用于 TileJSON 的 format 字段及瓦片 URI 拼接。
     */
    public static final String TILE_FORMAT_PBF = "pbf";
    public static final String FILE_EXTENSION_NAME_OSM_PBF = ".osm.pbf";
    public static final String FILE_EXTENSION_NAME_JSON = ".json";
    public static final String FILE_EXTENSION_NAME_GEOJSON = ".geojson";
    public static final String FILE_EXTENSION_NAME_PNG = ".png";

    /**
     * A String equivalent of {@link AppConfig#IMAGE_WEBP}.
     */
    public static final String IMAGE_WEBP_VALUE = "image/webp";

    /**
     * Public constant media type for {@code image/jpeg}.
     */
    public static final MediaType IMAGE_WEBP = MediaType.valueOf("image/webp");


    /**
     * 数据文件存放路径。
     *
     * <p>支持三种等价配置方式，均不写入任何本机路径：
     * {@code --datapath=xxx} / {@code --dataPath=xxx} / {@code --data-path=xxx} 启动参数，
     * 或 application.yml 中的 {@code data-path} / {@code datapath} 配置项，
     * 或环境变量 {@code DATAPATH}（Spring Boot relaxed binding）。</p>
     */
    @Value("${data-path:${datapath:}}")
    private String dataPath = "";

    @Value("${enable-default-tile}")
    private boolean enableDefaultTile;

    /**
     * 从mvt的pbf提取poi数据
     */
    @Value("${enable-poi-extract-mvt}")
    private boolean enablePoiExtractMvt = false;

    /**
     * 启用路径规划
     */
    @Value("${enable-planning}")
    private boolean enablePlanning = false;

    /**
     * 是否自动把 {@code source} 下的数据源切成 OpenMapTiles 协议的 mbtiles。
     */
    @Value("${tilegen.enabled:false}")
    private boolean enableTilegen = false;

    /**
     * 切片最小层级。
     */
    @Value("${tilegen.minzoom:0}")
    private int tilegenMinzoom = 0;

    /**
     * 切片最大层级，OpenMapTiles 常用 14。
     */
    @Value("${tilegen.maxzoom:14}")
    private int tilegenMaxzoom = 14;

    /**
     * planetiler 工作线程数，0 表示使用最多 4 线程的保守默认值（避免占满堆内存影响瓦片服务）。
     */
    @Value("${tilegen.threads:0}")
    private int tilegenThreads = 0;

    /**
     * 切片子进程的 JVM 最大堆（MB），0 表示使用保守默认值 2048。
     * Planetiler 在独立 JVM 中运行，主服务堆不受影响；更大的数据源可调大此值。
     */
    @Value("${tilegen.max-heap-mb:2048}")
    private int tilegenMaxHeapMb = 2048;

    private AppConfig() {
    }
}
