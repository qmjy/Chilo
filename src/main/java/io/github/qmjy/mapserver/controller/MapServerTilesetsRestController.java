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
 *   distributed under the License is distributed on an "AS IS" BASIS,
 *   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *   See the License for the specific language governing permissions and
 *   limitations under the License.
 */

package io.github.qmjy.mapserver.controller;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import io.github.qmjy.mapserver.MapServerDataCenter;
import io.github.qmjy.mapserver.config.AppConfig;
import io.github.qmjy.mapserver.config.Swagger3Config;
import io.github.qmjy.mapserver.model.*;
import io.github.qmjy.mapserver.model.osm.pbf.OsmPbfTileOfReadable;
import io.github.qmjy.mapserver.service.AsyncService;
import io.github.qmjy.mapserver.spec.esri.EsriVectorTilePackage;
import io.github.qmjy.mapserver.spec.mapbox.TileJSON;
import io.github.qmjy.mapserver.tilepkg.TilePackageCoordinates;
import io.github.qmjy.mapserver.tilepkg.TilePackageFormats;
import io.github.qmjy.mapserver.tilepkg.TilePackageMetadata;
import io.github.qmjy.mapserver.tilepkg.TilePackageReader;
import io.github.qmjy.mapserver.tilepkg.VtpkResources;
import io.github.qmjy.mapserver.util.*;
import io.github.sebasbaumh.mapbox.vectortile.adapt.jts.model.JtsMvt;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.lang.Nullable;
import org.springframework.util.FileCopyUtils;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.util.UriUtils;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.List;


/**
 * Mbtiles支持的数据库访问API。<br>
 * MBTiles 1.3 规范定义：<a href="https://github.com/mapbox/mbtiles-spec/blob/master/1.3/spec.md">MBTiles 1.3</a>
 *
 * <p>瓦片服务与 Esri vtpk 包内资源统一由 {@code /api/tilesets} 提供：除瓦片本身，vtpk 还自带
 * MapLibre Style v8、字形（fonts）、雪碧图（sprites）、服务根信息与瓦片索引，资源布局见
 * {@link EsriVectorTilePackage}（<a href="https://github.com/Esri/tile-package-spec">规范地址</a>）。
 * 这些条目按 {@code /api/tilesets/{tileset}/...} 映射成稳定的、无需鉴权的 HTTP 地址，
 * 并把样式里的相对引用改写成绝对地址，使标准 MapLibre / OpenLayers 客户端可以直接渲染整个包。
 * 仅 .vtpk 有效的接口用 {@link #isVtpk(String)} 按文件名拦截，其它文件名返回 400 与提示信息；
 * 这些接口在 Swagger 文档中单独归入 {@value Swagger3Config#VTPK_TAG} 分组。</p>
 *
 * @author liushaofeng
 */
@RestController
@RequestMapping("/api/tilesets")
@Tag(name = "地图瓦片服务管理", description = "地图瓦片服务通用接口能力（mbtiles / tpk / tpkx / 松散 pbf / .vtpk 瓦片本身均可用）；仅 .vtpk 支持的包内资源接口已单独归入「" + Swagger3Config.VTPK_TAG + "」分组")
public class MapServerTilesetsRestController extends BaseController {
    private static final Logger logger = LoggerFactory.getLogger(MapServerTilesetsRestController.class);

    /** springdoc 接口文档里统一声明的 vtpk 文件名约束。 */
    private static final String VTPK_ONLY_DESCRIPTION =
            "约束：仅支持以 .vtpk 结尾且已被服务加载的 Esri 矢量瓦片包；传入 .mbtiles / .tpk / .tpkx / 松散 pbf 目录等其它文件名时返回 400 与错误提示，包不存在或包内缺少该资源时返回 404。";

    /** springdoc 接口文档里统一声明的 vtpk 路径参数说明。 */
    private static final String VTPK_TILESET_PARAM =
            "vtpk 文件名（必须以 .vtpk 结尾），例如 ChineseLabel_WGS_20241206.vtpk；其它文件名返回 400 提示";

    private final AsyncService asyncService;
    private final MapServerDataCenter mapServerDataCenter;
    private final AppConfig appConfig;

    public MapServerTilesetsRestController(AsyncService asyncService, AppConfig appConfig, MapServerDataCenter mapServerDataCenter) {
        this.asyncService = asyncService;
        this.mapServerDataCenter = mapServerDataCenter;
        this.appConfig = appConfig;
    }

