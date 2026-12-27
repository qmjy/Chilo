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

package io.github.qmjy.mapserver.service;

import io.github.qmjy.mapserver.MapServerDataCenter;
import io.github.qmjy.mapserver.config.AppConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 字体库命名规范与上传流程测试（不依赖 Spring 容器与外部网络）。
 */
public class FontLibraryServiceTest {

    @Test
    public void rangeFileNameMustFollow256CodePointRule() {
        assertTrue(FontLibraryService.isValidRangeFileName("0-255.pbf"));
        assertTrue(FontLibraryService.isValidRangeFileName("256-511.pbf"));
        assertTrue(FontLibraryService.isValidRangeFileName("65280-65535.pbf"));
        assertFalse(FontLibraryService.isValidRangeFileName("1-256.pbf"));
        assertFalse(FontLibraryService.isValidRangeFileName("0-256.pbf"));
        assertFalse(FontLibraryService.isValidRangeFileName("65536-65791.pbf"));
        assertFalse(FontLibraryService.isValidRangeFileName("0-255.PBF"));
        assertFalse(FontLibraryService.isValidRangeFileName("glyphs.pbf"));
        assertFalse(FontLibraryService.isValidRangeFileName("../0-255.pbf"));
        assertFalse(FontLibraryService.isValidRangeFileName(null));
    }

    @Test
    public void fontNameMustBePlainDirectoryName() {
        assertTrue(FontLibraryService.isValidFontName("Open Sans Regular"));
        assertTrue(FontLibraryService.isValidFontName("Noto Sans CJK SC Regular"));
        assertTrue(FontLibraryService.isValidFontName("思源黑体 Regular"));
        assertFalse(FontLibraryService.isValidFontName("../etc"));
        assertFalse(FontLibraryService.isValidFontName("fonts/Open Sans"));
        assertFalse(FontLibraryService.isValidFontName("fonts\\Open Sans"));
        assertFalse(FontLibraryService.isValidFontName(".hidden"));
        assertFalse(FontLibraryService.isValidFontName("CON"));
        assertFalse(FontLibraryService.isValidFontName("com1"));
        assertFalse(FontLibraryService.isValidFontName("trailing dot."));
        assertFalse(FontLibraryService.isValidFontName("trailing space "));
        assertFalse(FontLibraryService.isValidFontName("name:regular"));
        assertFalse(FontLibraryService.isValidFontName("name\nregular"));
        assertFalse(FontLibraryService.isValidFontName(""));
        assertFalse(FontLibraryService.isValidFontName("A".repeat(101)));
    }

