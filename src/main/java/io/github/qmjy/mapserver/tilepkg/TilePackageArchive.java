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

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;

/**
 * Tile package 的 zip 容器。
 *
 * <p>Esri/tile-package-spec 规定 tpk/tpkx/vtpk 都是 zip 包。国产 ArcGIS Pro 生成的包里，
 * 图层目录名可能是 GBK 或 CP437 编码而非 UTF-8；Java 默认用 UTF-8 解码条目名会抛
 * {@link IllegalArgumentException}，所以这里逐个尝试常见编码，并把条目按「小写全路径」建索引，
 * 避免依赖条目名的精确拼写（conf.xml / Conf.xml、p12 前缀差异、中文目录名等）。</p>
 */
public final class TilePackageArchive implements AutoCloseable {

    private static final Logger LOGGER = LoggerFactory.getLogger(TilePackageArchive.class);
    private static final List<Charset> CHARSETS = List.of(
            StandardCharsets.UTF_8,
            Charset.forName("GBK"),
            Charset.forName("IBM437"));

    private final File file;
    private ZipFile zip;
    private final List<ZipEntry> entries;
    private final Map<String, ZipEntry> byLowerName;

    private TilePackageArchive(File file, ZipFile zip, List<ZipEntry> entries) {
        this.file = file;
        this.zip = zip;
        this.entries = entries;
        this.byLowerName = new HashMap<>();
        for (ZipEntry entry : entries) {
            byLowerName.putIfAbsent(entry.getName().replace('\\', '/').toLowerCase(Locale.ROOT), entry);
        }
    }

    public static TilePackageArchive open(File file) throws IOException {
        IOException last = null;
        for (Charset charset : CHARSETS) {
            ZipFile candidate = null;
            try {
                candidate = new ZipFile(file, charset);
                List<ZipEntry> entries = new ArrayList<>();
                Enumeration<? extends ZipEntry> enumeration = candidate.entries();
                while (enumeration.hasMoreElements()) {
                    ZipEntry entry = enumeration.nextElement();
                    if (!entry.isDirectory()) {
                        entries.add(entry);
                    }
                }
                if (charset != StandardCharsets.UTF_8) {
                    LOGGER.info("Tile package 条目名使用 {} 编码：{}", charset, file.getName());
                }
                return new TilePackageArchive(file, candidate, entries);
            } catch (IllegalArgumentException | ZipException e) {
                closeQuietly(candidate);
                last = new IOException("文件不是有效的 zip 包，或条目名无法用 " + charset + " 解码：" + file, e);
            }
        }
        throw last == null ? new IOException("无法打开 tile package：" + file) : last;
    }

    public File file() {
        return file;
    }

    public List<ZipEntry> entries() {
        return entries;
    }

    public ZipEntry entry(String name) {
        return byLowerName.get(name.replace('\\', '/').toLowerCase(Locale.ROOT));
    }

    /** 返回第一个路径以给定后缀结尾的条目（忽略大小写）。 */
    public ZipEntry findBySuffix(String suffix) {
        String lower = suffix.toLowerCase(Locale.ROOT);
        for (ZipEntry entry : entries) {
            if (entry.getName().replace('\\', '/').toLowerCase(Locale.ROOT).endsWith(lower)) {
                return entry;
            }
        }
        return null;
    }

    /** 返回所有路径以给定后缀结尾的条目（忽略大小写）。 */
    public List<ZipEntry> findAllBySuffix(String suffix) {
        String lower = suffix.toLowerCase(Locale.ROOT);
        List<ZipEntry> result = new ArrayList<>();
        for (ZipEntry entry : entries) {
            if (entry.getName().replace('\\', '/').toLowerCase(Locale.ROOT).endsWith(lower)) {
                result.add(entry);
            }
        }
        return result;
    }

    public byte[] read(ZipEntry entry) throws IOException {
        try (InputStream in = stream(entry)) {
            return in.readAllBytes();
        }
    }

    /**
     * 只读取条目前 {@code maxBytes} 个字节。扫描 bundle 索引时不需要把整个
     * （可能几十 MB 的）bundle 解压进内存。
     */
    public byte[] readPrefix(ZipEntry entry, int maxBytes) throws IOException {
        long declared = entry.getSize();
        int length = (int) Math.min(maxBytes, declared < 0 ? maxBytes : declared);
        if (length <= 0) {
            return new byte[0];
        }
        try (InputStream in = stream(entry)) {
            return in.readNBytes(length);
        }
    }

    public InputStream stream(ZipEntry entry) throws IOException {
        ZipFile current = zip;
        if (current == null) {
            throw new IOException("Tile package 已释放：" + file);
        }
        return current.getInputStream(entry);
    }

    public boolean isClosed() {
        return zip == null;
    }

    @Override
    public void close() {
        closeQuietly(zip);
        zip = null;
    }

    private static void closeQuietly(ZipFile zipFile) {
        if (zipFile != null) {
            try {
                zipFile.close();
            } catch (IOException ignored) {
                // 关闭失败不影响主流程
            }
        }
    }
}
