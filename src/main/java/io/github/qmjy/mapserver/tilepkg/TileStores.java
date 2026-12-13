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

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;

/**
 * Tile package 内部的瓦片读取器。
 *
 * <p>实现 Esri/raster-tiles-compactcache 描述的 Compact Cache V1 / V2，以及旧版 vtpk 的
 * 松散 pbf 目录结构。所有读取都基于 JDK zip + 字节解析，不需要 ArcGIS Runtime 本地库。</p>
 *
 * <p>两个关键的索引约定（V1 与 V2 并不相同）：</p>
 * <ul>
 *     <li>V2：bundle 自带 128×128 个 8 字节索引，<b>row-major</b>，
 *         {@code index = 128 * row + column}（Esri CompactCacheV2.md）。</li>
 *     <li>V1：bundlx 存 128×128 个 5 字节 offset，<b>column-major</b>，
 *         {@code index = 128 * column + row}；bundle 中每块瓦片前还有 4 字节长度前缀。</li>
 * </ul>
 */
interface TileStore {
    /** 返回包内原始字节；瓦片不存在时返回 {@code null}。 */
    byte[] read(int z, int x, int y) throws IOException;
}

/** {@link TileStore} 工厂与实现集合。 */
public final class TileStores {

    /** bundle 索引固定为 128×128 个条目。 */
    private static final int BUNDLE_DIM = 128;
    private static final int V2_HEADER = 64;
    private static final long V2_INDEX_SIZE = 8L * BUNDLE_DIM * BUNDLE_DIM;
    private static final long V2_DATA_START = V2_HEADER + V2_INDEX_SIZE;
    private static final int V1_INDEX_HEADER = 16;
    private static final int V1_INDEX_ENTRY = 5;
    private static final long SMALL_BUNDLE_LIMIT = 32L * 1024 * 1024;
    private static final int BUNDLE_CACHE_SIZE = 4;

    private TileStores() {
    }

    /**
     * 按声明的存储格式排列读取优先级，并把其它两种格式作为兜底，
     * 以兼容同一包内混合存储、或元数据声明与实际结构不一致的情况。
     */
    public static TileStore create(TilePackageArchive archive, TilePackageMetadata metadata) {
        CompactV2 compactV2 = new CompactV2(archive, metadata);
        CompactV1 compactV1 = new CompactV1(archive, metadata);
        Loose loose = new Loose(archive);

        List<TileStore> ordered = new ArrayList<>(3);
        switch (metadata.getStorage()) {
            case COMPACT_V1 -> {
                ordered.add(compactV1);
                ordered.add(compactV2);
                ordered.add(loose);
            }
            case LOOSE -> {
                ordered.add(loose);
                ordered.add(compactV2);
                ordered.add(compactV1);
            }
            default -> {
                ordered.add(compactV2);
                ordered.add(compactV1);
                ordered.add(loose);
            }
        }
        return new Composite(ordered);
    }

    private record BundleKey(int level, int baseRow, int baseCol) {
    }

    private static BundleKey key(int level, int row, int col, int packetSize) {
        return new BundleKey(level, (row / packetSize) * packetSize, (col / packetSize) * packetSize);
    }

    /** 缓存小 bundle 的完整字节，避免每次取瓦片都重新 inflate；大 bundle 走流式 skip。 */
    private static final class BundleBytes {
        private final TilePackageArchive archive;
        private final Map<ZipEntry, byte[]> cache = new LinkedHashMap<>(8, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<ZipEntry, byte[]> eldest) {
                return size() > BUNDLE_CACHE_SIZE;
            }
        };

        private BundleBytes(TilePackageArchive archive) {
            this.archive = archive;
        }

