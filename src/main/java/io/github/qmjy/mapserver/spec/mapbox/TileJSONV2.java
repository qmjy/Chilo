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

import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 协议：<a href="https://github.com/mapbox/tilejson-spec/tree/master/2.2.0">TileJSON V2.2.0</a>
 * （{@link #SPEC_URL}），厂商 Mapbox。
 */
@EqualsAndHashCode(callSuper = true)
@Data
public class TileJSONV2 extends TileJSON {

    /** 本类依据的规范文档地址。 */
    public static final String SPEC_URL = "https://github.com/mapbox/tilejson-spec/tree/master/2.2.0";

    /**
     * REQUIRED.
     * A semver.org style version number. Describes the version of the TileJSON spec that is implemented by this JSON object.
     */
    private String tilejson = "2.2.0";
}