    /**
     * 返回瓦片集列表
     *
     * @return 瓦片集列表
     */
    @GetMapping(value = "", produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    @Operation(summary = "瓦片集", description = "当前已经被加载到的有效瓦片集数据")
    public ResponseEntity<Map<String, Object>> getTilesList() {
        Map<String, AbstractTile> tilesMap = mapServerDataCenter.getTilesMap();
        HashMap<String, TileSetsViewModel> objectObjectHashMap = new HashMap<>();

        for (Map.Entry<String, AbstractTile> next : tilesMap.entrySet()) {
            objectObjectHashMap.put(next.getKey(), new TileSetsViewModel(next.getValue()));
        }
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(ResponseMapUtil.ok(objectObjectHashMap));
    }

    /**
     * 返回瓦片集数据的元数据，默认返回<a href="https://github.com/mapbox/tilejson-spec/tree/master/3.0.0">3.0.0</a>版本。
     * .vtpk 数据源返回由包内 root.json / 样式拼装的 TileJSON，附带 sprite / glyphs / style / vector_layers。
     *
     * @return 瓦片集的元数据
     */
    @GetMapping(value = {"/{tileset}/tiles.json", "/{tileset}/tilejson"}, produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    @Operation(summary = "获取瓦片集数据的元数据信息", description = "获取瓦片集数据的元数据信息（TileJSON 3.0.0）。约束：.vtpk 文件名走包内 TileJSON，额外返回 style / glyphs / sprite / fonts / vector_layers，且资源地址为按当前请求生成的绝对地址；其它数据源返回通用 TileJSON。")
    public ResponseEntity<Object> getTilesJson(@PathVariable @Parameter(description = "待查询的瓦片数据源或文件夹名字，例如：Chengdu.mbtiles；.vtpk 结尾时返回包内 TileJSON") String tileset,
                                               HttpServletRequest request) {
        AbstractTile tilesFileModel = mapServerDataCenter.getTilesFileModel(tileset);
        if (SystemUtils.checkTilesetName(tileset)) {
            return new ResponseEntity<>(HttpStatus.BAD_REQUEST);
        }

        if (isVtpk(tileset)) {
            VectorTileOfTpk vtpk = vtpkModel(tileset);
            return vtpk == null
                    ? ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(ResponseMapUtil.notFound())
                    : ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(buildVtpkTileJson(tileset, vtpk, request));
        }

        if (tilesFileModel == null) {
            return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(ResponseMapUtil.notFound());
        }

        TileJSON tileJSON = tilesFileModel.getTileJSON();
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(tileJSON);
    }

    // ------------------------------------------------------------ VTPK 包内资源（仅 .vtpk 有效）
    // 以下接口在 Swagger 中统一归入 Swagger3Config.VTPK_TAG 分组，与通用瓦片接口隔离展示。

    /** 列出已加载的 vtpk 及其资源入口；接口本身不带文件名参数，只返回 .vtpk 数据源。 */
    @GetMapping(value = "/vtpk", produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    @Operation(tags = Swagger3Config.VTPK_TAG, summary = "列出全部 VTPK 包及资源入口", description = "约束：本接口不带 tileset 文件名参数，仅列出已加载且以 .vtpk 结尾的瓦片集，逐项返回包内资源开放接口地址；其它格式不在此清单中。")
    public ResponseEntity<Map<String, Object>> listVtpkPackages(HttpServletRequest request) {
        Map<String, Object> packages = new LinkedHashMap<>();
        mapServerDataCenter.getTilesMap().keySet().stream()
                .filter(MapServerTilesetsRestController::isVtpk)
                .sorted()
                .forEach(name -> packages.put(name, resourceUrls(name, request, null)));
        return ResponseEntity.ok(ResponseMapUtil.ok(packages));
    }

    /**
     * 资源清单：所有可访问地址、字体栈与雪碧图名称。
     */
    @GetMapping(value = "/{tileset}/resources", produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    @Operation(tags = Swagger3Config.VTPK_TAG, summary = "查询 VTPK 包内资源清单", description = "返回字体 / 雪碧图 / 样式 / TileJSON 等开放接口地址。" + VTPK_ONLY_DESCRIPTION)
    public ResponseEntity<Map<String, Object>> resources(@PathVariable @Parameter(description = VTPK_TILESET_PARAM) String tileset,
                                                         HttpServletRequest request) {
        ResponseEntity<Map<String, Object>> reject = rejectNonVtpk(tileset);
        if (reject != null) {
            return reject;
        }
        VtpkResources resources = vtpkResources(tileset);
        if (resources == null) {
            return new ResponseEntity<>(HttpStatus.NOT_FOUND);
        }
        Map<String, Object> body = resourceUrls(tileset, request, resources);
        body.put("name", vtpkMetadata(tileset).getName());
        body.put("fontStacks", resources.fontStacks());
        body.put("spriteNames", resources.spriteNames());
        body.put("sourceLayers", resources.sourceLayers());
        body.put("spec", EsriVectorTilePackage.SPEC_URL);
        return ResponseEntity.ok(body);
    }

    /**
     * 包内 MapLibre Style v8，已把相对资源地址改写为绝对地址。
     */
    @GetMapping(value = "/{tileset}/style.json", produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    @Operation(tags = Swagger3Config.VTPK_TAG, summary = "获取 VTPK 内置 MapLibre 样式", description = "sprite / glyphs / sources 全部指向本服务的开放接口。" + VTPK_ONLY_DESCRIPTION)
    public ResponseEntity<Map<String, Object>> style(@PathVariable @Parameter(description = VTPK_TILESET_PARAM) String tileset,
                                                    HttpServletRequest request) {
        ResponseEntity<Map<String, Object>> reject = rejectNonVtpk(tileset);
        if (reject != null) {
            return reject;
        }
        VectorTileOfTpk model = vtpkModel(tileset);
        VtpkResources resources = vtpkResources(tileset);
        if (model == null || resources == null || resources.style() == null) {
            return new ResponseEntity<>(HttpStatus.NOT_FOUND);
        }
        return ResponseEntity.ok(buildVtpkStyle(tileset, model, resources, request));
    }

    /** 包内字体栈列表。 */
    @GetMapping(value = "/{tileset}/fonts", produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    @Operation(tags = Swagger3Config.VTPK_TAG, summary = "列出 VTPK 包内字体栈", description = "返回包内 resources/fonts 下的字体栈名。" + VTPK_ONLY_DESCRIPTION)
    public ResponseEntity<List<String>> fonts(@PathVariable @Parameter(description = VTPK_TILESET_PARAM) String tileset) {
        ResponseEntity<List<String>> reject = rejectNonVtpk(tileset);
        if (reject != null) {
            return reject;
        }
        VtpkResources resources = vtpkResources(tileset);
        return resources == null ? new ResponseEntity<>(HttpStatus.NOT_FOUND)
                : ResponseEntity.ok(resources.fontStacks());
    }

    /** 字形 PBF，字形名含空格时按 URL 编码传入即可。 */
    @GetMapping(value = "/{tileset}/fonts/{fontstack}/{range}.pbf", produces = "application/x-protobuf")
    @ResponseBody
    @Operation(tags = Swagger3Config.VTPK_TAG, summary = "获取 VTPK 字形 PBF", description = "对应包内 resources/fonts/{fontstack}/{range}.pbf。" + VTPK_ONLY_DESCRIPTION)
    public ResponseEntity<ByteArrayResource> font(@PathVariable @Parameter(description = VTPK_TILESET_PARAM) String tileset,
                                                  @PathVariable @Parameter(description = "字体栈名，例如 Arial Bold") String fontstack,
                                                  @PathVariable @Parameter(description = "字形区间，例如 0-255") String range) {
        ResponseEntity<ByteArrayResource> reject = rejectNonVtpk(tileset);
        if (reject != null) {
            return reject;
        }
        VtpkResources resources = vtpkResources(tileset);
        byte[] data = resources == null ? null : resources.font(fontstack, range);
        return packageBytes(data, MediaType.APPLICATION_PROTOBUF);
    }

    /** 雪碧图索引 JSON。 */
    @GetMapping(value = "/{tileset}/sprites/{name}.json", produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    @Operation(tags = Swagger3Config.VTPK_TAG, summary = "获取 VTPK 雪碧图索引", description = "支持 sprite 与 sprite@2x。" + VTPK_ONLY_DESCRIPTION)
    public ResponseEntity<String> spriteJson(@PathVariable @Parameter(description = VTPK_TILESET_PARAM) String tileset,
                                            @PathVariable @Parameter(description = "雪碧图名称，例如 sprite@2x") String name) {
        ResponseEntity<String> reject = rejectNonVtpk(tileset);
        if (reject != null) {
            return reject;
        }
        VtpkResources resources = vtpkResources(tileset);
        byte[] data = resources == null ? null : resources.sprite(name, "json");
        return data == null ? new ResponseEntity<>(HttpStatus.NOT_FOUND)
                : ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(new String(data, StandardCharsets.UTF_8));
    }

    /** 雪碧图 PNG。 */
    @GetMapping(value = "/{tileset}/sprites/{name}.png", produces = MediaType.IMAGE_PNG_VALUE)
    @ResponseBody
    @Operation(tags = Swagger3Config.VTPK_TAG, summary = "获取 VTPK 雪碧图 PNG", description = "支持 sprite 与 sprite@2x。" + VTPK_ONLY_DESCRIPTION)
    public ResponseEntity<ByteArrayResource> spritePng(@PathVariable @Parameter(description = VTPK_TILESET_PARAM) String tileset,
                                                        @PathVariable @Parameter(description = "雪碧图名称，例如 sprite@2x") String name) {
        ResponseEntity<ByteArrayResource> reject = rejectNonVtpk(tileset);
        if (reject != null) {
            return reject;
        }
        VtpkResources resources = vtpkResources(tileset);
        byte[] data = resources == null ? null : resources.sprite(name, "png");
        return packageBytes(data, MediaType.IMAGE_PNG);
    }

    /** Esri 服务根信息（root.json）。 */
    @GetMapping(value = "/{tileset}/root.json", produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    @Operation(tags = Swagger3Config.VTPK_TAG, summary = "获取 VTPK 服务根 root.json", description = VTPK_ONLY_DESCRIPTION)
    public ResponseEntity<String> rootJson(@PathVariable @Parameter(description = VTPK_TILESET_PARAM) String tileset) {
        ResponseEntity<String> reject = rejectNonVtpk(tileset);
        if (reject != null) {
            return reject;
        }
        VtpkResources resources = vtpkResources(tileset);
        byte[] data = resources == null ? null : resources.serviceRoot();
        return textOr404(data);
    }

    /** 资源清单 resources/info/root.json。 */
    @GetMapping(value = "/{tileset}/info/root.json", produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    @Operation(tags = Swagger3Config.VTPK_TAG, summary = "获取 VTPK 的 resources/info/root.json", description = VTPK_ONLY_DESCRIPTION)
    public ResponseEntity<String> infoJson(@PathVariable @Parameter(description = VTPK_TILESET_PARAM) String tileset) {
        ResponseEntity<String> reject = rejectNonVtpk(tileset);
        if (reject != null) {
            return reject;
        }
        VtpkResources resources = vtpkResources(tileset);
        return textOr404(resources == null ? null : resources.read(EsriVectorTilePackage.INFO_ROOT));
    }

    /** 瓦片存在性索引 tilemap/root.json。 */
    @GetMapping(value = "/{tileset}/tilemap/root.json", produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    @Operation(tags = Swagger3Config.VTPK_TAG, summary = "获取 VTPK 的 tilemap/root.json", description = VTPK_ONLY_DESCRIPTION)
    public ResponseEntity<String> tileMapJson(@PathVariable @Parameter(description = VTPK_TILESET_PARAM) String tileset) {
        ResponseEntity<String> reject = rejectNonVtpk(tileset);
        if (reject != null) {
            return reject;
        }
        VtpkResources resources = vtpkResources(tileset);
        return textOr404(resources == null ? null : resources.read(EsriVectorTilePackage.TILEMAP_ROOT));
    }

    /** 包内缩略图。 */
    @GetMapping(value = "/{tileset}/thumbnail.png", produces = MediaType.IMAGE_PNG_VALUE)
    @ResponseBody
    @Operation(tags = Swagger3Config.VTPK_TAG, summary = "获取 VTPK 缩略图", description = VTPK_ONLY_DESCRIPTION)
    public ResponseEntity<ByteArrayResource> thumbnail(@PathVariable @Parameter(description = VTPK_TILESET_PARAM) String tileset) {
        ResponseEntity<ByteArrayResource> reject = rejectNonVtpk(tileset);
        if (reject != null) {
            return reject;
        }
        VtpkResources resources = vtpkResources(tileset);
        byte[] data = resources == null ? null : resources.read(EsriVectorTilePackage.THUMBNAIL);
        return packageBytes(data, MediaType.IMAGE_PNG);
    }

    // ------------------------------------------------------------ 瓦片数据

    /**
     * 加载图片瓦片数据
     *
     * @param tileset 瓦片数据库名称
     * @param z       地图缩放层级
     * @param x       地图的x 轴瓦片坐标
     * @param y       地图的y 轴瓦片坐标
     * @return jpg 格式的瓦片数据
     */
    @GetMapping(value = "/{tileset}/{z}/{x}/{y}.{ext:jpg|jpeg|JPG|JPEG}", produces = MediaType.IMAGE_JPEG_VALUE)
    @ResponseBody
    @Operation(summary = "获取JPG 格式瓦片数据", description = "获取JPG格式瓦片数据。")
    public ResponseEntity<ByteArrayResource> loadJpegTile(@PathVariable @Parameter(description = "待查询的瓦片数据源或文件夹名字，例如：Chengdu.mbtiles") String tileset,
                                                          @PathVariable @Parameter(description = "待查询的底图瓦片层级zoom_level") int z,
                                                          @PathVariable @Parameter(description = "待查询的底图瓦片坐标x") int x,
                                                          @PathVariable @Parameter(description = "待查询的底图瓦片坐标y") int y) {
        if (SystemUtils.checkTilesetName(tileset)) {
            return new ResponseEntity<>(HttpStatus.BAD_REQUEST);
        }

        Optional<byte[]> OptionalResource = getByteArrayResourceResponseEntity(tileset, z, x, y, MediaType.IMAGE_JPEG);
        if (OptionalResource.isPresent()) {
            byte[] bytes = OptionalResource.get();
            return wrapResponse(bytes, detectImageMediaType(bytes, MediaType.IMAGE_JPEG));
        }
        return new ResponseEntity<>(HttpStatus.NOT_FOUND);
    }

    /**
     * 加载图片瓦片数据
     *
     * @param tileset 瓦片数据库名称
     * @param z       地图缩放层级
     * @param x       地图的x 轴瓦片坐标
     * @param y       地图的y 轴瓦片坐标
     * @return webp 格式的瓦片数据
     */
    @GetMapping(value = "/{tileset}/{z}/{x}/{y}.webp", produces = AppConfig.IMAGE_WEBP_VALUE)
    @ResponseBody
    @Operation(summary = "获取WEBP 格式瓦片数据", description = "获取WEBP格式瓦片数据。")
    public ResponseEntity<ByteArrayResource> loadWebpTile(@PathVariable @Parameter(description = "待查询的瓦片数据源或文件夹名字，例如：Chengdu.mbtiles") String tileset,
                                                          @PathVariable @Parameter(description = "待查询的底图瓦片层级zoom_level") int z,
                                                          @PathVariable @Parameter(description = "待查询的底图瓦片坐标x") int x,
                                                          @PathVariable @Parameter(description = "待查询的底图瓦片坐标y") int y) {
        if (SystemUtils.checkTilesetName(tileset)) {
            return new ResponseEntity<>(HttpStatus.BAD_REQUEST);
        }

        if (tileset.endsWith(AppConfig.FILE_EXTENSION_NAME_MBTILES)) {
            Optional<byte[]> OptionalResource = getByteArrayResourceResponseEntity(tileset, z, x, y, AppConfig.IMAGE_WEBP);
            if (OptionalResource.isPresent()) {
                byte[] bytes = OptionalResource.get();
                return wrapResponse(bytes, AppConfig.IMAGE_WEBP);
            }
        }
        return new ResponseEntity<>(HttpStatus.NOT_FOUND);
    }


    /**
     * 加载图片瓦片数据
     *
     * @param tileset 瓦片数据库名称
     * @param z       地图缩放层级
     * @param x       地图的x 轴瓦片坐标
     * @param y       地图的y 轴瓦片坐标
     * @return png 格式的瓦片数据
     */
    @GetMapping(value = "/{tileset}/{z}/{x}/{y}.{ext:png|png8|png24|png32|PNG|PNG8|PNG24|PNG32}", produces = MediaType.IMAGE_PNG_VALUE)
    @ResponseBody
    @Operation(summary = "获取PNG 格式瓦片数据", description = "获取PNG格式瓦片数据。")
    public ResponseEntity<ByteArrayResource> loadPngTile(@PathVariable @Parameter(description = "待查询的瓦片数据源或文件夹名字，例如：Chengdu.mbtiles") String tileset,
                                                         @PathVariable @Parameter(description = "待查询的底图瓦片层级zoom_level") int z,
                                                         @PathVariable @Parameter(description = "待查询的底图瓦片坐标x") int x,
                                                         @PathVariable @Parameter(description = "待查询的底图瓦片坐标y") int y) {
        if (SystemUtils.checkTilesetName(tileset)) {
            return new ResponseEntity<>(HttpStatus.BAD_REQUEST);
        }

        Optional<byte[]> OptionalResource = getByteArrayResourceResponseEntity(tileset, z, x, y, MediaType.IMAGE_PNG);
        if (OptionalResource.isPresent()) {
            byte[] bytes = OptionalResource.get();
            return wrapResponse(bytes, detectImageMediaType(bytes, MediaType.IMAGE_PNG));
        }
        return new ResponseEntity<>(HttpStatus.NOT_FOUND);
    }


    /**
     * 加载pbf 格式的瓦片数据
     *
     * @param tileset 瓦片数据库名称
     * @param z       地图缩放层级
     * @param x       地图的x 轴瓦片坐标
     * @param y       地图的y 轴瓦片坐标
     * @return pbf 格式的瓦片数据
     */
    @GetMapping(value = "/{tileset}/{z}/{x}/{y}.{ext:pbf|mvt}", produces = "application/x-protobuf")
    @ResponseBody
    @Operation(summary = "获取PBF/MVT 格式瓦片数据", description = "获取PBF或MVT格式瓦片数据。")
    public ResponseEntity<ByteArrayResource> loadPbfTile(@PathVariable @Parameter(description = "待查询的瓦片数据源或文件夹名字，例如：Chengdu.mbtiles") String tileset,
                                                         @PathVariable @Parameter(description = "待查询的底图瓦片层级zoom_level") int z,
                                                         @PathVariable @Parameter(description = "待查询的底图瓦片坐标x") int x,
                                                         @PathVariable @Parameter(description = "待查询的底图瓦片坐标y") int y) {
        if (SystemUtils.checkTilesetName(tileset)) {
            return new ResponseEntity<>(HttpStatus.BAD_REQUEST);
        }

        // mbtiles 里的 MVT 通常已是 gzip 压缩的，直接透传压缩字节并声明 Content-Encoding，
        // 避免「先解压再让 Tomcat 二次 gzip」带来的 CPU 开销与传输膨胀。
        Optional<byte[]> pbfBytes = getRawPbfOfMvtBytes(tileset, z, x, y);
        if (pbfBytes.isPresent()) {
            byte[] bytes = pbfBytes.get();
            AbstractTile tileModel = mapServerDataCenter.getTilesFileModel(tileset);
            boolean compressed = tileModel != null && tileModel.isGzip();
            return wrapResponse(bytes, MediaType.APPLICATION_PROTOBUF, compressed ? "gzip" : null);
        }

        Optional<byte[]> fallback = getPbfOfMvtBytes(tileset, z, x, y);
        return fallback.isPresent()
                ? wrapResponse(fallback.get(), MediaType.APPLICATION_PROTOBUF)
                : new ResponseEntity<>(HttpStatus.NOT_FOUND);
    }

    /** 读取 mbtiles 中未经解压的原始 tile_data，供 pbf 瓦片直出。 */
    private Optional<byte[]> getRawPbfOfMvtBytes(String tileset, int z, int x, int y) {
        if (!tileset.endsWith(AppConfig.FILE_EXTENSION_NAME_MBTILES)) {
            return Optional.empty();
        }
        Optional<JdbcTemplate> jdbcTemplateOpt = mapServerDataCenter.getDataSource(tileset);
        if (jdbcTemplateOpt.isEmpty()) {
            return Optional.empty();
        }
        String sql = "SELECT tile_data FROM tiles WHERE zoom_level = " + z + " AND tile_column = " + x + " AND tile_row = " + y;
        try {
            byte[] value = jdbcTemplateOpt.get().queryForObject(sql, (rs, rowNum) -> rs.getBytes(1));
            return value == null ? Optional.empty() : Optional.of(value);
        } catch (EmptyResultDataAccessException e) {
            return Optional.empty();
        }
    }


    /**
     * 解析mapbox vector pbf原始数据,以JSON格式展示解析结果。
     *
     * @param tileset 瓦片数据库名称
     * @param z       地图缩放层级
     * @param x       地图的x 轴瓦片坐标
     * @param y       地图的y 轴瓦片坐标
     * @return pbf 解码后的json格式数据
     */
    @GetMapping(value = "/{tileset}/{z}/{x}/{y}/pbf", produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    @Operation(summary = "获取MVT vector pbf原始数据", description = "解析MVT vector pbf原始数据，以可读的json格式进行展示。瓦片文件名称和坐标地址须正确。目前只支持本服务器上mvt vector规范下的PBF瓦片数据解析。")
    public ResponseEntity<Map<String, Object>> decodePbf(HttpServletRequest req, @PathVariable @Parameter(description = "待查询的瓦片数据源或文件夹名字，例如：Chengdu.mbtiles") String tileset,
                                                         @PathVariable @Parameter(description = "待查询的底图瓦片层级zoom_level") int z,
                                                         @PathVariable @Parameter(description = "待查询的底图瓦片坐标x") int x,
                                                         @PathVariable @Parameter(description = "待查询的底图瓦片坐标y") int y) {
        OsmPbfTileOfReadable tileOfReadable = new OsmPbfTileOfReadable(req, z, x, y);
        if (SystemUtils.checkTilesetName(tileset)) {
            return new ResponseEntity<>(HttpStatus.BAD_REQUEST);
        }

        Optional<byte[]> optionalBytes = getPbfOfMvtBytes(tileset, z, x, y);
        if (optionalBytes.isPresent()) {
            byte[] bytes = optionalBytes.get();
            tileOfReadable.setTileLength(bytes.length);
            Optional<JtsMvt> jtsMvt = VectorTileUtils.decodeJtsMvt(new ByteArrayInputStream(bytes));
            if (jtsMvt.isPresent()) {
                tileOfReadable.wrapStatistics(jtsMvt.get());
                Map<String, Object> ok = ResponseMapUtil.ok(tileOfReadable);
                return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(ok);
            }
        }
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(ResponseMapUtil.notFound());
    }

    private Optional<byte[]> getPbfOfMvtBytes(String tileset, int z, int x, int y) {
        if (tileset.endsWith(AppConfig.FILE_EXTENSION_NAME_MBTILES)) {
            return getBytesFromSqlite(tileset, z, x, y, null);
        }

        // vtpk 的瓦片也是 MVT/PBF，按打包格式从 zip 中读取，使列表页展示的 URI 能路由到 vtpk 数据源。
        if (tileset.endsWith(AppConfig.FILE_EXTENSION_NAME_VTPK)) {
            return getBytesFromVtpk(tileset, z, x, y);
        }

        if (!tileset.contains(".")) {
            Optional<File> safeFileOpt = FileUtils.getInstance(appConfig).getSafeFileOfPbfFile(tileset, String.valueOf(z), String.valueOf(x), String.valueOf(y));
            if (safeFileOpt.isPresent()) {
                File file = safeFileOpt.get();
                if (file.exists()) {
                    try {
                        AbstractTile tileModel = mapServerDataCenter.getTilesMap().get(tileset);
                        byte[] value = FileCopyUtils.copyToByteArray(file);
                        if (tileModel.isGzip()) {
                            return Optional.of(IOUtils.unGzip(value));
                        }
                        return Optional.of(value);
                    } catch (IOException e) {
                        logger.error("Load pbf file failed!");
                    }
                }
            }
        }
        return Optional.empty();
    }

    private Optional<byte[]> getBytesFromVtpk(String tileset, int z, int x, int y) {
        AbstractTile tileModel = mapServerDataCenter.getTilesMap().get(tileset);
        int row = TilePackageCoordinates.toPackageRow(z, y);
        if (tileModel instanceof VectorTileOfTpk vtpk && row >= 0) {
            byte[] tileData = vtpk.getTile(z, x, row);
            return (tileData == null || tileData.length == 0) ? Optional.empty() : Optional.of(tileData);
        }
        return Optional.empty();
    }

    /**
     * 释放万片资源
     *
     * @param tileset 待释放的瓦片资源
     * @return 释放结果
     */
    @DeleteMapping(value = "/{tileset}", produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    @Operation(summary = "释放mbtiles 文件", description = "释放mbtiles文件。")
    public ResponseEntity<Object> release(@PathVariable @Parameter(description = "待释放的瓦片数据源或文件夹名字，例如：admin.mbtiles。") String tileset) {
        mapServerDataCenter.releaseDataSource(tileset);
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body("Success");
    }


    /**
     * 获取指定底图数据的元数据
     *
     * @param tileset 底图数据文件名称
     * @return 元数据
     */
    @GetMapping(value = "/{tileset}/metadata", produces = MediaType.APPLICATION_JSON_VALUE)
    @ResponseBody
    @Operation(summary = "获取底图数据的元数据", description = "获取底图数据的元数据。")
    public ResponseEntity<Map<String, Object>> metadata(@PathVariable @Parameter(description = "待查询的瓦片数据源或文件夹名字，例如：admin.mbtiles。") String tileset) {
        if (SystemUtils.checkTilesetName(tileset)) {
            return new ResponseEntity<>(HttpStatus.BAD_REQUEST);
        }

        if (tileset.endsWith(AppConfig.FILE_EXTENSION_NAME_MBTILES)) {
            Optional<JdbcTemplate> jdbcTemplateOpt = mapServerDataCenter.getDataSource(tileset);
            if (jdbcTemplateOpt.isPresent()) {
                JdbcTemplate jdbcTemplate = jdbcTemplateOpt.get();
                try {
                    List<Map<String, Object>> maps = jdbcTemplate.queryForList("SELECT * FROM metadata");
                    return ResponseEntity.ok().body(ResponseMapUtil.ok(wrapMap(maps)));
                } catch (EmptyResultDataAccessException e) {
                    return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(ResponseMapUtil.notFound());
                }
            }
        }

        Optional<File> safeFileOfMetadataFile = FileUtils.getInstance(appConfig).getSafeFileOfMetadataFile(tileset);
        if (safeFileOfMetadataFile.isPresent()) {
            File file = safeFileOfMetadataFile.get();
            if (file.exists()) {
                try {
                    String s = Files.readString(file.toPath());
                    return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(ResponseMapUtil.ok(s));
                } catch (IOException e) {
                    return new ResponseEntity<>(HttpStatus.NOT_FOUND);
                }
            }
        }
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(ResponseMapUtil.notFound());
    }

    private Map<String, Object> wrapMap(List<Map<String, Object>> maps) {
        Map<String, Object> result = new HashMap<>();
        for (Map<String, Object> map : maps) {
            result.put(String.valueOf(map.get("name")), map.get("value"));
        }
        return result;
    }


    /**
     * 将多个mbtiles文件合并成一个mbtiles文件。
     * 部分文件不存在则跳过，所有不存在或者目标文件已存在则合并失败。
     *
     * @return 任务任务ID和进度。
     */
    @PostMapping(value = "/merge")
    @ResponseBody
    @Operation(summary = "合并多个Mbtiles文件", description = "将多个mbtiles文件合并成一个mbtiles文件。约束：仅处理 .mbtiles 文件，其它格式不参与合并。")
    @Parameter(name = "mergeInfo", description = "合并对象模型，多个文件用英文分号分割")
    @ApiResponse(responseCode = "200", description = "成功响应", content = @Content(mediaType = "application/json", schema = @Schema(implementation = Map.class)))
    public ResponseEntity<Map<String, Object>> merge(@RequestBody MbtilesOfMerge mergeInfo) {
        List<String> sourceNamePaths = new ArrayList<>();
        String basePath = appConfig.getDataPath() + File.separator + "tilesets" + File.separator;

        String[] split = mergeInfo.getSourceNames().split(";");
        for (String fileName : split) {
            if (new File(basePath + fileName).exists() || fileName.toLowerCase(Locale.getDefault()).endsWith(AppConfig.FILE_EXTENSION_NAME_MBTILES)) {
                sourceNamePaths.add(basePath + fileName);
            }
        }
        if (sourceNamePaths.isEmpty()) {
            Map<String, Object> ok = ResponseMapUtil.nok(ResponseMapUtil.STATUS_NOT_FOUND, "至少得存在一个合法的mbtiles文件，且文件已存在！");
            return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(ok);
        }

        if (new File(basePath + mergeInfo.getTargetName()).exists()) {
            Map<String, Object> ok = ResponseMapUtil.nok(ResponseMapUtil.STATUS_RESOURCE_ALREADY_EXISTS, "目标资源已存在！");
            return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(ok);
        }
        String taskId = asyncService.computeTaskId(sourceNamePaths);
        Optional<MbtilesOfMergeProgress> taskOpt = asyncService.getTask(taskId);
        if (taskOpt.isPresent()) {
            Map<String, Object> ok = ResponseMapUtil.ok(taskOpt.get());
            return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(ok);
        } else {
            asyncService.submit(taskId, sourceNamePaths, basePath + mergeInfo.getTargetName());
            Map<String, Object> ok = ResponseMapUtil.ok(new MbtilesOfMergeProgress(taskId, 0));
            return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(ok);
        }
    }

    public static byte[] generateImage(MediaType mediaType, String text) throws IOException {
        if (mediaType == null) {
            return new byte[0];
        }

        if (!mediaType.equals(AppConfig.IMAGE_WEBP) && !mediaType.equals(MediaType.IMAGE_GIF) && !mediaType.equals(MediaType.IMAGE_PNG) && !mediaType.equals(MediaType.IMAGE_JPEG)) {
            logger.error("不支持的图片格式: {}", mediaType);
            return new byte[0];
        }

        int width = 256;
        int height = 256;
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);

        Graphics2D g2d = image.createGraphics();

        g2d.setColor(Color.GRAY);
        g2d.fillRect(0, 0, width, height);

        g2d.setColor(Color.BLACK);

        Font font = new Font("Arial", Font.BOLD, 13);
        g2d.setFont(font);
        int textWidth = g2d.getFontMetrics().stringWidth(text);
        int textHeight = g2d.getFontMetrics().getHeight();
        int x = (width - textWidth) / 2;
        int y = (height / 2) - (textHeight / 2);
        g2d.drawString(text, x, y);

        Font subtitleFont = new Font("Arial", Font.PLAIN, 10);
        g2d.setFont(subtitleFont);

        String subtitle = "https://github.com/qmjy/Chilo";
        int subtitleWidth = g2d.getFontMetrics().stringWidth(subtitle);
        int subtitleX = (width - subtitleWidth) / 2;
        int subtitleY = y + textHeight;

        g2d.drawString(subtitle, subtitleX, subtitleY);

        g2d.dispose();

        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ImageIO.write(image, mediaType.getSubtype(), bos);

        return bos.toByteArray();
    }

    private ResponseEntity<ByteArrayResource> wrapResponse(byte[] data, @Nullable MediaType mediaType) {
        return wrapResponse(data, mediaType, null);
    }

    private ResponseEntity<ByteArrayResource> wrapResponse(byte[] data, @Nullable MediaType mediaType,
                                                           @Nullable String contentEncoding) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(mediaType);
        if (contentEncoding != null) {
            headers.set(HttpHeaders.CONTENT_ENCODING, contentEncoding);
        }
        ByteArrayResource resource = new ByteArrayResource(data);
        return ResponseEntity.ok().headers(headers).contentLength(data.length).body(resource);
    }

    /**
     * MIXED 缓存里同一包会混用 JPEG（有影像）与 PNG（透明空瓦片），URL 扩展名只能有一个。
     * 按瓦片自身的魔数决定 Content-Type，避免把 PNG 当 image/jpeg 返回导致浏览器无法解码。
     */
    private static MediaType detectImageMediaType(byte[] data, MediaType fallback) {
        if (data == null || data.length < 4) {
            return fallback;
        }
        if ((data[0] & 0xFF) == 0x89 && data[1] == 'P' && data[2] == 'N' && data[3] == 'G') {
            return MediaType.IMAGE_PNG;
        }
        if (data.length >= 3 && (data[0] & 0xFF) == 0xFF && (data[1] & 0xFF) == 0xD8 && (data[2] & 0xFF) == 0xFF) {
            return MediaType.IMAGE_JPEG;
        }
        if (data.length >= 12 && data[0] == 'R' && data[1] == 'I' && data[2] == 'F' && data[3] == 'F'
                && data[8] == 'W' && data[9] == 'E' && data[10] == 'B' && data[11] == 'P') {
            return AppConfig.IMAGE_WEBP;
        }
        return fallback;
    }

    private Optional<byte[]> getByteArrayResourceResponseEntity(String tileset, int zoom, int column, int row, MediaType defaultMediaType) {
        String extension = tileset.substring(tileset.lastIndexOf('.') + 1).toLowerCase(Locale.getDefault());
        return switch (extension) {
            case "mbtiles" -> getBytesFromSqlite(tileset, zoom, column, row, defaultMediaType);
            case "tpk", "tpkx", "vtpk" -> getBytesFromTpk(tileset, zoom, column, row, defaultMediaType);
            default -> Optional.empty();
        };
    }

    private Optional<byte[]> getBytesFromTpk(String tileset, int zoom, int column, int row, MediaType defaultMediaType) {
        AbstractTile tileModel = mapServerDataCenter.getTilesMap().get(tileset);
        // URL 的 y 是 TMS 行号，Esri bundle 的 R<row> 是 top-left 原点（XYZ），必须翻转。
        int packageRow = TilePackageCoordinates.toPackageRow(zoom, row);
        if (tileModel instanceof RasterTileOfTpk tilesFileModel && packageRow >= 0) {
            // 按 Esri tile-package-spec 从 compact cache bundle 直接读取，无需 arcgis 运行库。
            byte[] tileData = tilesFileModel.getTile(zoom, column, packageRow);
            if (tileData == null || tileData.length == 0) {
                return Optional.empty();
            }
            // 服务边界的兼容处理：官方 Usa.tpkx 等包的低层级 PNG 缺 4 字节签名头。
            String format = tilesFileModel.getTileJSON() == null ? null : tilesFileModel.getTileJSON().getFormat();
            return Optional.of(TilePackageFormats.normalizeImage(tileData, format));
        }
        return Optional.empty();
    }

    private Optional<byte[]> getBytesFromSqlite(String tileset, int z, int x, int y, MediaType defaultMediaType) {
        AbstractTile tilesFileModel = mapServerDataCenter.getTilesMap().get(tileset);
        if (tilesFileModel == null) {
            return Optional.empty();
        }

        Optional<JdbcTemplate> jdbcTemplateOpt = mapServerDataCenter.getDataSource(tileset);
        if (jdbcTemplateOpt.isPresent()) {
            JdbcTemplate jdbcTemplate = jdbcTemplateOpt.get();
            String sql = "SELECT tile_data FROM tiles WHERE zoom_level = " + z + " AND tile_column = " + x + " AND tile_row = " + y;
            try {
                byte[] value = jdbcTemplate.queryForObject(sql, (rs, rowNum) -> rs.getBytes(1));
                return value == null ? getDefaultTile(z, x, y, defaultMediaType) : Optional.of(tilesFileModel.isGzip() ? IOUtils.unGzip(value) : value);
            } catch (EmptyResultDataAccessException e) {
                return getDefaultTile(z, x, y, defaultMediaType);
            }
        }
        return Optional.empty();
    }

    private Optional<byte[]> getDefaultTile(int z, int x, int y, MediaType defaultMediaType) {
        if (appConfig.isEnableDefaultTile() && defaultMediaType != null) {
            try {
                String text = z + "/" + x + "/" + y + "." + defaultMediaType.getSubtype() + " not found!";
                byte[] bytes = generateImage(defaultMediaType, text);
                if (bytes.length != 0) {
                    return Optional.of(bytes);
                }
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        }
        return Optional.empty();
    }

    // ------------------------------------------------------------ VTPK 包内资源内部实现

    /** 仅 .vtpk 结尾的瓦片集名称可用包内资源接口（忽略大小写）。 */
    private static boolean isVtpk(String tileset) {
        return tileset != null && tileset.toLowerCase(Locale.ROOT).endsWith(AppConfig.FILE_EXTENSION_NAME_VTPK);
    }

    /**
     * 按文件名拦截只支持 vtpk 的接口：非 .vtpk 返回 400 与明确的约束提示。
     *
     * @return {@code null} 表示放行，否则直接把该响应返回给调用方
     */
    @SuppressWarnings("unchecked")
    private static <T> ResponseEntity<T> rejectNonVtpk(String tileset) {
        if (isVtpk(tileset)) {
            return null;
        }
        Map<String, Object> body = ResponseMapUtil.nok(ResponseMapUtil.STATUS_PARAM_CONFIG_ERROR_API,
                "该接口仅支持 .vtpk 结尾的 Esri 矢量瓦片包，当前文件名：" + tileset
                        + "；.mbtiles / .tpk / .tpkx / 松散 pbf 目录没有包内资源，请改用 /api/tilesets/{tileset}/tiles.json 等通用接口。");
        return ResponseEntity.badRequest().contentType(MediaType.APPLICATION_JSON).body((T) body);
    }

    private VectorTileOfTpk vtpkModel(String tileset) {
        if (SystemUtils.checkTilesetName(tileset)) {
            return null;
        }
        AbstractTile tile = mapServerDataCenter.getTilesMap().get(tileset);
        if (!(tile instanceof VectorTileOfTpk vtpk)) {
            return null;
        }
        TilePackageReader reader = vtpk.getReader();
        return reader == null || reader.isClosed() ? null : vtpk;
    }

    private VtpkResources vtpkResources(String tileset) {
        VectorTileOfTpk vtpk = vtpkModel(tileset);
        return vtpk == null ? null : new VtpkResources(vtpk.getReader());
    }

    private TilePackageMetadata vtpkMetadata(String tileset) {
        return vtpkModel(tileset).getReader().metadata();
    }

    private static String encoded(String tileset) {
        return UriUtils.encodePathSegment(tileset, StandardCharsets.UTF_8);
    }

    private String packageUrl(String tileset, HttpServletRequest request) {
        return getBasePath(request) + "/api/tilesets/" + encoded(tileset);
    }

    /** 生成全部开放接口地址；{@code resources} 为 {@code null} 时不生成需要扫描包内条目的字段。 */
    private Map<String, Object> resourceUrls(String tileset, HttpServletRequest request, VtpkResources resources) {
        String pkg = packageUrl(tileset, request);
        String base = getBasePath(request);
        Map<String, Object> urls = new LinkedHashMap<>();
        urls.put("tileset", tileset);
        urls.put("resources", pkg + "/resources");
        urls.put("tilejson", pkg + "/tilejson");
        urls.put("style", pkg + "/style.json");
        urls.put("glyphs", pkg + "/fonts/{fontstack}/{range}.pbf");
        urls.put("sprite", pkg + "/sprites/sprite");
        urls.put("fonts", pkg + "/fonts");
        urls.put("root", pkg + "/root.json");
        urls.put("info", pkg + "/info/root.json");
        urls.put("tilemap", pkg + "/tilemap/root.json");
        urls.put("thumbnail", pkg + "/thumbnail.png");
        TilePackageMetadata meta = vtpkMetadataQuiet(tileset);
        urls.put("tiles", base + "/api/tilesets/" + encoded(tileset) + "/{z}/{x}/{y}."
                + (meta == null ? "pbf" : meta.getTileFormat()));
        if (resources != null) {
            Map<String, Object> spriteUrls = new LinkedHashMap<>();
            for (String name : resources.spriteNames()) {
                spriteUrls.put(name, Map.of("json", pkg + "/sprites/" + name + ".json",
                        "png", pkg + "/sprites/" + name + ".png"));
            }
            urls.put("sprites", spriteUrls);
        }
        return urls;
    }

    private TilePackageMetadata vtpkMetadataQuiet(String tileset) {
        VectorTileOfTpk vtpk = vtpkModel(tileset);
        return vtpk == null ? null : vtpk.getReader().metadata();
    }

    private Map<String, Object> buildVtpkTileJson(String tileset, VectorTileOfTpk model, HttpServletRequest request) {
        TilePackageMetadata metadata = model.getReader().metadata();
        VtpkResources resources = new VtpkResources(model.getReader());
        String pkg = packageUrl(tileset, request);
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("tilejson", "3.0.0");
        json.put("name", metadata.getName());
        json.put("format", metadata.getTileFormat());
        json.put("scheme", "tms");
        json.put("minzoom", metadata.getMinZoom());
        json.put("maxzoom", metadata.getMaxZoom());
        json.put("tileSize", metadata.getTileRows());
        if (metadata.getWgs84Bounds() != null) {
            json.put("bounds", metadata.getWgs84Bounds());
        }
        float[] center = model.getReader().suggestedCenter();
        if (center != null) {
            json.put("center", center);
        }
        String attribution = resources.attribution();
        if (attribution != null) {
            json.put("attribution", attribution);
        }
        json.put("tiles", List.of(getBasePath(request) + "/api/tilesets/" + encoded(tileset)
                + "/{z}/{x}/{y}." + metadata.getTileFormat()));
        json.put("sprite", pkg + "/sprites/sprite");
        json.put("glyphs", pkg + "/fonts/{fontstack}/{range}.pbf");
        json.put("style", pkg + "/style.json");
        json.put("resources", pkg + "/resources");
        json.put("fonts", resources.fontStacks());
        List<Map<String, Object>> vectorLayers = new ArrayList<>();
        for (String layer : resources.sourceLayers()) {
            vectorLayers.add(Map.of("id", layer, "fields", Map.of(), "description", ""));
        }
        json.put("vector_layers", vectorLayers);
        return json;
    }

    private Map<String, Object> buildVtpkStyle(String tileset, VectorTileOfTpk model, VtpkResources resources,
                                               HttpServletRequest request) {
        JsonNode node = resources.style();
        Map<String, Object> style = VtpkResources.mapper().convertValue(node, new TypeReference<LinkedHashMap<String, Object>>() {
        });
        style.put("version", 8);
        // 样式自带的相机参数会覆盖预览页的初始视图
        for (String key : List.of("center", "zoom", "bearing", "pitch", "terrain", "sky", "fog", "projection")) {
            style.remove(key);
        }
        String pkg = packageUrl(tileset, request);
        style.put("sprite", pkg + "/sprites/sprite");
        style.put("glyphs", pkg + "/fonts/{fontstack}/{range}.pbf");

        TilePackageMetadata metadata = model.getReader().metadata();
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("type", "vector");
        source.put("tiles", List.of(getBasePath(request) + "/api/tilesets/" + encoded(tileset)
                + "/{z}/{x}/{y}." + metadata.getTileFormat()));
        // 后端 /api/tilesets 收到 TMS y 后翻转成 Esri top-left 行号，故 scheme 必须是 tms
        source.put("scheme", "tms");
        source.put("minzoom", metadata.getMinZoom());
        source.put("maxzoom", metadata.getMaxZoom());
        source.put("tileSize", metadata.getTileRows());
        if (metadata.getWgs84Bounds() != null) {
            source.put("bounds", metadata.getWgs84Bounds());
        }
        String attribution = resources.attribution();
        if (attribution != null) {
            source.put("attribution", attribution);
        }
        Map<String, Object> sources = new LinkedHashMap<>();
        Object original = style.get("sources");
        if (original instanceof Map<?, ?> map && !map.isEmpty()) {
            for (Object key : map.keySet()) {
                sources.put(String.valueOf(key), source);
            }
        } else {
            sources.put("esri", source);
        }
        style.put("sources", sources);
        return style;
    }

    private ResponseEntity<ByteArrayResource> packageBytes(byte[] data, MediaType mediaType) {
        return data == null || data.length == 0 ? new ResponseEntity<>(HttpStatus.NOT_FOUND) : wrapResponse(data, mediaType);
    }

    private static ResponseEntity<String> textOr404(byte[] data) {
        return data == null ? new ResponseEntity<>(HttpStatus.NOT_FOUND)
                : ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(new String(data, StandardCharsets.UTF_8));
    }
}
