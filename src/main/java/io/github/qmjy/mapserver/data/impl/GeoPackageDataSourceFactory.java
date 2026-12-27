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

import java.io.File;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * GeoPackage 数据源工厂。
 *
 * <p>gpkg 既可以有要素表也可以有瓦片金字塔；要素侧统一交给 GeoTools 的
 * {@code GeoPkgDataStoreFactory}（由 {@link DataStoreFinder} 通过 SPI 发现），
 * 不再直接实例化实现包下的 {@code GeoPackage} 类。</p>
 */
public class GeoPackageDataSourceFactory extends AbstractMapDataSourceFactory {

    @Override
    public String getDisplayName() {
        return "GeoPackage";
    }

    @Override
    public String getDescription() {
        return "OGC GeoPackage (via GeoTools DataStoreFinder)";
    }

    @Override
    public DataSourceKind getKind() {
        return DataSourceKind.GPKG;
    }

    @Override
    public String[] getFileExtensions() {
        return new String[]{".gpkg"};
    }

    @Override
    public DataSourceHandle createDataSource(Map<String, ?> params) throws IOException {
        File file = fileOf(params);
        Map<String, Object> storeParams = new LinkedHashMap<>(params);

        DataStore store = DataStoreFinder.getDataStore(storeParams);
        if (store == null) {
            throw new IOException("No GeoTools DataStoreFactorySpi accepted the GeoPackage: " + file.getName());
        }
        return DataSourceHandle.ofDataStore(getKind(), file, store);
    }
}
