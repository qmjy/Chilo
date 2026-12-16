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
import io.github.qmjy.mapserver.model.TileOfMbtiles;

import java.io.File;
import java.io.IOException;
import java.util.Map;

/** MBTiles 数据源工厂，由 {@code META-INF/services} 注册，须保留公开无参构造器。 */
public class MbtilesDataSourceFactory extends AbstractMapDataSourceFactory {

    @Override
    public String getDisplayName() {
        return "MBTiles";
    }

    @Override
    public String getDescription() {
        return "MBTiles tile database (SQLite)";
    }

    @Override
    public DataSourceKind getKind() {
        return DataSourceKind.MBTILES;
    }

    @Override
    public String[] getFileExtensions() {
        return new String[]{".mbtiles"};
    }

    @Override
    public DataSourceHandle createDataSource(Map<String, ?> params) throws IOException {
        File file = fileOf(params);
        return DataSourceHandle.ofTile(getKind(), file, new TileOfMbtiles(file));
    }
}
