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
import io.github.qmjy.mapserver.model.AbstractTile;
import io.github.qmjy.mapserver.model.TilesViewModel;
import io.github.qmjy.mapserver.spec.mapbox.TileJSON;
import io.github.qmjy.mapserver.util.FileUtils;
import io.github.qmjy.mapserver.util.SystemUtils;
import jakarta.servlet.http.HttpServletRequest;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.Resource;
import org.springframework.core.io.UrlResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.util.FileCopyUtils;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * 系统主页
 * 提供页面访问预览等服务业务场景接口
 */
@Controller
public class MapServerWebController extends BaseController {
    private final Logger logger = LoggerFactory.getLogger(MapServerWebController.class);
    private final MapServerDataCenter mapServerDataCenter;
    private final AppConfig appConfig;

    public MapServerWebController(AppConfig appConfig, MapServerDataCenter mapServerDataCenter) {
        this.appConfig = appConfig;
        this.mapServerDataCenter = mapServerDataCenter;
    }


    /**
     * 系统首页
     *
     * @return 系统首页
     */
    @GetMapping("")
    public String index(Model model, HttpServletRequest request) {
        model.addAttribute("basePath", super.getBasePath(request));
        return "index";
    }

    @GetMapping("/sdk-performance.html")
    public String performance() {
        return "sdk-performance";
    }

    @GetMapping("/fonts.html")
    public String fonts() {
        return "fonts";
    }

    @GetMapping("/tools.html")
    public String tools(Model model, HttpServletRequest request) {
        model.addAttribute("basePath", super.getBasePath(request));
        File[] tilesets = mapServerDataCenter.getTilesMap().values().stream().map(item -> new File(item.getFilePath())).toArray(File[]::new);
        String selectTileset = "";
        if (tilesets.length > 0) {
            List<File> list = Arrays.stream(tilesets).filter(tileset -> tileset.getName().toLowerCase().contains("china")).toList();
            selectTileset = !list.isEmpty() ? list.getFirst().getName() : tilesets[0].getName();
            model.addAttribute("tilesetName", selectTileset);
        }
        TileJSON tileMetaData = mapServerDataCenter.getTileMetaData(selectTileset);
        model.addAttribute("metaData", tileMetaData);
        return "tools";
    }

    /**
     * 获取支持的瓦片数据库列表
     *
     * @return 瓦片数据库列表
     */
    @GetMapping("/tilesets.html")
    public String listTilesets() {
        return "tilesets";
    }

    @GetMapping("/tile-service.html")
    public String tileService() {
        return "tile-service";
    }

    /** tpk、tpkx 可能是栅格也可能是矢量，按 TileJSON.format 选择预览模板。 */
    private static boolean isRasterFormat(String format) {
        if (format == null || format.isBlank()) {
            return false;
        }
        return switch (format.toLowerCase(Locale.ROOT)) {
            case "jpg", "jpeg", "png", "webp", "tif", "tiff" -> true;
            default -> false;
        };
    }

