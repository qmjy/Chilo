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

package io.github.qmjy.mapserver.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * 高德实时路况瓦片代理配置，对应 {@code application.yml} 中的 {@code chilo.proxy.traffic} 节点。
 * <p>
 * 该代理只做「请求校验 → 转发到高德瓦片服务 → 原样返回 PNG」这一件事，
 * 不持久化、不二次渲染路况瓦片；配置中的所有超时与缓存时间均针对上游请求与客户端缓存。
 *
 * @author liushaofeng
 */
@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "chilo.proxy.traffic")
public class ProxyTrafficProperties {

    /**
     * 是否启用实时路况代理，关闭后接口统一返回 503。
     */
    private boolean enabled = true;

    /**
     * 代理服务自身的访问授权 Key，对应接口的 {@code key} 请求参数。
     * <p>
     * 留空（默认）表示不启用鉴权，适用于内网/本机私有化部署；
     * 一旦配置，所有请求必须携带完全一致的 Key。<b>该值不会转发给高德</b>，
     * 因为上游把 {@code key} 当作高德开放平台 Key 使用，传入非法值会被直接拒绝。
     */
    private String accessKey = "";

    /**
     * 高德实时路况栅格瓦片服务地址。
     */
    private String upstreamUrl = "https://tm.amap.com/trafficengine/mapabc/traffictile";

    /**
     * 支持的最小瓦片层级。高德路况瓦片实测有效层级为 6~18。
     */
    private int minZoom = 6;

    /**
     * 支持的最大瓦片层级。超过该层级上游返回 404。
     */
    private int maxZoom = 18;

    /**
     * 连接上游的超时时间。
     */
    private Duration connectTimeout = Duration.ofSeconds(3);

    /**
     * 读取上游瓦片的超时时间。
     */
    private Duration readTimeout = Duration.ofSeconds(5);

    /**
     * 客户端缓存时长（秒）。高德官方路况图层默认 180 秒刷新，此处默认 120 秒，
     * 既保证路况新鲜度，也避免同一瓦片被高频回源。
     */
    private long cacheSeconds = 120;

    /**
     * 是否用毫秒时间戳作为上游 {@code t} 参数以穿透中间链路缓存。
     * 关闭后使用官方示例中的固定值 {@code t=1}。
     */
    private boolean cacheBust = true;

    /**
     * 转发请求携带的 Referer，模拟高德 JS API 的浏览器请求。
     */
    private String referer = "https://www.amap.com/";

    /**
     * 转发请求携带的 User-Agent。
     */
    private String userAgent = "Mozilla/5.0 (compatible; Chilo-MapServer/1.0; +https://github.com/qmjy/Chilo)";
}
