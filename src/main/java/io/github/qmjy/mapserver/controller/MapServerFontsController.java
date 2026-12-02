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

import io.github.qmjy.mapserver.MapServerDataCenter;
import io.github.qmjy.mapserver.config.AppConfig;
import io.github.qmjy.mapserver.model.FontsFileModel;
import io.github.qmjy.mapserver.service.FontLibraryService;
import io.github.qmjy.mapserver.util.ResponseMapUtil;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.apache.commons.io.IOUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.FileCopyUtils;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 支持的字体访问API。
 */
@RestController
@RequestMapping("/api/fonts")
@Tag(name = "Maplibre 字体服务管理", description = "Maplibre 离线服务接口能力")
public class MapServerFontsController {
    private final Logger logger = LoggerFactory.getLogger(MapServerFontsController.class);
    private final MapServerDataCenter mapServerDataCenter;
    private final FontLibraryService fontLibraryService;


    public MapServerFontsController(MapServerDataCenter dataCenter, FontLibraryService fontLibraryService) {
        this.mapServerDataCenter = dataCenter;
        this.fontLibraryService = fontLibraryService;
    }

    /**
     * 获取字体文件列表（发行包内置 + dataPath 字体库）
     *
     * @return 字体名称列表
     */
    @GetMapping(value = "", produces = "application/json")
    @ResponseBody
    @Operation(summary = "列出全部可用字体名称")
    public ResponseEntity<Object> listFonts() {
        Set<String> strings = fontLibraryService.listFontNames();
        return ResponseEntity.ok(strings);
    }

    /**
     * 字体库清单：来源、路径、字形文件数、体积、调用地址与上传限制。
     *
     * @return 字体库清单
     */
    @GetMapping(value = "/catalog", produces = "application/json")
    @ResponseBody
    @Operation(summary = "查询字体库清单（内置与数据目录）")
    public ResponseEntity<Map<String, Object>> catalog() {
        return ResponseEntity.ok(ResponseMapUtil.ok(fontLibraryService.catalog()));
    }

    /**
     * 上传字体库文件。
     *
     * <p>支持 .zip 字体包（内为 字体名/0-255.pbf 结构，或根级 range 文件）
     * 与单个 .pbf 字形文件（需指定字体名）。上传后无需重启即可被 glyph 接口使用。</p>
     *
     * @param file      字体文件
     * @param fontName  字体名称，可选；不填时由压缩包目录名或文件名推导
     * @param overwrite 是否覆盖已存在的同名 range 文件
     * @return 上传结果统计
     */
    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseBody
    @Operation(summary = "上传 .zip 字体包或 .pbf 字形文件")
    public ResponseEntity<Map<String, Object>> uploadFont(@RequestParam("file") MultipartFile file,
                                                         @RequestParam(value = "fontName", required = false) String fontName,
                                                         @RequestParam(value = "overwrite", defaultValue = "false") boolean overwrite) {
        try {
            Map<String, Object> result = fontLibraryService.upload(file, fontName, overwrite);
            logger.info("字体库上传成功: {}", result.get("fontNames"));
            return ResponseEntity.ok(ResponseMapUtil.ok(result));
        } catch (FontLibraryService.FontUploadException e) {
            logger.warn("字体库上传被拒绝: {}", e.getMessage());
            return ResponseEntity.badRequest().body(ResponseMapUtil.nok(ResponseMapUtil.STATUS_PARAM_CONFIG_ERROR_API, e.getMessage()));
        } catch (IOException e) {
            logger.error("字体库上传写入失败", e);
            return ResponseEntity.internalServerError().body(ResponseMapUtil.nok(ResponseMapUtil.STATUS_OTHERS, "写入字体目录失败: " + e.getMessage()));
        }
    }

    /**
     * 返回字体文件二进制流
     *
     * @param fontName 文件名
     * @param range    文件数据区间
     * @return 字体文件的pbf 数据
     */
    @GetMapping(value = "/{fontName}/{range}.pbf", produces = "application/x-protobuf")
    @ResponseBody
    public ResponseEntity<ByteArrayResource> loadPbfFont(@PathVariable String fontName, @PathVariable String range) {
        Optional<FontsFileModel> fontFolder = mapServerDataCenter.getFontFolder(fontName);
        if (fontFolder.isPresent()) {
            FontsFileModel fontsFileModel = fontFolder.get();
            Path basePath = Paths.get(fontsFileModel.getFolder().getPath()).toAbsolutePath().normalize();
            Path requestedPath = basePath.resolve(range + AppConfig.FILE_EXTENSION_NAME_PBF).normalize();
            try {
                if (!requestedPath.startsWith(basePath)) {
                    logger.warn("Attempted path traversal attack detected for font: {}, range: {}", fontName, range);
                    return new ResponseEntity<>(HttpStatus.BAD_REQUEST);
                }
                byte[] buffer = FileCopyUtils.copyToByteArray(requestedPath.toFile());
                HttpHeaders headers = new HttpHeaders();
                headers.setContentType(MediaType.APPLICATION_PROTOBUF);
                ByteArrayResource resource = new ByteArrayResource(buffer);
                return ResponseEntity.ok().headers(headers).contentLength(buffer.length).body(resource);
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        } else {
            String name = "/static/fonts/" + fontName + "/" + range + AppConfig.FILE_EXTENSION_NAME_PBF;
            InputStream inputStream = MapServerFontsController.class.getResourceAsStream(name);

            if (inputStream != null) {
                try {
                    byte[] buffer = inputStream.readAllBytes();
                    HttpHeaders headers = new HttpHeaders();
                    headers.setContentType(MediaType.APPLICATION_PROTOBUF);
                    ByteArrayResource resource = new ByteArrayResource(buffer);
                    return ResponseEntity.ok().headers(headers).contentLength(buffer.length).body(resource);
                } catch (IOException e) {
                    throw new RuntimeException(e);
                } finally {
                    IOUtils.closeQuietly(inputStream);
                }
            } else {
                logger.info("Can't find font of name: {}", fontName);
            }
        }
        return new ResponseEntity<>(HttpStatus.NOT_FOUND);
    }
}