    /**
     * 提供指定瓦片数据库的地图 Maplibre 预览页面
     *
     * @param tileset 待预览的地图瓦片数据库库名称，默认为 mbtiles 扩展名
     * @param request HttpServletRequest
     * @param model   前端页面数据模型
     * @return 地图预览页面
     */
    @GetMapping("/maplibre/{tileset}")
    public String maplibre(@PathVariable String tileset, HttpServletRequest request, Model model) {
        if (SystemUtils.checkTilesetName(tileset)) {
            return "error";
        }

        model.addAttribute("basePath", super.getBasePath(request));
        TileJSON tileMetaData = mapServerDataCenter.getTileMetaData(tileset);
        if (tileset.endsWith(AppConfig.FILE_EXTENSION_NAME_MBTILES)) {
            model.addAttribute("tilesetName", tileset);
            model.addAttribute("metaData", tileMetaData);

            return "pbf".equals(tileMetaData.getFormat()) ? "maplibre-vector" : "maplibre-raster";
        }

        if (tileset.endsWith(AppConfig.FILE_EXTENSION_NAME_VTPK)) {
            model.addAttribute("tilesetName", tileset);
            model.addAttribute("metaData", tileMetaData);
            return "maplibre-vector";
        }

        if (tileset.endsWith(AppConfig.FILE_EXTENSION_NAME_TPK)
                || tileset.endsWith(AppConfig.FILE_EXTENSION_NAME_TPKX)) {
            model.addAttribute("tilesetName", tileset);
            model.addAttribute("metaData", tileMetaData);

            return isRasterFormat(tileMetaData.getFormat()) ? "maplibre-raster" : "maplibre-vector";
        } else {
            Optional<File> safeFileOfMetadataFile = FileUtils.getInstance(appConfig).getSafeFileOfMetadataFile(tileset);
            if (safeFileOfMetadataFile.isPresent()) {
                try {
                    String metaData = FileCopyUtils.copyToString(new FileReader(safeFileOfMetadataFile.get()));
                    model.addAttribute("tilesetName", tileset);
                    model.addAttribute("metaData", metaData);
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
                // 松散 pbf 目录与打包格式共用同一个矢量预览模板，由页面按数据源类型自适应
                return "maplibre-vector";
            }
        }
        return "error";
    }


    /**
     * 提供指定瓦片数据库的地图Openlayers 预览页面
     *
     * @param tileset 待预览的地图瓦片数据库库名称，默认为mbtiles扩展名
     * @param request HttpServletRequest
     * @param model   前端页面数据模型
     * @return 地图预览页面
     */
    @GetMapping("/openlayers/{tileset}")
    public String openlayers(@PathVariable String tileset, HttpServletRequest request, Model model) {
        if (SystemUtils.checkTilesetName(tileset)) {
            return "error";
        }

        model.addAttribute("basePath", super.getBasePath(request));
        if (tileset.endsWith(AppConfig.FILE_EXTENSION_NAME_MBTILES)) {
            model.addAttribute("tilesetName", tileset);
            TileJSON tileMetaData = mapServerDataCenter.getTileMetaData(tileset);
            model.addAttribute("metaData", tileMetaData);

            return "pbf".equals(tileMetaData.getFormat()) ? "openlayers-vector" : "openlayers-raster";
        }

        if (tileset.endsWith(AppConfig.FILE_EXTENSION_NAME_VTPK)) {
            model.addAttribute("tilesetName", tileset);
            model.addAttribute("metaData", mapServerDataCenter.getTileMetaData(tileset));
            return "openlayers-vector";
        }

        if (tileset.endsWith(AppConfig.FILE_EXTENSION_NAME_TPK)
                || tileset.endsWith(AppConfig.FILE_EXTENSION_NAME_TPKX)) {
            model.addAttribute("tilesetName", tileset);
            TileJSON tileMetaData = mapServerDataCenter.getTileMetaData(tileset);
            model.addAttribute("metaData", tileMetaData);
            return isRasterFormat(tileMetaData.getFormat()) ? "openlayers-raster" : "openlayers-vector";
        } else {
            Optional<File> safeFileOfMetadataFile = FileUtils.getInstance(appConfig).getSafeFileOfMetadataFile(tileset);
            if (safeFileOfMetadataFile.isPresent()) {
                try {
                    String metaData = FileCopyUtils.copyToString(new FileReader(safeFileOfMetadataFile.get()));
                    model.addAttribute("tilesetName", tileset);
                    model.addAttribute("metaData", metaData);
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
                // 原目录型瓦片专用模板为空文件，这里统一复用矢量预览页
                return "openlayers-vector";
            }
        }
        return "error";
    }

    /**
     * 映射dataPath/assets/下的多级文件为Web资源
     *
     * @param request HttpServletRequest
     * @return 文件资源
     */
    @GetMapping("/assets/**")
    public ResponseEntity<Resource> getFile(HttpServletRequest request) {
        String path = request.getRequestURI().substring(1);
        try {
            Path filePath = Paths.get(appConfig.getDataPath()).resolve(path).normalize();
            Resource resource = new UrlResource(filePath.toUri());
            if (resource.exists() && resource.isReadable()) {
                String contentType = getContentType(resource);
                return ResponseEntity.ok()
                        .contentType(MediaType.parseMediaType(contentType))
                        .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"" + resource.getFilename() + "\"")
                        .body(resource);
            } else {
                return ResponseEntity.notFound().build();
            }
        } catch (IOException e) {
            return ResponseEntity.notFound().build();
        }
    }

    @NotNull
    private static String getContentType(Resource resource) {
        String contentType = "application/octet-stream";
        String filename = resource.getFilename();
        if (filename != null) {
            if (filename.endsWith(".html") || filename.endsWith(".htm")) {
                contentType = "text/html";
            } else if (filename.endsWith(".css")) {
                contentType = "text/css";
            } else if (filename.endsWith(".js")) {
                contentType = "application/javascript";
            } else if (filename.endsWith(".json")) {
                contentType = "application/json";
            } else if (filename.endsWith(".png")) {
                contentType = "image/png";
            } else if (filename.endsWith(".jpg") || filename.endsWith(".jpeg")) {
                contentType = "image/jpeg";
            } else if (filename.endsWith(".gif")) {
                contentType = "image/gif";
            } else if (filename.endsWith(".svg")) {
                contentType = "image/svg+xml";
            }
        }
        return contentType;
    }


    /**
     * 字体文件目录
     *
     * @param model 前端页面数据模型
     * @return 字体文件展示页面
     */
    @GetMapping("/fonts")
    public String listFonts(Model model) {
        if (StringUtils.hasLength(appConfig.getDataPath())) {
            File dataFolder = new File(appConfig.getDataPath());
            if (dataFolder.isDirectory() && dataFolder.exists()) {
                File tilesetsFolder = new File(dataFolder, "fonts");
                File[] folders = tilesetsFolder.listFiles(File::isDirectory);
                model.addAttribute("fonts", wrapThymeleafModel(folders));
            }
        } else {
            logger.error("请在data目录配置字体数据...");
        }
        return "fonts";
    }

    /**
     * 展示Sprites 列表
     *
     * @return Sprites 列表
     */
    @GetMapping("/sprites")
    public String listSprites(Model model) {
        if (StringUtils.hasLength(appConfig.getDataPath())) {
            File dataFolder = new File(appConfig.getDataPath());
            if (dataFolder.isDirectory() && dataFolder.exists()) {
                File tilesetsFolder = new File(dataFolder, "sprites");
                File[] styles = tilesetsFolder.listFiles(File::isDirectory);
                model.addAttribute("sprites", wrapThymeleafModel(styles));
            }
        } else {
            logger.error("请在data目录配置sprites数据...");
        }
        return "sprites";
    }

    /**
     * 展示style 列表
     *
     * @return style 列表
     */
    @GetMapping("/styles")
    public String listStyles(Model model) {
        if (StringUtils.hasLength(appConfig.getDataPath())) {
            File dataFolder = new File(appConfig.getDataPath());
            if (dataFolder.isDirectory() && dataFolder.exists()) {
                File tilesetsFolder = new File(dataFolder, "styles");
                File[] styles = tilesetsFolder.listFiles(pathname -> !pathname.isDirectory() && pathname.getName().endsWith(AppConfig.FILE_EXTENSION_NAME_JSON));
                model.addAttribute("styles", wrapThymeleafModel(styles));
            }
        } else {
            logger.error("请在data目录配置样式数据...");
        }
        return "styles";
    }



    private List<TilesViewModel> wrapThymeleafModel(File[] files) {
        List<TilesViewModel> dataList = new ArrayList<>();
        if (files == null) {
            return dataList;
        }
        for (File file : files) {
            AbstractTile tilesFileModel = mapServerDataCenter.getTilesMap().get(file.getName());
            if (tilesFileModel != null) {
                // 大mbtiles文件可能加载还未就绪
                dataList.add(new TilesViewModel(file, tilesFileModel.getTileJSON()));
            }
        }
        return dataList;
    }
}