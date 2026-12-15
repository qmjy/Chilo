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

import org.geotools.api.referencing.crs.CoordinateReferenceSystem;
import org.geotools.api.referencing.operation.MathTransform;
import org.geotools.referencing.CRS;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 用 GeoTools 解析 tile package 声明的空间参考，并把包内范围换算成 TileJSON 要求的
 * WGS84 经纬度 bounds。
 *
 * <p>Esri/tile-package-spec 的 {@code spatialReference} 用 WKID / LatestWkid 描述，
 * conf.xml 里还会带 ESRI WKT；瓦片缓存范围（conf.cdi / fullExtent）通常是 Web Mercator
 * 米制坐标，不能直接当成经纬度写进 TileJSON.bounds。这里统一交给 GeoTools 的
 * {@link CRS#decode(String, boolean)} / {@link CRS#findMathTransform} 处理，
 * 因此不依赖 ArcGIS Runtime 的本地库，纯 Java / 跨 CPU 架构（含 ARM）可用。</p>
 */
public final class TilePackageCrs {

    private static final Logger LOGGER = LoggerFactory.getLogger(TilePackageCrs.class);

    private TilePackageCrs() {
    }

    /**
     * 解析空间参考：优先 WKID（Esri 102100 → EPSG:3857），其次 LatestWkid，最后 ESRI WKT。
     *
     * @param wkid       {@code spatialReference.wkid} 或 conf.xml 的 {@code WKID}
     * @param latestWkid {@code spatialReference.latestWkid} 或 conf.xml 的 {@code LatestWkid}
     * @param wkt        conf.xml 的 {@code WKT}（可选）
     * @return GeoTools 的坐标系；无法识别时返回 {@code null}
     */
    public static CoordinateReferenceSystem resolve(String wkid, String latestWkid, String wkt) {
        CoordinateReferenceSystem crs = decode(normalizeWkid(wkid));
        if (crs == null) {
            crs = decode(normalizeWkid(latestWkid));
        }
        if (crs == null && wkt != null && !wkt.isBlank()) {
            try {
                crs = CRS.parseWKT(wkt);
            } catch (Exception e) {
                LOGGER.debug("GeoTools 无法解析 ESRI WKT，回退到 WKID：{}", e.getMessage());
            }
        }
        if (crs == null && wkt != null && wkt.toUpperCase(java.util.Locale.ROOT).contains("MERCATOR")) {
            crs = decode("3857");
        }
        return crs;
    }

    /**
     * 把缓存坐标系下的矩形换算成 WGS84 经纬度 {@code [left, bottom, right, top]}。
     *
     * @param extent {@code [xmin, ymin, xmax, ymax]}
     * @param crs    范围所使用的坐标系；为 {@code null} 时按「已经是经纬度」处理
     */
    public static float[] toWgs84Bounds(double[] extent, CoordinateReferenceSystem crs) {
        if (extent == null || extent.length != 4) {
            return null;
        }
        double left = extent[0];
        double bottom = extent[1];
        double right = extent[2];
        double top = extent[3];

        if (crs != null) {
            try {
                CoordinateReferenceSystem wgs84 = CRS.decode("EPSG:4326", true);
                MathTransform transform = CRS.findMathTransform(crs, wgs84, true);
                double[] source = {left, bottom, right, top};
                double[] target = new double[4];
                transform.transform(source, 0, target, 0, 2);
                left = Math.min(target[0], target[2]);
                right = Math.max(target[0], target[2]);
                bottom = Math.min(target[1], target[3]);
                top = Math.max(target[1], target[3]);
            } catch (Exception e) {
                LOGGER.warn("坐标系换算失败，沿用包内原始范围：{}", e.getMessage());
            }
        }

        left = clamp(left, -180, 180);
        right = clamp(right, -180, 180);
        bottom = clamp(bottom, -90, 90);
        top = clamp(top, -90, 90);
        if (right <= left || top <= bottom) {
            return new float[]{-180f, -85.0511f, 180f, 85.0511f};
        }
        return new float[]{(float) left, (float) bottom, (float) right, (float) top};
    }

    private static CoordinateReferenceSystem decode(String code) {
        if (code == null || code.isBlank()) {
            return null;
        }
        try {
            // longitudeFirst=true：避免 EPSG:4326 的纬度优先轴序把经纬度写反
            return CRS.decode("EPSG:" + code, true);
        } catch (Exception e) {
            LOGGER.debug("GeoTools 无法识别 EPSG:{}：{}", code, e.getMessage());
            return null;
        }
    }

    private static String normalizeWkid(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String digits = value.trim().replaceAll("[^0-9]", "");
        if (digits.isEmpty()) {
            return null;
        }
        // Esri 的历史 WKID 与 EPSG 的等价关系
        return switch (digits) {
            case "102100", "102113", "3857" -> "3857";
            default -> digits;
        };
    }

    private static double clamp(double value, double min, double max) {
        if (Double.isNaN(value) || Double.isInfinite(value)) {
            return min;
        }
        return Math.max(min, Math.min(max, value));
    }
}