    @Test
    public void uploadZipRegistersFontImmediatelyAndSkipsDuplicates(@TempDir Path tempDir) throws Exception {
        FontLibraryService service = newService(tempDir);
        service.scanBuiltinFonts();

        byte[] zip = zipOf(
                "Test Font Regular/0-255.pbf", fakeGlyph(),
                "Test Font Regular/256-511.pbf", fakeGlyph(),
                "Test Font Regular/README.md", "license text"
        );
        Map<String, Object> first = service.upload(new StubMultipartFile("Test Font Regular.zip", zip), "", false);
        assertEquals(2L, ((Number) first.get("written")).longValue());
        assertEquals(1L, ((Number) first.get("ignored")).longValue());
        assertEquals(List.of("Test Font Regular"), first.get("fontNames"));
        assertTrue(Files.exists(tempDir.resolve("fonts/Test Font Regular/0-255.pbf")));
        assertFalse(Files.exists(tempDir.resolve("assets/fonts/Test Font Regular/0-255.pbf")));
        assertEquals(tempDir.resolve("fonts").toAbsolutePath().normalize().toString(), first.get("fontRoot"));

        Map<String, Object> second = service.upload(new StubMultipartFile("Test Font Regular.zip", zip), "", false);
        assertEquals(2L, ((Number) second.get("skipped")).longValue());
        assertEquals(0L, ((Number) second.get("written")).longValue());

        Map<String, Object> overwritten = service.upload(new StubMultipartFile("Test Font Regular.zip", zip), "", true);
        assertEquals(2L, ((Number) overwritten.get("overwritten")).longValue());

        Map<String, Object> catalog = service.catalog();
        assertTrue((Boolean) catalog.get("dataPathConfigured"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) catalog.get("items");
        Map<String, Object> uploaded = items.stream()
                .filter(item -> "Test Font Regular".equals(item.get("name")))
                .findFirst().orElseThrow();
        assertEquals("datapath", uploaded.get("source"));
        assertEquals(2, ((Number) uploaded.get("pbfCount")).intValue());
        assertEquals("/api/fonts/Test Font Regular/{range}.pbf", uploaded.get("glyphUrl"));
        assertEquals(2, ((Number) catalog.get("builtinCount")).intValue());

        Set<String> names = service.listFontNames();
        assertTrue(names.contains("Test Font Regular"));
        assertTrue(names.contains("Open Sans Regular"));
    }

    @Test
    public void singlePbfRequiresFontName(@TempDir Path tempDir) throws Exception {
        FontLibraryService service = newService(tempDir);
        assertThrows(FontLibraryService.FontUploadException.class,
                () -> service.upload(new StubMultipartFile("0-255.pbf", fakeGlyph()), "", false));

        Map<String, Object> result = service.upload(new StubMultipartFile("0-255.pbf", fakeGlyph()), "My CJK Font", false);
        assertEquals(List.of("My CJK Font"), result.get("fontNames"));
        assertTrue(Files.exists(tempDir.resolve("fonts/My CJK Font/0-255.pbf")));
    }

    @Test
    public void invalidUploadsAreRejected(@TempDir Path tempDir) throws Exception {
        FontLibraryService service = newService(tempDir);

        assertThrows(FontLibraryService.FontUploadException.class,
                () -> service.upload(new StubMultipartFile("font.ttf", fakeGlyph()), "Some Font", false));
        assertThrows(FontLibraryService.FontUploadException.class,
                () -> service.upload(new StubMultipartFile("0-260.pbf", fakeGlyph()), "Some Font", false));
        assertThrows(FontLibraryService.FontUploadException.class,
                () -> service.upload(new StubMultipartFile("bad.zip",
                        zipOf("Some Font/1-256.pbf", fakeGlyph())), "", false));
        assertThrows(FontLibraryService.FontUploadException.class,
                () -> service.upload(new StubMultipartFile("traversal.zip",
                        zipOf("../evil/0-255.pbf", fakeGlyph())), "", false));
        assertThrows(FontLibraryService.FontUploadException.class,
                () -> service.upload(new StubMultipartFile("empty.zip", zipOf("README.md", "no glyphs")), "", false));
        assertThrows(FontLibraryService.FontUploadException.class,
                () -> service.upload(new StubMultipartFile("0-255.pbf", fakeGlyph()), "../evil", false));

        assertFalse(Files.exists(tempDir.resolve("fonts/Some Font")));
        assertFalse(Files.exists(tempDir.resolve("fonts/evil")));
    }

    @Test
    public void legacyAssetsFontsAreIgnored(@TempDir Path tempDir) throws Exception {
        Path legacy = tempDir.resolve("assets/fonts/Legacy Font Regular");
        Files.createDirectories(legacy);
        Files.write(legacy.resolve("0-255.pbf"), fakeGlyph());

        FontLibraryService service = newService(tempDir);
        Map<String, Object> catalog = service.catalog();

        assertEquals(tempDir.resolve("fonts").toAbsolutePath().normalize().toString(), catalog.get("fontRoot"));
        assertEquals(0, ((Number) catalog.get("datapathCount")).intValue());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> items = (List<Map<String, Object>>) catalog.get("items");
        assertFalse(items.stream().anyMatch(item -> "Legacy Font Regular".equals(item.get("name"))));
        assertFalse(service.listFontNames().contains("Legacy Font Regular"));
    }

    private static FontLibraryService newService(Path dataPath) throws Exception {
        Constructor<AppConfig> constructor = AppConfig.class.getDeclaredConstructor();
        constructor.setAccessible(true);
        AppConfig config = constructor.newInstance();
        Field field = AppConfig.class.getDeclaredField("dataPath");
        field.setAccessible(true);
        field.set(config, dataPath.toString());
        return new FontLibraryService(config, new MapServerDataCenter());
    }

    private static byte[] fakeGlyph() {
        return "glyph-pbf-content-for-test".getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] zipOf(Object... nameAndContent) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(output)) {
            for (int i = 0; i < nameAndContent.length; i += 2) {
                zip.putNextEntry(new ZipEntry(String.valueOf(nameAndContent[i])));
                Object value = nameAndContent[i + 1];
                zip.write(value instanceof byte[] bytes ? bytes : String.valueOf(value).getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return output.toByteArray();
    }

    /** 不引入 spring-test 依赖的轻量 MultipartFile 实现。 */
    private static final class StubMultipartFile implements MultipartFile {
        private final String filename;
        private final byte[] content;

        private StubMultipartFile(String filename, byte[] content) {
            this.filename = filename;
            this.content = content;
        }

        @Override
        public String getName() {
            return "file";
        }

        @Override
        public String getOriginalFilename() {
            return filename;
        }

        @Override
        public String getContentType() {
            return "application/octet-stream";
        }

        @Override
        public boolean isEmpty() {
            return content.length == 0;
        }

        @Override
        public long getSize() {
            return content.length;
        }

        @Override
        public byte[] getBytes() {
            return content;
        }

        @Override
        public InputStream getInputStream() {
            return new ByteArrayInputStream(content);
        }

        @Override
        public Resource getResource() {
            return new ByteArrayResource(content);
        }

        @Override
        public void transferTo(File dest) throws IOException {
            Files.write(dest.toPath(), content);
        }
    }
}
