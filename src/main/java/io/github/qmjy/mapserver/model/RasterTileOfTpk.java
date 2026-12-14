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

package io.github.qmjy.mapserver.model;

import io.github.qmjy.mapserver.spec.mapbox.TileJSONV3;
import io.github.qmjy.mapserver.tilepkg.TilePackageMetadata;
import io.github.qmjy.mapserver.tilepkg.TilePackageReader;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.io.File;

/**
 * 栅格瓦片包（tpk / tpkx）。
 *
 * <p>依据 Esri/tile-package-spec 与 Esri/raster-tiles-compactcache 的开放规范，
 * 用 JDK zip + GeoTools 解析 conf.xml/root.json 与 Compact Cache V1/V2 bundle，
 * 不再依赖 arcgis-java（含本地 JNI 库，且不支持 ARM）。</p>
 */
@EqualsAndHashCode(callSuper = true)
@Data
public class RasterTileOfTpk extends AbstractTile {

    private TilePackageReader reader;
    private boolean loaded = false;

    public RasterTileOfTpk(File tpk) {
        super(tpk.getAbsolutePath());
        this.fileLength = tpk.length();
        try {
            this.reader = TilePackageReader.open(tpk, false);
            this.valid = loadMetadata();
            logger.info("The tpk file is loaded: {}", tpk.getName());
        } catch (Exception e) {
            logger.error("Load tpk failed: {} ({})", tpk.getAbsolutePath(), e.getMessage());
            this.valid = false;
        }
        // 解析全部同步完成，保留该标记只是为了兼容原有扫描逻辑。
        this.loaded = true;
    }

    @Override
    public boolean loadMetadata() {
        this.tileJSON = new TileJSONV3();
        if (reader == null || reader.isClosed()) {
            return false;
        }
        TilePackageMetadata metadata = reader.metadata();
        tileJSON.setName(metadata.getName());
        tileJSON.setFormat(metadata.getTileFormat());
        tileJSON.setMinzoom(metadata.getMinZoom());
        tileJSON.setMaxzoom(metadata.getMaxZoom());
        tileJSON.setBounds(metadata.getWgs84Bounds());
        // 打包格式在本项目里统一按 TMS 行号对外服务（与 mbtiles / OpenLayers {-y} 一致）。
        tileJSON.setScheme("tms");
        tileJSON.setCenter(reader.suggestedCenter());
        return true;
    }

    @Override
    public int getTileFileType() {
        return TILE_FILE_TYPE_OF_TPK;
    }

    @Override
    public byte[] getTile(int zoom, int x, int y) {
        return reader == null ? null : reader.readTile(zoom, x, y);
    }

    @Override
    public void countSize() {
        // 瓦片总数需要遍历全部 bundle 索引，代价与包体积成正比，按需再实现。
    }

    @Override
    public boolean isCompressed() {
        return reader != null && reader.isGzipCompressed();
    }

    @Override
    public boolean releaseResource() {
        if (reader != null) {
            reader.close();
        }
        return true;
    }
}
