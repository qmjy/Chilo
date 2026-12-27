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
import org.geotools.api.data.DataStore;
import org.geotools.api.data.DataStoreFinder;
import org.geotools.data.shapefile.ShapefileDataStoreFactory;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Shapefile 数据源工厂。
 *
 * <p>不直接 new {@code ShapefileDataStoreFactory}：按 GeoTools 规范把
 * {@code url} 等参数交给 {@link DataStoreFinder}，由
 * {@code META-INF/services/org.geotools.api.data.DataStoreFactorySpi} 中的
 * GeoTools 工厂自行认领，并显式带上 {@code DBFCHARSET} 参数（中文属性）。</p>
 */
public class ShapefileDataSourceFactory extends AbstractMapDataSourceFactory {

    @Override
    public String getDisplayName() {
        return "Shapefile";
    }

    @Override
    public String getDescription() {
        return "ESRI Shapefile (via GeoTools DataStoreFinder)";
    }

    @Override
    public DataSourceKind getKind() {
        return DataSourceKind.SHAPEFILE;
    }

    @Override
    public String[] getFileExtensions() {
        return new String[]{".shp"};
    }

    @Override
    public DataSourceHandle createDataSource(Map<String, ?> params) throws IOException {
        File file = fileOf(params);
        Map<String, Object> storeParams = new LinkedHashMap<>(params);
        storeParams.putIfAbsent(ShapefileDataStoreFactory.DBFCHARSET.key, StandardCharsets.UTF_8);

        DataStore store = DataStoreFinder.getDataStore(storeParams);
        if (store == null) {
            throw new IOException("No GeoTools DataStoreFactorySpi accepted the shapefile: " + file.getName());
        }
        return DataSourceHandle.ofDataStore(getKind(), file, store);
    }
}
