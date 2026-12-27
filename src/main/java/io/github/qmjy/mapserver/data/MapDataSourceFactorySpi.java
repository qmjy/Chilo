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

import org.geotools.api.data.DataAccessFactory.Param;
import org.geotools.util.factory.Factory;

import java.io.IOException;
import java.util.Map;

/**
 * Chilo 数据源工厂服务接口，遵循 GeoTools 的插件（SPI）规范。
 *
 * <p>{@link Factory} 是 GeoTools 插件体系的基接口，其 Javadoc 规定：每个子接口定义一个
 * <cite>service</cite>，实现类需提供公开无参构造器，并把实现类全限定名写入
 * {@code META-INF/services/}<var>接口全限定名</var> 文件，由
 * {@code FactoryRegistry.scanForPlugins()}（内部是 {@code ServiceLoader}）自动发现。</p>
 *
 * <p>本接口刻意沿用 {@code DataAccessFactory} 的调用约定：{@code params} 参数 Map、
 * {@link Param} 描述的 {@link #getParametersInfo()}、{@link #canProcess(Map)} 和
 * {@link #isAvailable()}；客户端永远通过 {@link MapDataSourceFinder} 使用工厂，不直接 new 实现类。
 * 对 GeoTools 已提供 {@code DataStoreFactorySpi} 的格式（shapefile / gpkg），工厂内部再委托
 * {@code DataStoreFinder}，从而完全走 GeoTools 的 SPI 发现链。</p>
 */
public interface MapDataSourceFactorySpi extends Factory {

    /** 面向用户的名称。 */
    String getDisplayName();

    /** 面向用户的描述。 */
    String getDescription();

    /** 该工厂负责的数据源类型。 */
    DataSourceKind getKind();

    /** 该工厂能识别的小写文件扩展名（含点，例如 {@code .vtpk}）。 */
    String[] getFileExtensions();

    /** 与 {@code DataAccessFactory#getParametersInfo()} 同语义的连接参数描述。 */
    Param[] getParametersInfo();

    /** 与 {@code DataAccessFactory#canProcess(Map)} 同语义：校验参数与文件后缀。 */
    boolean canProcess(Map<String, ?> params);

    /** 与 {@code DataAccessFactory#isAvailable()} 同语义：依赖是否齐备。 */
    boolean isAvailable();

    /**
     * 按参数创建数据源句柄。
     *
     * @param params 至少包含 {@code url}（{@code java.net.URL} 或可转换的字符串）
     * @return 数据源句柄；无法识别时返回 {@code null}
     * @throws IOException 找到合适工厂但无法连接/解析数据源
     */
    DataSourceHandle createDataSource(Map<String, ?> params) throws IOException;
}
