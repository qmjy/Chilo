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
 * Esri Compact Cache <b>V2</b>（{@code .tpkx} / {@code .vtpk}）的 bundle 二进制布局定义。
 *
 * <p>规范：<a href="https://github.com/Esri/raster-tiles-compactcache/blob/master/CompactCacheV2.md">
 * Esri/raster-tiles-compactcache/CompactCacheV2.md</a>（{@link #SPEC_URL}）。</p>
 *
 * <p>结构：64 字节文件头 + 128×128 个 8 字节小端索引项 + 瓦片数据区。
 * 每个索引项的低 40 位是瓦片在 bundle 内的绝对 offset，高 24 位是字节长度。
 * 索引是 <b>row-major</b>：{@code index = 128 * row + column}。</p>
 */
public final class CompactCacheV2 {

    /** 本类依据的规范文档地址。 */
    public static final String SPEC_URL = "https://github.com/Esri/raster-tiles-compactcache/blob/master/CompactCacheV2.md";

    public static final int PACKET_SIZE = EsriTilePackageSpec.PACKET_SIZE;
    public static final int INDEX_ENTRIES = PACKET_SIZE * PACKET_SIZE;
    public static final int HEADER_SIZE = 64;
    public static final int RECORD_SIZE = 8;
    public static final int INDEX_SIZE = RECORD_SIZE * INDEX_ENTRIES;
    /** 瓦片数据区起点：64 字节头 + 131072 字节索引。 */
    public static final int DATA_START = HEADER_SIZE + INDEX_SIZE;
    /** offset 占低 40 位，size 占高 24 位。 */
    public static final int SIZE_SHIFT = 40;
    public static final long OFFSET_MASK = (1L << SIZE_SHIFT) - 1L;

    private CompactCacheV2() {
    }

    /** row-major：{@code index = PACKET_SIZE * (row - baseRow) + (column - baseColumn)}。 */
    public static int indexOf(int row, int column, int baseRow, int baseColumn) {
        return (row - baseRow) * PACKET_SIZE + (column - baseColumn);
    }

    public static int rowOf(int index) {
        return index / PACKET_SIZE;
    }

    public static int columnOf(int index) {
        return index % PACKET_SIZE;
    }

    public static long indexPosition(int index) {
        return HEADER_SIZE + (long) index * RECORD_SIZE;
    }

    public static long sizeOf(long record) {
        return record >>> SIZE_SHIFT;
    }

    public static long offsetOf(long record) {
        return record & OFFSET_MASK;
    }

    /** 读取 8 字节小端索引项。 */
    public static long readRecord(byte[] bundle, int at) {
        long value = 0;
        for (int i = RECORD_SIZE - 1; i >= 0; i--) {
            value = (value << 8) | (bundle[at + i] & 0xFFL);
        }
        return value;
    }

    /** 索引项是否指向数据区内一块完整瓦片。 */
    public static boolean isValid(long record, long bundleSize) {
        long size = sizeOf(record);
        long offset = offsetOf(record);
        return size > 0 && offset >= DATA_START && offset + size <= bundleSize;
    }
}
