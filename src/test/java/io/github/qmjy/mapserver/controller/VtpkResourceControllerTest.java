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

package io.github.qmjy.mapserver.controller;

import io.github.qmjy.mapserver.MapServerDataCenter;
import io.github.qmjy.mapserver.tilepkg.TilePackageTestSupport;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipFile;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * VTPK 包内资源开放接口的集成测试：用真实 vtpk 包，逐字节比对字体 / 雪碧图，
 * 并验证样式与 TileJSON 已经改写成可直接给 MapLibre / OpenLayers 使用的绝对地址。
 *
 * <p>接口已统一合入 {@link MapServerTilesetsRestController}（/api/tilesets），
 * 只支持 vtpk 的接口按文件名拦截，非 .vtpk 文件名返回 400 提示。</p>
 */
public class VtpkResourceControllerTest {

    private static final String NAME = "ChineseLabel_WGS_20241206.vtpk";

    private MapServerDataCenter center;
    private MapServerTilesetsRestController controller;

    @BeforeEach
    void setUp() {
        TilePackageTestSupport.assumeFile(NAME);
        center = new MapServerDataCenter();
        center.indexArcgisTpk(TilePackageTestSupport.file(NAME).getParentFile());
        controller = new MapServerTilesetsRestController(null, null, center);
    }

    @AfterEach
    void tearDown() {
        if (center != null) {
            center.getTilesMap().values().forEach(model -> model.releaseResource());
        }
    }

    @Test
    void resourceCatalogExposesAllOpenEndpoints() {
        ResponseEntity<Map<String, Object>> response = controller.resources(NAME, request());
        assertEquals(HttpStatus.OK, response.getStatusCode());
        Map<String, Object> body = response.getBody();
        assertNotNull(body);

        String base = "http://localhost:10101/api/tilesets/" + NAME + "/";
        assertEquals(base + "resources", body.get("resources"));
        assertEquals(base + "tilejson", body.get("tilejson"));
        assertEquals(base + "style.json", body.get("style"));
        assertEquals(base + "fonts/{fontstack}/{range}.pbf", body.get("glyphs"));
        assertEquals(base + "sprites/sprite", body.get("sprite"));
        assertTrue(String.valueOf(body.get("tiles"))
                .contains("http://localhost:10101/api/tilesets/" + NAME + "/{z}/{x}/{y}.pbf"));

        @SuppressWarnings("unchecked")
        List<String> fonts = (List<String>) body.get("fontStacks");
        @SuppressWarnings("unchecked")
        List<String> sprites = (List<String>) body.get("spriteNames");
        @SuppressWarnings("unchecked")
        List<String> layers = (List<String>) body.get("sourceLayers");
        assertTrue(fonts.contains("Arial Bold"), "字体栈必须来自包内 resources/fonts");
        assertTrue(sprites.contains("sprite") && sprites.contains("sprite@2x"));
        assertFalse(layers.isEmpty(), "source-layer 来自包内原生样式");
        assertTrue(String.valueOf(body.get("spec")).contains("Esri/tile-package-spec"));
    }

    @Test
    void tileJsonPointsAtPackageResourcesAndLocalTiles() {
        ResponseEntity<Object> response = controller.getTilesJson(NAME, request());
        assertEquals(HttpStatus.OK, response.getStatusCode());
        @SuppressWarnings("unchecked")
        Map<String, Object> json = (Map<String, Object>) response.getBody();
        assertNotNull(json);

        assertEquals("3.0.0", json.get("tilejson"));
        assertEquals("tms", json.get("scheme"));
        assertEquals("pbf", json.get("format"));
        assertTrue(((Number) json.get("maxzoom")).intValue() >= ((Number) json.get("minzoom")).intValue());
        assertNotNull(json.get("bounds"));
        float[] center = (float[]) json.get("center");
        assertNotNull(center);
        assertEquals(3, center.length);
        // ChineseLabel 在 bounds 中心的 z18+ 没有瓦片，默认视图必须回退到有数据的层级，
        // 否则预览页请求若干 404 瓦片后是整屏空白。
        assertTrue((int) center[2] < 18, "center.zoom 必须指向有瓦片的层级");

        @SuppressWarnings("unchecked")
        List<String> tiles = (List<String>) json.get("tiles");
        assertEquals(1, tiles.size());
        assertEquals("http://localhost:10101/api/tilesets/" + NAME + "/{z}/{x}/{y}.pbf", tiles.getFirst());
        assertEquals("http://localhost:10101/api/tilesets/" + NAME + "/fonts/{fontstack}/{range}.pbf", json.get("glyphs"));
        assertEquals("http://localhost:10101/api/tilesets/" + NAME + "/sprites/sprite", json.get("sprite"));
        assertEquals("http://localhost:10101/api/tilesets/" + NAME + "/style.json", json.get("style"));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> layers = (List<Map<String, Object>>) json.get("vector_layers");
        assertFalse(layers.isEmpty());
        assertTrue(layers.stream().anyMatch(layer -> String.valueOf(layer.get("id")).contains("label")));
    }

