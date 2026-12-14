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

package io.github.qmjy.mapserver.spec.mapbox;

import java.util.Map;

import lombok.Data;

/**
 * TileJSON 3.0.0 的 {@code vector_layers} 条目。
 *
 * <p>规范：<a href="https://github.com/mapbox/tilejson-spec/tree/master/3.0.0">TileJSON V3.0.0 - vector_layers</a>
 * （{@link #SPEC_URL}），厂商 Mapbox。</p>
 */
@Data
public class VectorLayer {

    /** 本类依据的规范文档地址。 */
    public static final String SPEC_URL = "https://github.com/mapbox/tilejson-spec/tree/master/3.0.0";

    private String id;
    private String description;
    private String minzoom;
    private String maxzoom;
    private Map<String, Object> fields;
    private String[] geometry;
}
