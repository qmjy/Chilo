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

import com.fasterxml.jackson.databind.JsonNode;
import io.github.qmjy.mapserver.config.AppConfig;
import io.github.qmjy.mapserver.spec.mapbox.TileJSONV3;
import io.github.qmjy.mapserver.tilepkg.TilePackageMetadata;
import io.github.qmjy.mapserver.tilepkg.TilePackageReader;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.io.File;
import java.util.Locale;

/**
 * 矢量瓦片包（vtpk）。
 *
 * <p>vtpk 的 p12/root.json 声明 tiles 模板、tileInfo.lods、fullExtent 与
 * resourceInfo.tileCompression；瓦片通常以 Compact Cache V2 bundle 存放（gzip 压缩的 MVT），
 * 旧版本也可能直接放 L{z}/R{y}/C{x}.pbf 松散文件。两种结构统一由
 * {@link TilePackageReader} 按 Esri 开放规范解析，不再使用 arcgis-java。</p>
 */
@EqualsAndHashCode(callSuper = true)
@Data
public class VectorTileOfTpk extends AbstractTile {

    private TilePackageReader reader;
    private boolean loaded = false;

    /**
     * 写入 TileJSON.format 的瓦片扩展名，供列表页拼接带扩展名的瓦片 URI。
     */
    private String tileFormat = AppConfig.TILE_FORMAT_PBF;

    public VectorTileOfTpk(File tpk) {
        super(tpk.getAbsolutePath());
        this.fileLength = tpk.length();
        try {
            this.reader = TilePackageReader.open(tpk, true);
            TilePackageMetadata metadata = reader.metadata();
            String detected = parseTileFormat(metadata.getTileFormat(), metadata.getTilesTemplate());
            this.tileFormat = detected == null ? AppConfig.TILE_FORMAT_PBF : detected;
            this.valid = loadMetadata();
            logger.info("The vtpk file is loaded: {}", tpk.getName());
        } catch (Exception e) {
            logger.error("Load vtpk failed: {} ({})", tpk.getAbsolutePath(), e.getMessage());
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
        // VTPK 没有 mbtiles 的 metadata.format，需显式写出对外服务的扩展名。
        tileJSON.setFormat(tileFormat);
        tileJSON.setMinzoom(metadata.getMinZoom());
        tileJSON.setMaxzoom(metadata.getMaxZoom());
        tileJSON.setBounds(metadata.getWgs84Bounds());
        // 打包格式在本项目里统一按 TMS 行号对外服务（与 mbtiles / OpenLayers {-y} 一致）。
        tileJSON.setScheme("tms");
        tileJSON.setCenter(reader.suggestedCenter());
        return true;
    }

    /**
     * 从包内元数据推断瓦片扩展名：优先声明的 format，其次 tiles 模板。
     */
    static String parseTileFormat(String format, String tilesTemplate) {
        if (format != null && !format.isBlank() && !"unknown".equalsIgnoreCase(format)) {
            return format.toLowerCase(Locale.ROOT);
        }
        return extensionOf(tilesTemplate);
    }

    /**
     * 解析 root.json 中的瓦片扩展名，包级可见以便单元测试。
     */
    static String parseTileFormat(JsonNode root) {
        JsonNode tiles = root.path("tiles");
        if (tiles.isArray()) {
            for (JsonNode template : tiles) {
                String ext = extensionOf(template.asText());
                if (ext != null) {
                    return ext;
                }
            }
        }
        String format = root.path("tileInfo").path("format").asText("");
        return format.isBlank() ? null : format.toLowerCase(Locale.ROOT);
    }

    static String extensionOf(String template) {
        if (template == null) {
            return null;
        }
        String candidate = template;
        int query = candidate.indexOf('?');
        if (query >= 0) {
            candidate = candidate.substring(0, query);
        }
        int dot = candidate.lastIndexOf('.');
        if (dot < 0 || dot == candidate.length() - 1) {
            return null;
        }
        String ext = candidate.substring(dot + 1);
        return ext.matches("[A-Za-z0-9]+") ? ext.toLowerCase(Locale.ROOT) : null;
    }

    @Override
    public int getTileFileType() {
        return TILE_FILE_TYPE_OF_VTPK;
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
