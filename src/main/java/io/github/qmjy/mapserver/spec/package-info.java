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

/**
 * 地图厂商 / 标准组织的开放规范协议定义。
 *
 * <p>按厂商划分<b>子包</b>，一个子包只放该厂商的协议模型、字段定义与二进制布局常量；
 * 每个类都要在类注释里给出所依据的规范文档地址，并提供 {@code SPEC_URL} 常量，
 * 便于接口文档和运行时自检直接引用：</p>
 *
 * <ul>
 *     <li>{@code io.github.qmjy.mapserver.spec.mapbox} —— Mapbox 的
 *         <a href="https://github.com/mapbox/tilejson-spec">TileJSON</a> 2.2.0 / 3.0.0 协议；</li>
 *     <li>{@code io.github.qmjy.mapserver.spec.esri} —— Esri 的
 *         <a href="https://github.com/Esri/tile-package-spec">tile-package-spec</a>、
 *         <a href="https://github.com/Esri/raster-tiles-compactcache">raster-tiles-compactcache</a>
 *         瓦片包定义（tpk / tpkx / vtpk、Compact Cache V1 / V2）。</li>
 * </ul>
 *
 * <p>运行时解析代码放在 {@code io.github.qmjy.mapserver.tilepkg} 等包中，
 * 只消费本包的定义，不在这里混入业务逻辑。</p>
 */
package io.github.qmjy.mapserver.spec;
