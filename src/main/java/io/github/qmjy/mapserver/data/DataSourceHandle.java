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

import io.github.qmjy.mapserver.model.AbstractTile;
import lombok.Getter;
import org.geotools.api.data.DataStore;

import java.io.File;
import java.util.Optional;

/**
 * 一个已由 SPI 工厂打开的数据源。
 *
 * <p>GeoTools 的 {@code DataAccess#dispose()} 约定由应用负责释放；这里把
 * GeoTools {@link DataStore} 与项目自有瓦片包模型统一成可关闭的句柄。
 * 句柄被 {@link io.github.qmjy.mapserver.MapServerDataCenter} 接管后调用
 * {@link #retain()}，避免重复释放。</p>
 */
public final class DataSourceHandle implements AutoCloseable {

    @Getter
    private final DataSourceKind kind;
    @Getter
    private final File file;
    private final DataStore dataStore;
    private final AbstractTile tileModel;
    private boolean retained;
    private boolean disposed;

    private DataSourceHandle(DataSourceKind kind, File file, DataStore dataStore, AbstractTile tileModel) {
        this.kind = kind;
        this.file = file;
        this.dataStore = dataStore;
        this.tileModel = tileModel;
    }

    public static DataSourceHandle ofDataStore(DataSourceKind kind, File file, DataStore dataStore) {
        return new DataSourceHandle(kind, file, dataStore, null);
    }

    public static DataSourceHandle ofTile(DataSourceKind kind, File file, AbstractTile tileModel) {
        return new DataSourceHandle(kind, file, null, tileModel);
    }

    /** 仅登记为可用数据源（如 osm.pbf 路网数据由异步任务消费）。 */
    public static DataSourceHandle ofFile(DataSourceKind kind, File file) {
        return new DataSourceHandle(kind, file, null, null);
    }

    public String getName() {
        return file.getName();
    }

    public Optional<DataStore> getDataStore() {
        return Optional.ofNullable(dataStore);
    }

    public Optional<AbstractTile> getTileModel() {
        return Optional.ofNullable(tileModel);
    }

    public boolean isValid() {
        return !disposed && (tileModel == null || tileModel.isValid());
    }

    /** 所有权已移交给数据中心，不再由 {@link #close()} 释放。 */
    public void retain() {
        this.retained = true;
    }

    @Override
    public void close() {
        if (retained || disposed) {
            return;
        }
        disposed = true;
        if (dataStore != null) {
            dataStore.dispose();
        } else if (tileModel != null) {
            tileModel.releaseResource();
        }
    }
}
