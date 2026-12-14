/*
 * Copyright (c) 2023 QMJY.
 *
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *
 *        https://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package io.github.qmjy.mapserver.spec.esri;

/**
 * Esri Compact Cache <b>V1</b>（{@code .tpk}）的 bundle / bundlx 二进制布局定义。
 *
 * <p>规范文档：<a href="https://github.com/Esri/raster-tiles-compactcache">Esri/raster-tiles-compactcache</a>
 * （{@link #SPEC_URL}）。官方未单独发布 V1 规范，
 * <a href="https://github.com/Esri/tile-package-spec">tile-package-spec</a> 只说明
 * 「.tpk 使用 compact storage V1」，本类常量由仓库样例代码与真实包索引逐字节校验得出。</p>
 *
 * <p>结构：</p>
 * <ul>
 *     <li>{@code .bundle}：每块瓦片前有一个 4 字节小端长度前缀，随后是瓦片字节；</li>
 *     <li>{@code .bundlx}：16 字节文件头 + 128×128 个 5 字节小端 offset（指向 bundle 中的长度前缀）；</li>
 *     <li>索引是 <b>column-major</b>（先按列再按行）：{@code index = 128 * column + row}，
 *         与 {@link CompactCacheV2} 的 row-major 相反。</li>
 * </ul>
 */
public final class CompactCacheV1 {

    /** 本类依据的规范文档地址。 */
    public static final String SPEC_URL = "https://github.com/Esri/raster-tiles-compactcache";

    public static final int PACKET_SIZE = EsriTilePackageSpec.PACKET_SIZE;
    public static final int INDEX_ENTRIES = PACKET_SIZE * PACKET_SIZE;
    /** bundlx 文件头长度。 */
    public static final int INDEX_HEADER_SIZE = 16;
    /** 每个索引项的字节数（5 字节小端 offset）。 */
    public static final int INDEX_ENTRY_SIZE = 5;
    public static final long INDEX_SIZE = (long) INDEX_ENTRIES * INDEX_ENTRY_SIZE;
    /** bundle 内瓦片数据前的 4 字节小端长度。 */
    public static final int TILE_SIZE_PREFIX = 4;
    /** 前部长度槽位区终点，扫描层级时只需读到这里。 */
    public static final int SIZE_RECORDS_END = 64 + TILE_SIZE_PREFIX * INDEX_ENTRIES;

    private CompactCacheV1() {
    }

    /** column-major：{@code index = PACKET_SIZE * (column - baseColumn) + (row - baseRow)}。 */
    public static int indexOf(int row, int column, int baseRow, int baseColumn) {
        return (column - baseColumn) * PACKET_SIZE + (row - baseRow);
    }

    public static int rowOf(int index) {
        return index % PACKET_SIZE;
    }

    public static int columnOf(int index) {
        return index / PACKET_SIZE;
    }

    public static long indexPosition(int index) {
        return INDEX_HEADER_SIZE + (long) index * INDEX_ENTRY_SIZE;
    }

    /** 读取 5 字节小端 offset。 */
    public static long readOffset(byte[] bundlx, int at) {
        long value = 0;
        for (int i = INDEX_ENTRY_SIZE - 1; i >= 0; i--) {
            value = (value << 8) | (bundlx[at + i] & 0xFFL);
        }
        return value;
    }

    /** 读取 4 字节小端瓦片长度。 */
    public static long readTileSize(byte[] bundle, int at) {
        return (bundle[at] & 0xFFL) | ((bundle[at + 1] & 0xFFL) << 8)
                | ((bundle[at + 2] & 0xFFL) << 16) | ((bundle[at + 3] & 0xFFL) << 24);
    }
}