    @Test
    void styleIsRewrittenToAbsoluteOpenEndpoints() {
        ResponseEntity<Map<String, Object>> response = controller.style(NAME, request());
        assertEquals(HttpStatus.OK, response.getStatusCode());
        Map<String, Object> style = response.getBody();
        assertNotNull(style);

        assertEquals(8, style.get("version"));
        assertEquals("http://localhost:10101/api/tilesets/" + NAME + "/sprites/sprite", style.get("sprite"));
        assertEquals("http://localhost:10101/api/tilesets/" + NAME + "/fonts/{fontstack}/{range}.pbf", style.get("glyphs"));
        assertFalse(style.containsKey("center"));
        assertFalse(style.containsKey("zoom"));

        @SuppressWarnings("unchecked")
        Map<String, Object> sources = (Map<String, Object>) style.get("sources");
        assertNotNull(sources);
        assertFalse(sources.isEmpty());
        @SuppressWarnings("unchecked")
        Map<String, Object> source = (Map<String, Object>) sources.values().iterator().next();
        assertEquals("vector", source.get("type"));
        assertEquals("tms", source.get("scheme"));
        @SuppressWarnings("unchecked")
        List<String> tiles = (List<String>) source.get("tiles");
        assertEquals("http://localhost:10101/api/tilesets/" + NAME + "/{z}/{x}/{y}.pbf", tiles.getFirst());

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> layers = (List<Map<String, Object>>) style.get("layers");
        assertFalse(layers.isEmpty(), "原生样式的图层必须保留，否则 vtpk 渲染为空图");
    }

    @Test
    void glyphAndSpriteBytesMatchPackageEntries() throws IOException {
        ResponseEntity<ByteArrayResource> font = controller.font(NAME, "Arial Bold", "0-255");
        assertEquals(HttpStatus.OK, font.getStatusCode());
        assertNotNull(font.getBody());
        assertArrayEquals(packageEntry("p12/resources/fonts/Arial Bold/0-255.pbf"),
                font.getBody().getByteArray());

        ResponseEntity<String> spriteJson = controller.spriteJson(NAME, "sprite");
        assertEquals(HttpStatus.OK, spriteJson.getStatusCode());
        assertEquals(new String(packageEntry("p12/resources/sprites/sprite.json"), StandardCharsets.UTF_8),
                spriteJson.getBody());

        ResponseEntity<ByteArrayResource> spritePng = controller.spritePng(NAME, "sprite@2x");
        assertEquals(HttpStatus.OK, spritePng.getStatusCode());
        assertNotNull(spritePng.getBody());
        assertArrayEquals(packageEntry("p12/resources/sprites/sprite@2x.png"), spritePng.getBody().getByteArray());
    }

    @Test
    void rawEsriDocumentsAndThumbnailAreServed() {
        assertTrue(String.valueOf(controller.rootJson(NAME).getBody()).contains("tileInfo"));
        assertTrue(String.valueOf(controller.infoJson(NAME).getBody()).contains("resourceInfo"));
        assertTrue(String.valueOf(controller.tileMapJson(NAME).getBody()).contains("index"));
        ResponseEntity<ByteArrayResource> thumbnail = controller.thumbnail(NAME);
        assertEquals(HttpStatus.OK, thumbnail.getStatusCode());
        assertNotNull(thumbnail.getBody());
        assertTrue(thumbnail.getBody().contentLength() > 0);
    }

