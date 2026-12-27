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

import java.util.List;

/**
 * Mapbox {@code TileJSON} 协议的公共字段。
 *
 * <p>规范：<a href="https://github.com/mapbox/tilejson-spec/tree/master/3.0.0">TileJSON 3.0.0</a>
 * （{@link #SPEC_URL}）。具体版本由 {@link TileJSONV2} / {@link TileJSONV3} 补充
 * {@code tilejson} 版本字段。</p>
 *
 * @see <a href="https://github.com/mapbox/tilejson-spec">mapbox/tilejson-spec</a>
 */
@Data
public class TileJSON {

    /** 本类依据的规范文档地址。 */
    public static final String SPEC_URL = "https://github.com/mapbox/tilejson-spec/tree/master/3.0.0";

    /**
     * OPTIONAL. String. Default: null.
     * A name describing the set of tiles. The name can contain any legal character. Implementations SHOULD NOT interpret the name as HTML.
     */
    private String name;

    /**
     * OPTIONAL. String. Default: null.
     * A text description of the set of tiles. The description can contain any valid unicode character as described by the JSON specification RFC 8259.
     */
    private String description;

    /**
     * OPTIONAL. String. Default: "1.0.0".
     * A semver.org style version number of the tiles.
     * When changes across tiles are introduced the minor version MUST change.
     * This may lead to cut off labels. Therefore, implementors can decide to clean their cache when the minor version changes.
     * Changes to the patch level MUST only have changes to tiles that are contained within one tile.
     * When tiles change significantly, such as updating a vector tile layer name, the major version MUST be increased.
     * Implementations MUST NOT use tiles with different major versions.
     */
    private String version;


    /**
     * OPTIONAL. String. Default: null.
     * Contains an attribution to be displayed when the map is shown to a user.
     * Implementations MAY decide to treat this as HTML or literal text.
     * For security reasons, make absolutely sure that this content can't be abused as a vector for XSS or beacon tracking.
     */
    private String attribution;


    /**
     * OPTIONAL. String. Default: "xyz".
     * Either "xyz" or "tms". Influences the y direction of the tile coordinates. The global-mercator (aka Spherical Mercator) profile is assumed.
     */
    private String scheme;


    /**
     * OPTIONAL. Default: 0. >= 0, <= 22.
     * An integer specifying the minimum zoom level.
     */
    private int minzoom;

    /**
     * OPTIONAL. Default: 22. >= 0, <= 22.
     * An integer specifying the maximum zoom level. MUST be >= minzoom.
     */
    private int maxzoom;

    /**
     * OPTIONAL. Array. Default: []. An array of interactivity endpoints. {z}, {x} and {y} are replaced with the corresponding integers.
     * If multiple endpoints are specified, clients may use any combination of endpoints.
     * All endpoints MUST return the same content for the same URL.
     * If the array doesn't contain any entries, interactivity is not supported for this tileset.
     * See <a href="https://github.com/mapbox/utfgrid-spec/tree/master/1.2">utfgrid-spec 1.2</a> for the interactivity specification.
     */
    private String[] grids;


    /**
     * OPTIONAL. Array. Default: [ -180, -85.05112877980659, 180, 85.0511287798066 ] (xyz-compliant tile bounds)
     * The maximum extent of available map tiles.
     * Bounds MUST define an area covered by all zoom levels.
     * The bounds are represented in WGS 84 latitude and longitude values, in the order left, bottom, right, top. Values may be integers or floating point numbers.
     * The minimum/maximum values for longitude and latitude are -180/180 and -90/90 respectively. Bounds MUST NOT "wrap" around the ante-meridian.
     * If bounds are not present, the default value MAY assume the set of tiles is globally distributed.
     */
    private float[] bounds;


    /** OPTIONAL. Array. 3.0.0 的 {@code vector_layers}，见 {@link VectorLayer}。 */
    private List<VectorLayer> vector_layers;

    /**
     * OPTIONAL. Array. Default: null.
     * The first value is the longitude, the second is latitude (both in WGS:84 values), the third value is the zoom level as an integer.
     * Longitude and latitude MUST be within the specified bounds. The zoom level MUST be between minzoom and maxzoom.
     * Implementations MAY use this center value to set the default location.
     * If the value is null, implementations MAY use their own algorithm for determining a default location.
     */
    private float[] center;

    /**
     * OPTIONAL. String. Default: null.
     * Contains a legend to be displayed with the map.
     * Implementations MAY decide to treat this as HTML or literal text.
     * For security reasons, make absolutely sure that this field can't be abused as a vector for XSS or beacon tracking.
     */
    private String legend;

    /**
     * OPTIONAL. String. Default: null.
     * Contains a mustache template to be used to format data from grids for interaction.
     * See <a href="https://github.com/mapbox/utfgrid-spec/tree/master/1.2">utfgrid-spec 1.2</a> for the interactivity specification.
     */
    private String template;

    /**
     * REQUIRED. String.
     * An array of tile endpoints. {z}, {x} and {y}, if present, are replaced with the corresponding integers.
     * If multiple endpoints are specified, clients may use any combination of endpoints. All endpoint urls MUST be absolute.
     * All endpoints MUST return the same content for the same URL. The array MUST contain at least one endpoint. The tile extension is NOT limited to any particular format.
     * Some of the more popular are: mvt, vector.pbf, png, webp, and jpg.
     */
    private String[] tiles;

    /**
     * Custom Properties
     **/
    private String format;


    /**
     * 非官方属性
     */
    private String type;
}
