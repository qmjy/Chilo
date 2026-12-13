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

import io.github.qmjy.mapserver.util.IOUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;

/**
 * Tile package 的统一读取入口：解析元数据 + 按 z/x/y 取瓦片。
 *
 * <p>实现只依赖 JDK、Jackson 与 GeoTools（坐标系解析/换算），不含任何本地库，
 * 因此可以在 x86 / ARM 等不同 CPU 架构上运行。</p>
 */
public final class TilePackageReader implements AutoCloseable {

    private static final Logger LOGGER = LoggerFactory.getLogger(TilePackageReader.class);

    private final TilePackageArchive archive;
    private final TilePackageMetadata metadata;
    private final TileStore store;
    private boolean closed;

    private TilePackageReader(TilePackageArchive archive, TilePackageMetadata metadata, TileStore store) {
        this.archive = archive;
        this.metadata = metadata;
        this.store = store;
    }

    public static TilePackageReader open(File file, boolean vector) throws IOException {
        TilePackageArchive archive = TilePackageArchive.open(file);
        try {
            TilePackageMetadata metadata = TilePackageParser.parse(archive, vector);
            TileStore store = TileStores.create(archive, metadata);
            return new TilePackageReader(archive, metadata, store);
        } catch (IOException | RuntimeException e) {
            archive.close();
            throw e;
        }
    }

    public TilePackageMetadata metadata() {
        return metadata;
    }

    /**
     * 读取瓦片并返回对外可直接使用的字节：vtpk 中的 gzip MVT 会在此解压。
     *
     * @return 瓦片字节；不存在或读取失败返回 {@code null}
     */
    public byte[] readTile(int z, int x, int y) {
        if (closed || z < 0 || x < 0 || y < 0) {
            return null;
        }
        try {
            byte[] data = store.read(z, x, y);
            if (data == null || data.length == 0) {
                return null;
            }
            if (IOUtils.isGZIP(data)) {
                byte[] uncompressed = IOUtils.unGzip(data);
                return uncompressed.length == 0 ? null : uncompressed;
            }
            return data;
        } catch (IOException | RuntimeException e) {
            LOGGER.error("读取 tile package 瓦片 {}/{}/{} 失败：{}", z, x, y, e.getMessage());
            return null;
        }
    }

    public boolean isGzipCompressed() {
        return metadata.isGzipCompressed();
    }

    public boolean isClosed() {
        return closed;
    }

    @Override
    public void close() {
        if (!closed) {
            closed = true;
            archive.close();
        }
    }
}
