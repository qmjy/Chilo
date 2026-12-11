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

import io.github.qmjy.mapserver.config.ProxyTrafficProperties;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 三方在线地图服务代理。
 * <p>
 * 目前提供高德实时路况栅格瓦片（{@code AMap.TileLayer.Traffic} 使用的数据源）的转发能力，
 * 用于给离线瓦片地图叠加实时交通态势图层。详细接口说明见 {@code docs/proxy-traffic-tile.md}。
 *
 * @author liushaofeng
 */
@RestController
@RequestMapping("/api/proxy")
@Tag(name = "代理服务管理", description = "三方在线地图服务接口代理能力")
public class MapServerProxyController {
    private static final Logger logger = LoggerFactory.getLogger(MapServerProxyController.class);

    /**
     * 高德 JS API「函数加载栅格图」示例中给出的路况瓦片地址。
     *
     * @see <a href="https://developer.amap.com/demo/Javascript-api/example/thirdlayer/functile">函数加载栅格图</a>
     */
    private static final String DEFAULT_UPSTREAM_URL = "https://tm.amap.com/trafficengine/mapabc/traffictile";

    private static final String UPSTREAM_VERSION = "1.0";
    private static final long UPSTREAM_FIXED_T = 1L;
    private static final int MAX_SUPPORTED_ZOOM = 30;
    private static final byte[] PNG_MAGIC = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};

    private final ProxyTrafficProperties properties;
    private final RestTemplate restTemplate;
    private final String upstreamUrl;

    public MapServerProxyController(RestTemplateBuilder restTemplateBuilder, ProxyTrafficProperties properties) {
        this.properties = properties;
        this.upstreamUrl = (properties.getUpstreamUrl() == null || properties.getUpstreamUrl().isBlank())
                ? DEFAULT_UPSTREAM_URL : properties.getUpstreamUrl();
        // 复用同一个 RestTemplate，避免每次瓦片请求都新建连接池。
        this.restTemplate = restTemplateBuilder
                .connectTimeout(properties.getConnectTimeout())
                .readTimeout(properties.getReadTimeout())
                .build();
        if (properties.getMinZoom() > properties.getMaxZoom()) {
            logger.warn("Invalid traffic tile zoom range: [{}, {}], all tile requests will be rejected",
                    properties.getMinZoom(), properties.getMaxZoom());
        }
    }

    /**
     * 高德实时路况瓦片代理。
     * <p>
     * 请求经鉴权与瓦片坐标校验后，以白名单参数转发到高德路况瓦片服务，
     * 校验返回体为 PNG 后原样输出，并附带短时缓存头。瓦片为 256×256 的
     * RGBA PNG，透明区域表示该范围没有路况数据，可直接作为栅格图层叠加在底图上。
     * <p>
     * 上游地址形如 {@code https://tm.amap.com/trafficengine/mapabc/traffictile?v=1.0&t=1&x=...&y=...&z=...}，
     * 其中 {@code z} 为标准 Web 墨卡托瓦片层级；高德 JS API 示例使用的
     * {@code zoom=17-z} 是同一服务的反向层级写法，二者等价。实测有效层级 6~18，
     * 超出范围或坐标越界时上游返回 404。
     * <p>
     * 注意：请求参数 {@code key} 是本代理的访问授权 Key，只在本地校验，
     * 绝不转发给高德；上游把 {@code key} 识别为高德开放平台 Key，
     * 传入非法值会直接被拒绝（400/404）。
     *
     * @param key         代理服务访问授权 Key，配置 {@code chilo.proxy.traffic.access-key} 后必填
     * @param x           待查询的瓦片列号，取值范围 {@code [0, 2^z)}
     * @param y           待查询的瓦片行号，取值范围 {@code [0, 2^z)}
     * @param z           待查询的瓦片层级（zoom_level），默认支持 6~18
     * @return 路况态势 PNG 瓦片，或对应的错误状态码
     */
    @GetMapping(value = "/traffictile", produces = MediaType.IMAGE_PNG_VALUE)
    @ResponseBody
    @Operation(summary = "高德实时路况瓦片",
            description = "代理高德 AMap.TileLayer.Traffic 实时路况栅格瓦片，返回 256×256 透明 PNG。"
                    + "瓦片采用 GCJ-02 坐标系，叠加到 WGS84/CGCS2000 底图前需做纠偏。")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "PNG 路况瓦片",
                    content = @Content(mediaType = MediaType.IMAGE_PNG_VALUE,
                            schema = @Schema(type = "string", format = "binary"))),
            @ApiResponse(responseCode = "400", description = "瓦片层级或 x/y 坐标越界", content = @Content),
            @ApiResponse(responseCode = "401", description = "代理授权 Key 缺失或不正确", content = @Content),
            @ApiResponse(responseCode = "404", description = "上游无该瓦片数据（层级或坐标超出上游范围）", content = @Content),
            @ApiResponse(responseCode = "502", description = "上游返回非 PNG 内容或请求失败", content = @Content),
            @ApiResponse(responseCode = "503", description = "实时路况代理已被关闭", content = @Content),
            @ApiResponse(responseCode = "504", description = "请求上游超时", content = @Content)
    })
    public ResponseEntity<ByteArrayResource> proxyTrafficTile(
            @Parameter(description = "代理服务器授权Key，配置 chilo.proxy.traffic.access-key 后必填；未配置时可省略")
            @RequestParam(value = "key", required = false) String key,
            @Parameter(description = "待查询的底图瓦片坐标x，取值范围 [0, 2^z)", example = "3232")
            @RequestParam(value = "x") int x,
            @Parameter(description = "待查询的底图瓦片坐标y，取值范围 [0, 2^z)", example = "1681")
            @RequestParam(value = "y") int y,
            @Parameter(description = "待查询的底图瓦片层级zoom_level，默认 6~18", example = "12")
            @RequestParam(value = "z") int z) {

        if (!properties.isEnabled()) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        }
        if (!isAuthorized(key, properties.getAccessKey())) {
            logger.warn("Rejected traffic tile request: invalid proxy access key, tile={}/{}/{}", z, x, y);
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        if (!isValidTile(x, y, z, properties.getMinZoom(), properties.getMaxZoom())) {
            logger.debug("Rejected invalid traffic tile coordinate: tile={}/{}/{}", z, x, y);
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).build();
        }

        long t = properties.isCacheBust() ? System.currentTimeMillis() : UPSTREAM_FIXED_T;
        URI uri = buildUpstreamUri(upstreamUrl, x, y, z, t);
        HttpHeaders requestHeaders = new HttpHeaders();
        requestHeaders.setAccept(List.of(MediaType.IMAGE_PNG, MediaType.ALL));
        if (properties.getReferer() != null && !properties.getReferer().isBlank()) {
            requestHeaders.set(HttpHeaders.REFERER, properties.getReferer());
        }
        if (properties.getUserAgent() != null && !properties.getUserAgent().isBlank()) {
            requestHeaders.set(HttpHeaders.USER_AGENT, properties.getUserAgent());
        }

        ResponseEntity<byte[]> upstream;
        try {
            upstream = restTemplate.exchange(uri, HttpMethod.GET, new HttpEntity<>(requestHeaders), byte[].class);
        } catch (HttpStatusCodeException e) {
            logger.warn("Amap traffic tile upstream error, tile={}/{}/{}, status={}", z, x, y, e.getStatusCode());
            return ResponseEntity.status(e.getStatusCode().value() == 404
                    ? HttpStatus.NOT_FOUND : HttpStatus.BAD_GATEWAY).build();
        } catch (ResourceAccessException e) {
            logger.warn("Amap traffic tile upstream timeout or connection failure, tile={}/{}/{}: {}",
                    z, x, y, e.getMessage());
            return ResponseEntity.status(HttpStatus.GATEWAY_TIMEOUT).build();
        } catch (RestClientException e) {
            logger.error("Failed to proxy Amap traffic tile {}/{}/{}: {}", z, x, y, e.getMessage());
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY).build();
        }

        if (!upstream.getStatusCode().is2xxSuccessful()) {
            return ResponseEntity.status(upstream.getStatusCode().value() == 404
                    ? HttpStatus.NOT_FOUND : HttpStatus.BAD_GATEWAY).build();
        }
        byte[] body = upstream.getBody();
        if (body == null || body.length == 0) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
        MediaType contentType = upstream.getHeaders().getContentType();
        if (!isPng(body) || (contentType != null && !MediaType.IMAGE_PNG.isCompatibleWith(contentType))) {
            // 上游把 4xx/5xx 的 HTML 错误页伪装成 200 时，绝不能把它当 PNG 返回给客户端。
            logger.warn("Amap traffic tile returned non-PNG content, tile={}/{}/{}, contentType={}, length={}",
                    z, x, y, contentType, body.length);
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY).build();
        }

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.IMAGE_PNG);
        headers.setContentLength(body.length);
        headers.setCacheControl(CacheControl.maxAge(properties.getCacheSeconds(), TimeUnit.SECONDS)
                .cachePublic().mustRevalidate());
        headers.set("X-Content-Type-Options", "nosniff");
        // 上游不同节点会返回略有差异的实时快照，内容哈希几乎不会重复，
        // 因此不生成 ETag，改由短时 max-age + must-revalidate 控制新鲜度。
        return ResponseEntity.ok().headers(headers).body(new ByteArrayResource(body));
    }

    /**
     * 校验代理访问授权 Key。使用常量时间比较，避免通过响应时间枚举 Key。
     *
     * @param key       请求携带的 Key，可为 {@code null}
     * @param accessKey 配置的 Key，为空表示未启用鉴权
     * @return 是否允许访问
     */
    static boolean isAuthorized(String key, String accessKey) {
        if (accessKey == null || accessKey.isBlank()) {
            return true;
        }
        if (key == null) {
            return false;
        }
        return MessageDigest.isEqual(key.getBytes(StandardCharsets.UTF_8),
                accessKey.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 校验瓦片层级与 x/y 是否落在 {@code 2^z} 的合法网格内。
     *
     * @param x       瓦片列号
     * @param y       瓦片行号
     * @param z       瓦片层级
     * @param minZoom 允许的最小层级
     * @param maxZoom 允许的最大层级
     * @return 是否为合法瓦片坐标
     */
    static boolean isValidTile(int x, int y, int z, int minZoom, int maxZoom) {
        if (z < minZoom || z > maxZoom || z < 0 || z > MAX_SUPPORTED_ZOOM) {
            return false;
        }
        long gridSize = 1L << z;
        return x >= 0 && y >= 0 && x < gridSize && y < gridSize;
    }

    /**
     * 以白名单参数构造上游 URL：只发送 {@code v/t/x/y/z}，不转发任何客户端参数。
     *
     * @param baseUrl 上游服务地址
     * @param x       瓦片列号
     * @param y       瓦片行号
     * @param z       瓦片层级
     * @param t       路况时间戳参数，固定值 1 或毫秒时间戳
     * @return 上游请求 URL
     */
    static URI buildUpstreamUri(String baseUrl, int x, int y, int z, long t) {
        return UriComponentsBuilder.fromUriString(baseUrl)
                .queryParam("v", UPSTREAM_VERSION)
                .queryParam("t", t)
                .queryParam("x", x)
                .queryParam("y", y)
                .queryParam("z", z)
                .build()
                .encode()
                .toUri();
    }

    /**
     * 通过 PNG 文件头判断响应体是否为 PNG 图片。
     *
     * @param data 响应体
     * @return 是否为 PNG
     */
    static boolean isPng(byte[] data) {
        if (data == null || data.length < PNG_MAGIC.length) {
            return false;
        }
        for (int i = 0; i < PNG_MAGIC.length; i++) {
            if (data[i] != PNG_MAGIC[i]) {
                return false;
            }
        }
        return true;
    }

}