    @Test
    void packageListAndFontListAreOpen() {
        ResponseEntity<Map<String, Object>> packages = controller.listVtpkPackages(request());
        assertEquals(HttpStatus.OK, packages.getStatusCode());
        @SuppressWarnings("unchecked")
        Map<String, Object> data = (Map<String, Object>) packages.getBody().get("data");
        assertTrue(data.containsKey(NAME));
        assertTrue(data.keySet().stream().allMatch(key -> key.endsWith(".vtpk")));

        ResponseEntity<List<String>> fonts = controller.fonts(NAME);
        assertEquals(HttpStatus.OK, fonts.getStatusCode());
        assertNotNull(fonts.getBody());
        assertTrue(fonts.getBody().contains("PMingLiU Regular"));
    }

    @Test
    void unknownPackagesAndMissingResourcesReturn404() {
        assertEquals(HttpStatus.NOT_FOUND, controller.resources("nope.vtpk", request()).getStatusCode());
        assertEquals(HttpStatus.NOT_FOUND, controller.style("nope.vtpk", request()).getStatusCode());
        assertEquals(HttpStatus.NOT_FOUND, controller.font(NAME, "No Such Font", "0-255").getStatusCode());
        assertEquals(HttpStatus.NOT_FOUND, controller.spritePng(NAME, "missing").getStatusCode());
        assertEquals(HttpStatus.OK, controller.getTilesJson("nope.vtpk", request()).getStatusCode());
    }

    /** 合并到 /api/tilesets 后，包内资源接口按文件名拦截并给出约束提示。 */
    @Test
    void nonVtpkTilesetsAreRejectedWithHint() {
        String other = "HKBASEMAP3857.tpk";
        for (String name : List.of(other, "China.mbtiles", "松散目录")) {
            ResponseEntity<Map<String, Object>> resources = controller.resources(name, request());
            assertEquals(HttpStatus.BAD_REQUEST, resources.getStatusCode());
            assertTrue(String.valueOf(resources.getBody()).contains(".vtpk"));

            assertEquals(HttpStatus.BAD_REQUEST, controller.style(name, request()).getStatusCode());
            assertEquals(HttpStatus.BAD_REQUEST, controller.fonts(name).getStatusCode());
            assertEquals(HttpStatus.BAD_REQUEST, controller.font(name, "Arial Bold", "0-255").getStatusCode());
            assertEquals(HttpStatus.BAD_REQUEST, controller.spriteJson(name, "sprite").getStatusCode());
            assertEquals(HttpStatus.BAD_REQUEST, controller.spritePng(name, "sprite").getStatusCode());
            assertEquals(HttpStatus.BAD_REQUEST, controller.rootJson(name).getStatusCode());
            assertEquals(HttpStatus.BAD_REQUEST, controller.infoJson(name).getStatusCode());
            assertEquals(HttpStatus.BAD_REQUEST, controller.tileMapJson(name).getStatusCode());
            assertEquals(HttpStatus.BAD_REQUEST, controller.thumbnail(name).getStatusCode());
        }
    }

    /** getBasePath 只用到这四个方法，用动态代理避免为测试引入 spring-test 依赖。 */
    private static HttpServletRequest request() {
        return (HttpServletRequest) Proxy.newProxyInstance(
                VtpkResourceControllerTest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getScheme" -> "http";
                    case "getServerName" -> "localhost";
                    case "getServerPort" -> 10101;
                    case "getContextPath" -> "";
                    case "toString" -> "HttpServletRequest(localhost:10101)";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> defaultValue(method.getReturnType());
                });
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive()) {
            return null;
        }
        if (type == boolean.class) {
            return false;
        }
        if (type == char.class) {
            return '\0';
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == double.class) {
            return 0d;
        }
        if (type == float.class) {
            return 0f;
        }
        return 0;
    }

    private static byte[] packageEntry(String name) throws IOException {
        try (ZipFile zip = new ZipFile(TilePackageTestSupport.file(NAME))) {
            return zip.getInputStream(zip.getEntry(name)).readAllBytes();
        }
    }
}
