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
import java.util.zip.ZipEntry;

/**
 * Tile package 的统一读取入口：解析元数据 + 按 z/x/y 取瓦片。
 *
 * <p>实现只依赖 JDK、Jackson 与 GeoTools（坐标系解析/换算），不含任何本地库，
 * 因此可以在 x86 / ARM 等不同 CPU 架构上运行。</p>
 */
public final class TilePackageReader implements AutoCloseable {

    private static final Logger LOGGER = LoggerFactory.getLogger(TilePackageReader.class);

    /** 探测默认视图时最多向下尝试的层级数，避免稀疏包在元数据接口上反复解压 bundle。 */
    private static final int CENTER_PROBE_LIMIT = 8;

    private final TilePackageArchive archive;
    private final TilePackageMetadata metadata;
    private final TileStore store;
    private boolean closed;
    private boolean centerResolved;
    private float[] suggestedCenter;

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

    /** 暴露 zip 容器，供 vtpk 包内资源（字体 / 雪碧图 / 样式）开放接口使用。 */
    public TilePackageArchive archive() {
        return archive;
    }

    /**
     * 按路径后缀读取包内资源，忽略大小写与 {@code p12} 之类的前缀目录差异。
     *
     * @return 资源字节；不存在或已释放返回 {@code null}
     */
    public byte[] readResource(String suffix) {
        if (closed) {
            return null;
        }
        ZipEntry entry = archive.findBySuffix(suffix);
        if (entry == null) {
            return null;
        }
        try {
            return archive.read(entry);
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("读取 tile package 资源 {} 失败：{}", suffix, e.getMessage());
            return null;
        }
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

    /**
     * TileJSON.center 的建议初始视图：bounds 中心 + 该位置<b>确实有瓦片</b>的最高缩放层级。
     *
     * <p>{@link TilePackageMetadata#defaultCenter()} 给出的 {@code maxZoom - 2} 只是切片方案的
     * 能力，稀疏包（如 ChineseLabel_WGS_20241206.vtpk）在中心点的 z18/z19/z20 一片瓦片都没有。
     * 预览页据此请求若干 404 瓦片，即使样式、字体、雪碧图全部加载成功也是整屏空白。
     * 这里从建议层级向下逐层用 {@link #readTile(int, int, int)} 实测，命中即返回；
     * 全部落空时再向上试探到 maxZoom，仍无数据才保留声明值。结果按 reader 缓存。</p>
     *
     * <p>注意 {@link #readTile(int, int, int)} 的 y 是<b>包内行号</b>（top-left 原点，等价 XYZ），
     * 而 HTTP 层 {@code /api/tilesets} 收到的是 TMS y；{@link #tileAt(double, double, int)}
     * 直接返回包内行号，因此这里不需要做 {@link TilePackageCoordinates} 翻转。</p>
     *
     * @return {@code [lon, lat, zoom]}；没有 bounds 时返回 {@code null}
     */
    public synchronized float[] suggestedCenter() {
        if (centerResolved) {
            return suggestedCenter;
        }
        centerResolved = true;
        float[] center = metadata.defaultCenter();
        suggestedCenter = center;
        if (center == null || closed) {
            return suggestedCenter;
        }
        int preferred = (int) center[2];
        int low = Math.max(metadata.getMinZoom(), preferred - CENTER_PROBE_LIMIT + 1);
        for (int z = preferred; z >= low; z--) {
            if (hasTileAt(center, z)) {
                suggestedCenter = new float[]{center[0], center[1], z};
                return suggestedCenter;
            }
        }
        for (int z = preferred + 1; z <= Math.min(metadata.getMaxZoom(), preferred + CENTER_PROBE_LIMIT); z++) {
            if (hasTileAt(center, z)) {
                suggestedCenter = new float[]{center[0], center[1], z};
                return suggestedCenter;
            }
        }
        LOGGER.debug("瓦片包 {} 在 bounds 中心没有探测到瓦片，沿用 center={}", metadata.getName(), preferred);
        return suggestedCenter;
    }

    private boolean hasTileAt(float[] center, int zoom) {
        long[] tile = tileAt(center[0], center[1], zoom);
        return tile != null && readTile(zoom, (int) tile[0], (int) tile[1]) != null;
    }

    /**
     * WGS84 经纬度在指定层级对应的瓦片列号与包内行号（XYZ / top-left 原点）。
     *
     * @return {@code [x, row]}；层级或经纬度越界时返回 {@code null}
     */
    static long[] tileAt(double lon, double lat, int zoom) {
        if (zoom < 0 || zoom > 30 || Double.isNaN(lon) || Double.isNaN(lat)) {
            return null;
        }
        long size = 1L << zoom;
        double clampedLat = Math.max(-85.05112878, Math.min(85.05112878, lat));
        long x = (long) Math.floor((lon + 180.0) / 360.0 * size);
        double sin = Math.sin(Math.toRadians(clampedLat));
        long row = (long) Math.floor((0.5 - Math.log((1 + sin) / (1 - sin)) / (4 * Math.PI)) * size);
        if (x < 0 || x >= size || row < 0 || row >= size) {
            return null;
        }
        return new long[]{x, row};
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
