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

import io.github.qmjy.mapserver.config.AppConfig;
import io.github.qmjy.mapserver.data.MapDataSourceFinder;

import java.io.File;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * {@code datapath} 的目录约定：数据源放在 {@code source/} 下按格式分目录，切片产物放在 {@code tilesets/}。
 *
 * <p>扫描与命名不写死 {@code endsWith} 分支：可识别的扩展名来自
 * {@link MapDataSourceFinder#getFileExtensions()}，即 GeoTools SPI 工厂在
 * {@code META-INF/services} 中声明的后缀集合。</p>
 */
public final class SourceLayout {

    /** 数据源根目录。 */
    public static final String SOURCE_FOLDER = "source";
    /** 切片产物目录（与瓦片服务读取的目录一致）。 */
    public static final String TILESETS_FOLDER = "tilesets";

    public static final String OSM_PBF_FOLDER = "osm.pbf";
    public static final String SHAPEFILE_FOLDER = "shapefile";
    public static final String GPKG_FOLDER = "gpkg";

    /** source 下按格式划分的目录，也是参与切片的数据类型。 */
    public static final List<String> SOURCE_TYPE_FOLDERS = List.of(
            OSM_PBF_FOLDER, SHAPEFILE_FOLDER, GPKG_FOLDER);

    private SourceLayout() {
    }

    public static File sourceDirectory(File datapath) {
        return new File(datapath, SOURCE_FOLDER);
    }

    public static File sourceTypeDirectory(File datapath, String type) {
        return new File(sourceDirectory(datapath), type);
    }

    public static File tilesetsDirectory(File datapath) {
        return new File(datapath, TILESETS_FOLDER);
    }

    /**
     * 数据源扫描根目录：{@code source} 根目录、按格式划分的类型目录，以及类型目录下的二级目录
     * （如 {@code source/shapefile/roads/}，便于把一套 shapefile 的 .shp/.dbf/.shx/.prj 放在一起），
     * 外加瓦片产物目录 {@code tilesets}。直接放在 datapath 下的旧版格式目录不再纳入扫描。
     */
    public static List<File> scanRoots(File datapath) {
        Set<File> roots = new LinkedHashSet<>();
        File source = sourceDirectory(datapath);
        roots.add(source);
        for (String type : SOURCE_TYPE_FOLDERS) {
            File typeFolder = sourceTypeDirectory(datapath, type);
            roots.add(typeFolder);
            File[] nested = typeFolder.listFiles(File::isDirectory);
            if (nested != null) {
                for (File folder : nested) {
                    roots.add(folder);
                }
            }
        }
        roots.add(tilesetsDirectory(datapath));
        roots.removeIf(folder -> !folder.isDirectory());
        return new ArrayList<>(roots);
    }

    /**
     * 去掉 SPI 工厂声明的扩展名，得到「文件名保持一致、只换扩展名」的基名。
     * 例如 {@code Chengdu.osm.pbf -> Chengdu}、{@code roads.shp -> roads}、{@code city.gpkg -> city}。
     */
    public static String baseName(String fileName) {
        String lower = fileName.toLowerCase(Locale.ROOT);
        return MapDataSourceFinder.getFileExtensions().stream()
                .sorted(Comparator.comparingInt(String::length).reversed())
                .filter(lower::endsWith)
                .findFirst()
                .map(extension -> fileName.substring(0, fileName.length() - extension.length()))
                .orElseGet(() -> {
                    int dot = fileName.lastIndexOf('.');
                    return dot > 0 ? fileName.substring(0, dot) : fileName;
                });
    }

    /** 与源同名的 mbtiles 输出位置：{@code <datapath>/tilesets/<name>.mbtiles}。 */
    public static File outputFile(File datapath, String name) {
        return new File(tilesetsDirectory(datapath), name + AppConfig.FILE_EXTENSION_NAME_MBTILES);
    }

    /** SPI 工厂是否认领该文件。 */
    public static boolean isRecognized(File file) {
        if (!file.isFile()) {
            return false;
        }
        String name = file.getName().toLowerCase(Locale.ROOT);
        return MapDataSourceFinder.getFileExtensions().stream().anyMatch(name::endsWith);
    }
}
