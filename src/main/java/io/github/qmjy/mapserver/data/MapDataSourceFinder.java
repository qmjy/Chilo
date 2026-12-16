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

package io.github.qmjy.mapserver.data;

import org.geotools.util.URLs;
import org.geotools.util.factory.FactoryRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Chilo 数据源工厂的发现入口，等价于 GeoTools 的 {@code DataStoreFinder}。
 *
 * <p>使用 GeoTools 自己的 {@link FactoryRegistry} 作为服务注册表：
 * {@code META-INF/services/io.github.qmjy.mapserver.data.MapDataSourceFactorySpi}
 * 中登记的实现由 {@code ServiceLoader} 自动加载，客户端只传 GeoTools 风格的
 * {@code params}（含 {@code url}），由各工厂的 {@code canProcess()} 决定谁来处理。</p>
 */
public final class MapDataSourceFinder {

    private static final Logger LOGGER = LoggerFactory.getLogger(MapDataSourceFinder.class);

    /**
     * 与 {@code DataStoreFinder} 相同，一个类别一个注册表。
     */
    private static final FactoryRegistry REGISTRY = new FactoryRegistry(MapDataSourceFactorySpi.class);

    private MapDataSourceFinder() {
    }

    /**
     * 显式触发插件扫描（首次 {@link #getAvailableFactories()} 也会惰性触发）。
     */
    public static void scanForPlugins() {
        REGISTRY.scanForPlugins();
    }

    /**
     * 所有可用工厂，按 GeoTools 的 ordering 规则排序。
     */
    public static List<MapDataSourceFactorySpi> getAvailableFactories() {
        return REGISTRY.getFactories(MapDataSourceFactorySpi.class,
                        MapDataSourceFactorySpi::isAvailable, null)
                .toList();
    }

    /**
     * 全部工厂声明的文件后缀，供目录扫描使用，避免调用方自己写扩展名判断。
     */
    public static Set<String> getFileExtensions() {
        Set<String> extensions = new LinkedHashSet<>();
        for (MapDataSourceFactorySpi factory : getAvailableFactories()) {
            extensions.addAll(List.of(factory.getFileExtensions()));
        }
        return Set.copyOf(extensions);
    }

    /**
     * 构造 GeoTools 风格的连接参数。
     */
    public static Map<String, Object> paramsOf(File file) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put(AbstractMapDataSourceFactory.URLP.key, URLs.fileToUrl(file));
        return params;
    }

    /**
     * 找到能处理该文件的工厂。
     */
    public static Optional<MapDataSourceFactorySpi> findFactory(File file) {
        Map<String, Object> params = paramsOf(file);
        return getAvailableFactories().stream()
                .filter(factory -> factory.canProcess(params))
                .findFirst();
    }

    /**
     * 通过 SPI 打开数据源。
     *
     * @param file 数据文件
     * @return 数据源句柄；没有工厂认领或数据源无效时为 {@link Optional#empty()}
     * @throws IOException 找到工厂但连接/解析失败
     */
    public static Optional<DataSourceHandle> getDataStore(File file) throws IOException {
        return getDataStore(paramsOf(file));
    }

    /**
     * 通过 SPI 与 GeoTools 风格的参数 Map 打开数据源（对应 {@code DataStoreFinder.getDataStore(params)}）。
     */
    public static Optional<DataSourceHandle> getDataStore(Map<String, ?> params) throws IOException {
        List<MapDataSourceFactorySpi> candidates = new ArrayList<>(
                REGISTRY.getFactories(MapDataSourceFactorySpi.class,
                                factory -> factory.isAvailable() && factory.canProcess(params), null)
                        .toList());
        IOException failure = null;
        for (MapDataSourceFactorySpi factory : candidates) {
            try {
                DataSourceHandle handle = factory.createDataSource(params);
                if (handle == null) {
                    continue;
                }
                if (handle.isValid()) {
                    return Optional.of(handle);
                }
                handle.close();
            } catch (IOException e) {
                failure = e;
                LOGGER.warn("数据源工厂 {} 无法打开资源：{}", factory.getDisplayName(), e.getMessage());
            }
        }
        if (failure != null) {
            throw failure;
        }
        return Optional.empty();
    }
}
