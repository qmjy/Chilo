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

package io.github.qmjy.mapserver.tilepkg;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.qmjy.mapserver.spec.esri.EsriVectorTilePackage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;

/**
 * vtpk 包内资源（字体、雪碧图、样式、服务根信息）的规范读取器。
 *
 * <p>资源布局由 {@link EsriVectorTilePackage} 定义；这里只做「按后缀找条目 + 解码」，
 * 不拼接 HTTP 地址，地址由开放接口层根据当前请求生成。</p>
 */
public final class VtpkResources {

    private static final Logger LOGGER = LoggerFactory.getLogger(VtpkResources.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final TilePackageArchive archive;

    public VtpkResources(TilePackageReader reader) {
        this.archive = reader.archive();
    }

    /** 按路径后缀读取资源字节，不存在返回 {@code null}。 */
    public byte[] read(String suffix) {
        ZipEntry entry = archive.findBySuffix(suffix);
        if (entry == null) {
            return null;
        }
        try {
            return archive.read(entry);
        } catch (IOException e) {
            LOGGER.warn("读取 vtpk 资源 {} 失败：{}", suffix, e.getMessage());
            return null;
        }
    }

    /** 字形 PBF：{@code resources/fonts/<fontstack>/<range>.pbf}。 */
    public byte[] font(String fontStack, String range) {
        return read(EsriVectorTilePackage.FONTS_DIR + fontStack + "/" + range + ".pbf");
    }

    /** 雪碧图：{@code resources/sprites/<name>.json|png}，兼容 {@code sprite@2x}。 */
    public byte[] sprite(String name, String extension) {
        return read(EsriVectorTilePackage.SPRITES_DIR + name + "." + extension);
    }

    /** 服务根 root.json：包里有多份 root.json，取路径最短的那份（如 {@code p12/root.json}）。 */
    public byte[] serviceRoot() {
        List<ZipEntry> candidates = archive.findAllBySuffix("/" + EsriVectorTilePackage.SERVICE_ROOT);
        return candidates.stream()
                .min(Comparator.comparingInt(e -> e.getName().replace('\\', '/').split("/").length))
                .map(entry -> {
                    try {
                        return archive.read(entry);
                    } catch (IOException e) {
                        LOGGER.warn("读取 vtpk 服务根信息失败：{}", e.getMessage());
                        return null;
                    }
                })
                .orElse(null);
    }

    /** 包内所有字体栈名，顺序稳定。 */
    public List<String> fontStacks() {
        Set<String> names = new LinkedHashSet<>();
        for (ZipEntry entry : archive.entries()) {
            String name = EsriVectorTilePackage.fontStackOf(entry.getName());
            if (name != null && !name.isBlank()) {
                names.add(name);
            }
        }
        return new ArrayList<>(names);
    }

    /** 包内雪碧图基名（不含扩展名），如 {@code sprite}、{@code sprite@2x}。 */
    public List<String> spriteNames() {
        Set<String> names = new LinkedHashSet<>();
        for (ZipEntry entry : archive.entries()) {
            String lower = entry.getName().replace('\\', '/').toLowerCase(Locale.ROOT);
            if (!lower.contains(EsriVectorTilePackage.SPRITES_DIR)) {
                continue;
            }
            String name = EsriVectorTilePackage.spriteNameOf(entry.getName());
            if (name != null && (lower.endsWith(".json") || lower.endsWith(".png"))) {
                names.add(name);
            }
        }
        return new ArrayList<>(names);
    }

    /** 解析包内 MapLibre Style v8，失败返回 {@code null}。 */
    public JsonNode style() {
        byte[] raw = read(EsriVectorTilePackage.STYLE_ROOT);
        if (raw == null) {
            return null;
        }
        try {
            return MAPPER.readTree(raw);
        } catch (IOException e) {
            LOGGER.warn("解析 vtpk 内置样式失败：{}", e.getMessage());
            return null;
        }
    }

    /** 样式里引用的全部 {@code source-layer}，用于生成 TileJSON.vector_layers。 */
    public List<String> sourceLayers() {
        JsonNode style = style();
        Set<String> layers = new LinkedHashSet<>();
        if (style != null && style.path("layers").isArray()) {
            for (JsonNode layer : style.path("layers")) {
                String id = layer.path("source-layer").asText("");
                if (!id.isBlank()) {
                    layers.add(id);
                }
            }
        }
        return new ArrayList<>(layers);
    }

    /** 样式的署名（Esri 常放在 {@code sources.<id>.attribution}）。 */
    public String attribution() {
        JsonNode style = style();
        if (style == null || !style.path("sources").isObject()) {
            return null;
        }
        for (JsonNode source : style.path("sources")) {
            String value = source.path("attribution").asText("");
            if (!value.isBlank()) {
                return value;
            }
        }
        return null;
    }

    public static ObjectMapper mapper() {
        return MAPPER;
    }
}
