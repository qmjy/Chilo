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

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 实时路况瓦片代理的纯逻辑单元测试，不依赖 Spring 容器，也不访问高德服务。
 *
 * @author liushaofeng
 */
class MapServerProxyControllerTest {

    private static final String BASE_URL = "https://tm.amap.com/trafficengine/mapabc/traffictile";

    @Test
    void authorizationIsDisabledWhenAccessKeyIsBlank() {
        assertTrue(MapServerProxyController.isAuthorized(null, ""));
        assertTrue(MapServerProxyController.isAuthorized(null, null));
        assertTrue(MapServerProxyController.isAuthorized("anything", "  "));
    }

    @Test
    void authorizationRequiresExactKeyWhenConfigured() {
        assertTrue(MapServerProxyController.isAuthorized("chilo-secret", "chilo-secret"));
        assertFalse(MapServerProxyController.isAuthorized("wrong", "chilo-secret"));
        assertFalse(MapServerProxyController.isAuthorized(null, "chilo-secret"));
        assertFalse(MapServerProxyController.isAuthorized("chilo-secret-extra", "chilo-secret"));
    }

    @Test
    void tileCoordinatesMustStayInsideTheZoomGrid() {
        assertTrue(MapServerProxyController.isValidTile(3232, 1681, 12, 6, 18));
        assertTrue(MapServerProxyController.isValidTile(0, 0, 6, 6, 18));
        assertTrue(MapServerProxyController.isValidTile((1 << 18) - 1, (1 << 18) - 1, 18, 6, 18));

        assertFalse(MapServerProxyController.isValidTile(-1, 1681, 12, 6, 18));
        assertFalse(MapServerProxyController.isValidTile(3232, -1, 12, 6, 18));
        assertFalse(MapServerProxyController.isValidTile(1 << 12, 0, 12, 6, 18));
        assertFalse(MapServerProxyController.isValidTile(0, 1 << 12, 12, 6, 18));
        assertFalse(MapServerProxyController.isValidTile(0, 0, 5, 6, 18));
        assertFalse(MapServerProxyController.isValidTile(0, 0, 19, 6, 18));
        assertFalse(MapServerProxyController.isValidTile(0, 0, 31, 6, 31));
    }

    @Test
    void upstreamUrlOnlyContainsWhitelistedParameters() {
        URI uri = MapServerProxyController.buildUpstreamUri(BASE_URL, 3232, 1681, 12, 1L);
        String url = uri.toString();

        assertEquals("https", uri.getScheme());
        assertEquals("tm.amap.com", uri.getHost());
        assertEquals("/trafficengine/mapabc/traffictile", uri.getPath());
        assertTrue(url.contains("v=1.0"), url);
        assertTrue(url.contains("t=1"), url);
        assertTrue(url.contains("x=3232"), url);
        assertTrue(url.contains("y=1681"), url);
        assertTrue(url.contains("z=12"), url);
        assertFalse(url.contains("key"), url);
        assertFalse(url.contains(";t"), "旧实现中的 '&;t=1' 必须被修复");
        assertFalse(url.contains("zoom="), "本代理统一使用标准层级 z");
    }

    @Test
    void upstreamUrlSupportsTimestampCacheBusting() {
        URI uri = MapServerProxyController.buildUpstreamUri(BASE_URL, 1, 2, 10, 1764720000000L);
        assertTrue(uri.toString().contains("t=1764720000000"), uri.toString());
    }

    @Test
    void onlyPngPayloadsAreAccepted() {
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x01};
        assertTrue(MapServerProxyController.isPng(png));
        assertFalse(MapServerProxyController.isPng("<!DOCTYPE HTML>".getBytes(StandardCharsets.UTF_8)));
        assertFalse(MapServerProxyController.isPng(new byte[]{(byte) 0x89, 'P'}));
        assertFalse(MapServerProxyController.isPng(new byte[0]));
        assertFalse(MapServerProxyController.isPng(null));
    }
}
