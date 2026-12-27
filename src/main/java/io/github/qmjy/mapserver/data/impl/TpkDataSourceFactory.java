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
import io.github.qmjy.mapserver.model.RasterTileOfTpk;

import java.io.File;
import java.io.IOException;
import java.util.Map;

/** Esri tpk / tpkx 栅格瓦片包工厂。 */
public class TpkDataSourceFactory extends AbstractMapDataSourceFactory {

    @Override
    public String getDisplayName() {
        return "Esri Tile Package";
    }

    @Override
    public String getDescription() {
        return "Esri compact cache tile package (tpk / tpkx)";
    }

    @Override
    public DataSourceKind getKind() {
        return DataSourceKind.TPK;
    }

    @Override
    public String[] getFileExtensions() {
        return new String[]{".tpk", ".tpkx"};
    }

    @Override
    public DataSourceHandle createDataSource(Map<String, ?> params) throws IOException {
        File file = fileOf(params);
        return DataSourceHandle.ofTile(getKind(), file, new RasterTileOfTpk(file));
    }
}
