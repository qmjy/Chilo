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

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;

/**
 * 从包内 bundle 索引探测「真正存在瓦片」的层级范围。
 *
 * <p>conf.xml / root.json 声明的 LOD 列表是切片方案的<b>能力</b>，并不代表实际切了哪些层：
 * 常见的情况是声明 0..22，但只生成了 8..20；低层级的 bundle 文件也可能存在，
 * 只是索引全为零（VTPK 的 L00..L07 就是 131136 字节的空头 + 空索引）。
 * 直接把声明值写进 TileJSON 会让预览页在 z0 请求空瓦片、在 z22 请求不存在的瓦片，
 * 表现为整屏空白。</p>
 *
 * <p>这里只读取 bundle 的索引区（V2 前 131136 字节；V1 bundlx 全文 + bundle 前 64KB
 * 的长度记录区），不解压完整 bundle，因此扫描代价与包体积无关。</p>
 */
final class TilePackageLevels {

    /** 包内真实瓦片的层级范围；没有探测到时返回 {@code null}（沿用元数据声明值）。 */
    record Range(int minZoom, int maxZoom) {
    }

    private static final Logger LOGGER = LoggerFactory.getLogger(TilePackageLevels.class);

    private static final int V2_HEADER = 64;
    private static final int V2_INDEX_BYTES = 8 * 128 * 128;
    private static final int V2_DATA_START = V2_HEADER + V2_INDEX_BYTES;
    private static final int V1_INDEX_HEADER = 16;
    private static final int V1_INDEX_ENTRY = 5;
    /** V1 bundle 前部是 16384 个 4 字节长度槽位（每块瓦片的长度前缀）。 */
    private static final int V1_SIZE_RECORDS_END = 64 + 4 * 128 * 128;

    private TilePackageLevels() {
    }

    static Range detect(TilePackageArchive archive, int packetSize) {
        Map<Integer, List<ZipEntry>> bundles = new HashMap<>();
        Set<Integer> looseLevels = new HashSet<>();

        for (ZipEntry entry : archive.entries()) {
            String name = entry.getName().replace('\\', '/');
            String lower = name.toLowerCase(Locale.ROOT);
            if (lower.endsWith(".bundle")) {
                TilePackageNames.Bundle parsed = TilePackageNames.bundle(name, packetSize);
                if (parsed != null && !parsed.indexFile()) {
                    bundles.computeIfAbsent(parsed.level(), ignored -> new ArrayList<>()).add(entry);
                }
            } else if (TilePackageNames.loose(name) != null) {
                looseLevels.add(TilePackageNames.loose(name).level());
            }
        }

        Set<Integer> dataLevels = new HashSet<>();
        for (Map.Entry<Integer, List<ZipEntry>> group : bundles.entrySet()) {
            if (looseLevels.contains(group.getKey())) {
                dataLevels.add(group.getKey());
                continue;
            }
            for (ZipEntry bundle : group.getValue()) {
                if (hasTiles(archive, bundle)) {
                    dataLevels.add(group.getKey());
                    break;
                }
            }
        }
        if (looseLevels.stream().anyMatch(level -> !bundles.containsKey(level))) {
            dataLevels.addAll(looseLevels);
        }
        if (dataLevels.isEmpty()) {
            return null;
        }
        return new Range(dataLevels.stream().mapToInt(Integer::intValue).min().orElse(0),
                dataLevels.stream().mapToInt(Integer::intValue).max().orElse(0));
    }

    private static boolean hasTiles(TilePackageArchive archive, ZipEntry bundle) {
        try {
            String indexName = bundle.getName().substring(0, bundle.getName().length() - ".bundle".length()) + ".bundlx";
            ZipEntry index = archive.entry(indexName);
            return index == null
                    ? hasV2Tiles(archive, bundle)
                    : hasV1Tiles(archive, bundle, index);
        } catch (IOException | RuntimeException e) {
            LOGGER.debug("扫描 bundle 索引失败，按存在瓦片处理：{} ({})", bundle.getName(), e.getMessage());
            return true;
        }
    }

    /** V2：索引项 8 字节，高 24 位 size 非零且 offset 落在数据区才是真瓦片。 */
    private static boolean hasV2Tiles(TilePackageArchive archive, ZipEntry bundle) throws IOException {
        byte[] prefix = archive.readPrefix(bundle, V2_DATA_START + 16);
        if (prefix.length < V2_DATA_START) {
            return false;
        }
        long bundleSize = bundle.getSize();
        for (int i = 0; i < 128 * 128; i++) {
            if (V2_HEADER + 8 * i + 8 > prefix.length) {
                break;
            }
            long record = readLe64(prefix, V2_HEADER + 8 * i);
            long size = record >>> 40;
            long offset = record & 0xFF_FFFF_FFFFL;
            if (size > 0 && offset >= V2_DATA_START && offset + size <= bundleSize) {
                return true;
            }
        }
        return false;
    }

    /**
     * V1：bundlx 给出每块瓦片的 5 字节 offset，bundle 中该 offset 处是 4 字节长度前缀。
     * 空瓦片的长度为 0；offset 超出已读取前缀时说明数据区被追加了真实瓦片。
     */
    private static boolean hasV1Tiles(TilePackageArchive archive, ZipEntry bundle, ZipEntry index) throws IOException {
        byte[] bundlx = archive.read(index);
        byte[] prefix = archive.readPrefix(bundle, V1_SIZE_RECORDS_END + 8);
        long bundleSize = bundle.getSize();
        for (int i = 0; i < 128 * 128; i++) {
            int at = V1_INDEX_HEADER + i * V1_INDEX_ENTRY;
            if (at + V1_INDEX_ENTRY > bundlx.length) {
                break;
            }
            long offset = readLe40(bundlx, at);
            if (offset <= 0 || offset >= bundleSize) {
                continue;
            }
            if (offset + 4 > prefix.length) {
                return true;
            }
            long size = readLe32(prefix, (int) offset);
            if (size > 0 && offset + 4 + size <= bundleSize) {
                return true;
            }
        }
        return false;
    }

    private static long readLe64(byte[] data, int at) {
        long value = 0;
        for (int i = 7; i >= 0; i--) {
            value = (value << 8) | (data[at + i] & 0xFFL);
        }
        return value;
    }

    private static long readLe40(byte[] data, int at) {
        long value = 0;
        for (int i = 4; i >= 0; i--) {
            value = (value << 8) | (data[at + i] & 0xFFL);
        }
        return value;
    }

    private static long readLe32(byte[] data, int at) {
        return (data[at] & 0xFFL) | ((data[at + 1] & 0xFFL) << 8)
                | ((data[at + 2] & 0xFFL) << 16) | ((data[at + 3] & 0xFFL) << 24);
    }
}
