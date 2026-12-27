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

package io.github.qmjy.mapserver.tiling;

import io.github.qmjy.mapserver.data.DataSourceKind;
import io.github.qmjy.mapserver.data.MapDataSourceFinder;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 一个可切片的源数据集：一个 {@code source} 下的文件（或一套 shapefile 目录）对应一个 mbtiles。
 *
 * @param name  不含扩展名的名字，同时用作 mbtiles 文件名
 * @param kind  SPI 工厂认领的数据源类型
 * @param files 组成该数据集的文件，用于展示与变更检测
 * @param input 交给 planetiler 的输入路径，目录时由 planetiler 自行按 {@code *.shp} 展开
 */
public record TileSource(String name, DataSourceKind kind, List<File> files, File input) {

    public File output(File datapath) {
        return SourceLayout.outputFile(datapath, name);
    }

    /** 数据集最近一次修改时间，用于判断是否需要重新切片。 */
    public long lastModified() {
        long latest = input.lastModified();
        for (File file : files) {
            latest = Math.max(latest, file.lastModified());
        }
        return latest;
    }

    public Map<String, Object> describe(File datapath) {
        File output = output(datapath);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("name", name);
        result.put("kind", kind.getFormat());
        result.put("source", input.getAbsolutePath());
        result.put("files", files.stream().map(File::getName).toList());
        result.put("output", output.getName());
        result.put("exists", output.isFile());
        result.put("stale", !output.isFile() || output.lastModified() < lastModified());
        return result;
    }
}

/**
 * 按 GeoTools SPI 规范扫描 {@code source} 下可切片的数据集。
 *
 * <p>目录布局：{@code source/osm.pbf/*.osm.pbf}、{@code source/shapefile/*.shp}
 * （也支持 {@code source/shapefile/<name>/*.shp} 成套目录）、{@code source/gpkg/*.gpkg}。
 * 每个文件/目录由 {@link MapDataSourceFinder#findFactory(File)} 认领，未注册的格式自然被忽略。</p>
 */
final class TileSourceScanner {

    private TileSourceScanner() {
    }

    static List<TileSource> scan(File datapath) {
        Map<String, TileSource> result = new LinkedHashMap<>();
        for (String type : SourceLayout.SOURCE_TYPE_FOLDERS) {
            File folder = SourceLayout.sourceTypeDirectory(datapath, type);
            switch (type) {
                case SourceLayout.OSM_PBF_FOLDER -> collect(result, folder, DataSourceKind.OSM_PBF, ".osm.pbf");
                case SourceLayout.GPKG_FOLDER -> collect(result, folder, DataSourceKind.GPKG, ".gpkg");
                case SourceLayout.SHAPEFILE_FOLDER -> collectShapefiles(result, folder);
                default -> {
                }
            }
        }
        return new ArrayList<>(result.values());
    }

    /** 单文件型数据集，按文件名去重。 */
    private static void collect(Map<String, TileSource> result, File folder, DataSourceKind kind, String extension) {
        File[] files = folder.listFiles();
        if (files == null) {
            return;
        }
        Arrays.sort(files, Comparator.comparing(File::getName));
        for (File file : files) {
            if (!file.isFile() || !file.getName().toLowerCase(java.util.Locale.ROOT).endsWith(extension)) {
                continue;
            }
            if (!claimedBy(file, kind)) {
                continue;
            }
            String name = SourceLayout.baseName(file.getName());
            result.putIfAbsent(name, new TileSource(name, kind, List.of(file), file));
        }
    }

    /**
     * shapefile 既可能直接平铺，也可能一套数据一个目录；后者作为一个数据集整体切片，
     * 输出名取目录名，其余文件（.dbf/.shx/.prj）不单独产出。
     */
    private static void collectShapefiles(Map<String, TileSource> result, File folder) {
        File[] children = folder.listFiles();
        if (children == null) {
            return;
        }
        Arrays.sort(children, Comparator.comparing(File::getName));
        for (File child : children) {
            if (child.isDirectory()) {
                List<File> shp = shapefiles(child);
                if (!shp.isEmpty() && claimedBy(shp.getFirst(), DataSourceKind.SHAPEFILE)) {
                    result.putIfAbsent(child.getName(),
                            new TileSource(child.getName(), DataSourceKind.SHAPEFILE, shp, child));
                }
            } else if (child.isFile() && claimedBy(child, DataSourceKind.SHAPEFILE)) {
                String name = SourceLayout.baseName(child.getName());
                result.putIfAbsent(name, new TileSource(name, DataSourceKind.SHAPEFILE, List.of(child), child));
            }
        }
    }

    private static List<File> shapefiles(File folder) {
        File[] files = folder.listFiles();
        if (files == null) {
            return List.of();
        }
        return Arrays.stream(files)
                .filter(file -> file.isFile() && file.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".shp"))
                .sorted(Comparator.comparing(File::getName))
                .toList();
    }

    /** 遵循 GeoTools SPI：文件类型由已注册的工厂声明，不在扫描器里写死格式判断。 */
    private static boolean claimedBy(File file, DataSourceKind expected) {
        return MapDataSourceFinder.findFactory(file)
                .filter(factory -> factory.getKind() == expected)
                .isPresent();
    }
}
