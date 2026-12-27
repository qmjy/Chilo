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
 *   distributed under the License is distributed on an "AS IS" BASIS,
 *   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *   See the License for the specific language governing permissions and
 *   limitations under the License.
 */

package io.github.qmjy.mapserver.tilepkg;

/**
 * Tile package 的行号约定转换。
 *
 * <p>Esri Compact Cache 的 {@code R<row>} 从切片方案左上角开始向下递增（等价 XYZ y），
 * 而本项目对「打包格式」（mbtiles / tpk / tpkx / vtpk）的 URL 约定是 TMS y：
 * mbtiles 直接按 {@code tile_row = y} 查库，OpenLayers 预览用 {@code {-y}}，
 * {@code chilo-tile-source.js} 对打包格式默认 {@code scheme: 'tms'}。
 * 因此 HTTP 层拿到 y 之后必须翻转成包内行号，否则地图会沿赤道镜像、拼接全错。</p>
 */
public final class TilePackageCoordinates {

    private TilePackageCoordinates() {
    }

    /**
     * 把 TMS 行号转换为 Esri 包内行号（XYZ / top-left 原点）。
     *
     * @return 包内行号；层级或行号越界时返回 {@code -1}
     */
    public static int toPackageRow(int zoom, int tmsRow) {
        if (zoom < 0 || tmsRow < 0) {
            return -1;
        }
        long last = zoom >= 62 ? Long.MAX_VALUE : (1L << zoom) - 1L;
        if (tmsRow > last) {
            return -1;
        }
        long row = last - tmsRow;
        return row > Integer.MAX_VALUE ? -1 : (int) row;
    }

    /** 把包内行号（XYZ）转换为对外服务的 TMS 行号。 */
    public static int toTmsRow(int zoom, int packageRow) {
        return toPackageRow(zoom, packageRow);
    }
}
