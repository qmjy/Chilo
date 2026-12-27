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

package io.github.qmjy.mapserver.data.impl;

import io.github.qmjy.mapserver.data.AbstractMapDataSourceFactory;
import io.github.qmjy.mapserver.data.DataSourceHandle;
import io.github.qmjy.mapserver.data.DataSourceKind;

import java.io.File;
import java.io.IOException;
import java.util.Map;

/**
 * OSM PBF 数据源工厂。
 *
 * <p>osm.pbf 是路网输入而非 GeoTools 的 {@code DataStore}，因此本工厂只负责按
 * SPI 规范认领并登记文件，真正的 GraphHopper 导入由启用路径规划时的异步任务消费。</p>
 */
public class OsmPbfDataSourceFactory extends AbstractMapDataSourceFactory {

    @Override
    public String getDisplayName() {
        return "OSM PBF";
    }

    @Override
    public String getDescription() {
        return "OpenStreetMap PBF routing dataset";
    }

    @Override
    public DataSourceKind getKind() {
        return DataSourceKind.OSM_PBF;
    }

    @Override
    public String[] getFileExtensions() {
        return new String[]{".osm.pbf"};
    }

    @Override
    public DataSourceHandle createDataSource(Map<String, ?> params) throws IOException {
        File file = fileOf(params);
        return DataSourceHandle.ofFile(getKind(), file);
    }
}
