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

package io.github.qmjy.mapserver.tilepkg;

import lombok.Data;
import org.geotools.api.referencing.crs.CoordinateReferenceSystem;

/**
 * 从 tile package 的 root.json / conf.xml / conf.cdi / mapserver.json 解析出的元数据。
 *
 * @see <a href="https://github.com/Esri/tile-package-spec/blob/master/docs/root.md">root.json 规范</a>
 */
@Data
public class TilePackageMetadata {

    /** 包名（root.json.name 或文件名）。 */
    private String name;
    /** TileJSON 对外使用的瓦片扩展名：png/jpg/pbf/mvt/tif。 */
    private String tileFormat = "unknown";
    private int minZoom;
    private int maxZoom;
    private int tileRows = 256;
    private int tileCols = 256;
    private int dpi = 96;
    /** compact cache 每个 bundle 覆盖 128×128 个瓦片。 */
    private int packetSize = 128;
    private TilePackageStorage storage = TilePackageStorage.UNKNOWN;
    /** vtpk 的 resourceInfo.tileCompression，通常是 gzip。 */
    private String tileCompression;
    /** 包内瓦片范围 {@code [xmin, ymin, xmax, ymax]}，坐标系为 {@link #extentCrs}。 */
    private double[] extent;
    /** 范围所使用的坐标系（GeoTools）。 */
    private CoordinateReferenceSystem extentCrs;
    /** 换算后的 WGS84 bounds {@code [left, bottom, right, top]}。 */
    private float[] wgs84Bounds;
    /** 是否为矢量瓦片包。 */
    private boolean vector;
    /** root.json 的 tiles 模板，用于松散式 vtpk 的扩展名推断。 */
    private String tilesTemplate;

    public boolean isGzipCompressed() {
        return tileCompression != null && tileCompression.equalsIgnoreCase("gzip");
    }

    /**
     * TileJSON.center：bounds 的几何中心 + 一个确实存在瓦片的缩放层级。
     * 预览页默认位置是硬编码的深圳，若不给 center，非华南地区的包打开就是整屏空白。
     */
    public float[] defaultCenter() {
        if (wgs84Bounds == null || wgs84Bounds.length != 4) {
            return null;
        }
        int zoom = Math.max(minZoom, Math.min(maxZoom, maxZoom - 2));
        return new float[]{
                (wgs84Bounds[0] + wgs84Bounds[2]) / 2f,
                (wgs84Bounds[1] + wgs84Bounds[3]) / 2f,
                zoom};
    }
}
