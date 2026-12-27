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

package io.github.qmjy.mapserver.config;

import io.github.qmjy.mapserver.data.MapDataSourceFinder;
import org.geotools.util.factory.GeoTools;
import org.geotools.util.factory.Hints;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * GeoTools 插件体系初始化，必须在任何数据源扫描之前执行。
 *
 * <p>{@link GeoTools#init(Hints)} 是 GeoTools 官方的启动步骤：把 GeoTools 内部的
 * {@code java.util.logging} 桥接到 Spring Boot 的 Logback/SLF4J，并把全局
 * {@link Hints#FORCE_LONGITUDE_FIRST_AXIS_ORDER} 固定下来，避免每次调用
 * {@code CRS.decode(code, true/false)} 时混用两套轴序缓存。</p>
 *
 * <p>随后触发 {@link MapDataSourceFinder#scanForPlugins()}，让 GeoTools 的
 * {@code FactoryRegistry} 通过 {@code ServiceLoader} 装载
 * {@code META-INF/services} 里登记的数据源工厂。</p>
 */
@Component
@Order(0)
public class GeoToolsBootstrap implements ApplicationRunner {

    private static final Logger LOGGER = LoggerFactory.getLogger(GeoToolsBootstrap.class);

    @Override
    public void run(ApplicationArguments args) {
        Hints hints = new Hints(Hints.FORCE_LONGITUDE_FIRST_AXIS_ORDER, Boolean.TRUE);
        GeoTools.init(hints);
        MapDataSourceFinder.scanForPlugins();
        LOGGER.info("GeoTools SPI 已就绪，数据源工厂数：{}", MapDataSourceFinder.getAvailableFactories().size());
    }
}
