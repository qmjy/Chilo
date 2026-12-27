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

import io.github.qmjy.mapserver.tiling.TileGenerationService;
import io.github.qmjy.mapserver.util.ResponseMapUtil;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 数据源切片管理：查看 {@code source} 下的数据集、切片进度，或手动触发重建。
 */
@RestController
@RequestMapping("/api/tilegen")
@Tag(name = "地图切片服务", description = "source 目录下的 osm.pbf / shapefile / gpkg 按 OpenMapTiles 协议切成 tilesets 下的 mbtiles")
public class MapServerTilegenRestController {

    private final TileGenerationService tileGenerationService;

    public MapServerTilegenRestController(TileGenerationService tileGenerationService) {
        this.tileGenerationService = tileGenerationService;
    }

    @GetMapping(value = "", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "切片服务概览", description = "返回 schema、层级、目录与全部任务状态")
    public Map<String, Object> overview() {
        return ResponseMapUtil.ok(tileGenerationService.overview());
    }

    @GetMapping(value = "/sources", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "可切片数据源", description = "列出 source 目录下由 GeoTools SPI 认领的数据集及对应 mbtiles 状态")
    public Map<String, Object> sources() {
        return ResponseMapUtil.ok(tileGenerationService.listSources());
    }

    @PostMapping(value = "/scan", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "立即扫描", description = "扫描 source 目录并把缺失或已更新的数据集加入切片队列")
    public Map<String, Object> scan() {
        tileGenerationService.scanAndGenerate();
        return ResponseMapUtil.ok(tileGenerationService.overview());
    }

    @PostMapping(value = "/{name}", produces = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "触发切片", description = "按数据集名（不含扩展名）切片；force=true 时忽略已有 mbtiles 强制重建")
    public Map<String, Object> generate(@PathVariable String name,
                                       @RequestParam(defaultValue = "false") boolean force) {
        boolean accepted = tileGenerationService.generate(name, force);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("name", name);
        result.put("accepted", accepted);
        result.put("force", force);
        result.put("status", tileGenerationService.overview().get("tasks"));
        return accepted ? ResponseMapUtil.ok(result)
                : ResponseMapUtil.nok(ResponseMapUtil.STATUS_RESOURCE_ALREADY_EXISTS,
                "数据集不存在、产物已是最新或已在队列中：" + name);
    }
}