        synchronized byte[] get(ZipEntry entry) throws IOException {
            if (entry == null) {
                return null;
            }
            byte[] cached = cache.get(entry);
            if (cached != null) {
                return cached;
            }
            if (entry.getSize() > SMALL_BUNDLE_LIMIT) {
                return null;
            }
            byte[] bytes = archive.read(entry);
            cache.put(entry, bytes);
            return bytes;
        }
    }

    /** V1 bundle 对应的 bundlx 路径。 */
    private static ZipEntry indexEntry(TilePackageArchive archive, ZipEntry bundle) {
        String name = bundle.getName();
        return archive.entry(name.substring(0, name.length() - ".bundle".length()) + ".bundlx");
    }

    /** Compact Cache V2：bundle 自带索引，索引项 8 字节，低 40 位 offset / 高 24 位 size，row-major。 */
    private static final class CompactV2 implements TileStore {
        private final TilePackageArchive archive;
        private final int packetSize;
        private final Map<String, ZipEntry> bundles = new HashMap<>();
        private final BundleBytes bytes;

        private CompactV2(TilePackageArchive archive, TilePackageMetadata metadata) {
            this.archive = archive;
            this.packetSize = metadata.getPacketSize() > 0 ? metadata.getPacketSize() : BUNDLE_DIM;
            this.bytes = new BundleBytes(archive);
            for (ZipEntry entry : archive.findAllBySuffix(".bundle")) {
                // 有配套 bundlx 的是 V1 bundle，其头部格式与 V2 相似但数据区结构完全不同，
                // 若误按 V2 解读会返回乱字节，必须排除。
                if (indexEntry(archive, entry) != null) {
                    continue;
                }
                TilePackageNames.Bundle name = TilePackageNames.bundle(entry.getName(), packetSize);
                if (name != null && !name.indexFile()) {
                    bundles.put(TilePackageNames.key(name.level(), name.row(), name.col()), entry);
                }
            }
        }

        @Override
        public byte[] read(int z, int x, int y) throws IOException {
            if (x < 0 || y < 0) {
                return null;
            }
            BundleKey bundleKey = key(z, y, x, packetSize);
            ZipEntry entry = bundles.get(TilePackageNames.key(bundleKey.level(), bundleKey.baseRow(), bundleKey.baseCol()));
            if (entry == null) {
                return null;
            }
            int index = (y - bundleKey.baseRow()) * packetSize + (x - bundleKey.baseCol());
            if (index < 0 || index >= BUNDLE_DIM * BUNDLE_DIM) {
                return null;
            }
            byte[] all = bytes.get(entry);
            if (all != null) {
                return fromBytes(all, index);
            }
            return fromStream(entry, index);
        }

        private byte[] fromBytes(byte[] all, int index) {
            long indexPos = V2_HEADER + 8L * index;
            if (indexPos + 8 > all.length) {
                return null;
            }
            long record = readLe64(all, (int) indexPos);
            long size = record >>> 40;
            long offset = record & 0xFF_FFFF_FFFFL;
            if (size <= 0 || offset < V2_DATA_START || offset + size > all.length) {
                return null;
            }
            return Arrays.copyOfRange(all, (int) offset, (int) (offset + size));
        }

        private byte[] fromStream(ZipEntry entry, int index) throws IOException {
            long indexPos = V2_HEADER + 8L * index;
            long record;
            try (InputStream in = archive.stream(entry)) {
                in.skipNBytes(indexPos);
                byte[] raw = in.readNBytes(8);
                if (raw.length < 8) {
                    return null;
                }
                record = readLe64(raw, 0);
            }
            long size = record >>> 40;
            long offset = record & 0xFF_FFFF_FFFFL;
            if (size <= 0 || size > Integer.MAX_VALUE || offset < V2_DATA_START) {
                return null;
            }
            try (InputStream in = archive.stream(entry)) {
                in.skipNBytes(offset);
                byte[] data = in.readNBytes((int) size);
                return data.length == size ? data : null;
            }
        }
    }

    /** Compact Cache V1：bundlx 存 5 字节 offset（column-major），bundle 中瓦片前有 4 字节长度。 */
    private static final class CompactV1 implements TileStore {
        private final TilePackageArchive archive;
        private final int packetSize;
        private final Map<String, ZipEntry> bundles = new HashMap<>();
        private final Map<String, ZipEntry> indexes = new HashMap<>();
        private final BundleBytes bytes;

        private CompactV1(TilePackageArchive archive, TilePackageMetadata metadata) {
            this.archive = archive;
            this.packetSize = metadata.getPacketSize() > 0 ? metadata.getPacketSize() : BUNDLE_DIM;
            this.bytes = new BundleBytes(archive);
            for (ZipEntry entry : archive.entries()) {
                TilePackageNames.Bundle name = TilePackageNames.bundle(entry.getName(), packetSize);
                if (name == null) {
                    continue;
                }
                String mapKey = TilePackageNames.key(name.level(), name.row(), name.col());
                if (name.indexFile()) {
                    indexes.put(mapKey, entry);
                } else {
                    bundles.put(mapKey, entry);
                }
            }
        }

        @Override
        public byte[] read(int z, int x, int y) throws IOException {
            if (x < 0 || y < 0) {
                return null;
            }
            BundleKey bundleKey = key(z, y, x, packetSize);
            String mapKey = TilePackageNames.key(bundleKey.level(), bundleKey.baseRow(), bundleKey.baseCol());
            ZipEntry indexEntry = indexes.get(mapKey);
            ZipEntry bundleEntry = bundles.get(mapKey);
            if (indexEntry == null || bundleEntry == null) {
                return null;
            }
            // V1 的 bundlx 是 column-major：先按列递增，再按行递增。
            int index = (x - bundleKey.baseCol()) * packetSize + (y - bundleKey.baseRow());
            if (index < 0 || index >= BUNDLE_DIM * BUNDLE_DIM) {
                return null;
            }
            byte[] bundlx = archive.read(indexEntry);
            long at = V1_INDEX_HEADER + (long) index * V1_INDEX_ENTRY;
            if (at + V1_INDEX_ENTRY > bundlx.length) {
                return null;
            }
            long offset = readLe40(bundlx, (int) at);
            if (offset <= 0) {
                return null;
            }

            byte[] all = bytes.get(bundleEntry);
            if (all != null) {
                if (offset + 4 > all.length) {
                    return null;
                }
                long size = readLe32(all, (int) offset);
                if (size <= 0 || offset + 4 + size > all.length) {
                    return null;
                }
                return Arrays.copyOfRange(all, (int) (offset + 4), (int) (offset + 4 + size));
            }
            try (InputStream in = archive.stream(bundleEntry)) {
                in.skipNBytes(offset);
                byte[] header = in.readNBytes(4);
                if (header.length < 4) {
                    return null;
                }
                long size = readLe32(header, 0);
                if (size <= 0 || size > Integer.MAX_VALUE) {
                    return null;
                }
                byte[] data = in.readNBytes((int) size);
                return data.length == size ? data : null;
            }
        }
    }

    /** 松散式：p12/tile/L{z}/R{y}/C{x}.pbf。 */
    private static final class Loose implements TileStore {
        private final TilePackageArchive archive;
        private final Map<String, ZipEntry> tiles = new HashMap<>();

        private Loose(TilePackageArchive archive) {
            this.archive = archive;
            for (ZipEntry entry : archive.entries()) {
                TilePackageNames.Loose name = TilePackageNames.loose(entry.getName());
                if (name != null) {
                    tiles.put(TilePackageNames.key(name.level(), name.row(), name.col()), entry);
                }
            }
        }

        @Override
        public byte[] read(int z, int x, int y) throws IOException {
            ZipEntry entry = tiles.get(TilePackageNames.key(z, y, x));
            return entry == null ? null : archive.read(entry);
        }
    }

    private static final class Composite implements TileStore {
        private final List<TileStore> stores;

        private Composite(List<TileStore> stores) {
            this.stores = stores;
        }

        @Override
        public byte[] read(int z, int x, int y) throws IOException {
            for (TileStore store : stores) {
                byte[] data = store.read(z, x, y);
                if (data != null && data.length > 0) {
                    return data;
                }
            }
            return null;
        }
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
