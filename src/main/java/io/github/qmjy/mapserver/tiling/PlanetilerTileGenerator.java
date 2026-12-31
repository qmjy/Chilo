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

import com.onthegomap.planetiler.Planetiler;
import com.onthegomap.planetiler.config.Arguments;
import io.github.qmjy.mapserver.config.AppConfig;
import io.github.qmjy.mapserver.data.DataSourceKind;
import io.github.qmjy.mapserver.spec.openmaptiles.OpenMapTilesProfile;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipFile;

/**
 * 把 {@code source} 下由 GeoTools SPI 认领的一个数据集交给 Planetiler 切成 MBTiles。
 *
 * <p>切片在<strong>独立 JVM 子进程</strong>中执行：Planetiler 的排序缓存默认按最大堆的 1/3
 * 申请（{@code ExternalMergeSort}），且会驻留 RocketDB / mmap 与大量临时对象；若直接嵌在
 * MapServer 进程里运行，省级以上的 PBF 会挤爆在线瓦片服务的堆。子进程退出后内存全部归还
 * 操作系统，主服务堆与在线请求不受影响。</p>
 *
 * <p>产物先写到 {@code .planetiler/<name>/output.mbtiles}，成功后原子移动到
 * {@code tilesets/<name>.mbtiles}；中途失败会清理暂存文件，避免残缺产物被增量扫描误判。</p>
 */
public final class PlanetilerTileGenerator {

    private static final Logger LOGGER = LoggerFactory.getLogger(PlanetilerTileGenerator.class);

    /** 无 .prj 的 shapefile 按 WGS84 经纬度在前处理，与 GeoToolsBootstrap 的轴序约定一致。 */
    private static final String DEFAULT_SHAPEFILE_PROJECTION = "EPSG:4326:lon_first";

    /**
     * 嵌入子进程模式下 Planetiler 的默认线程上限。
     * 不设 threads 时会按 CPU 核数开满 worker（本机 28 个），排序缓存与瓦片编码缓冲随之膨胀。
     */
    private static final int DEFAULT_MAX_THREADS = 4;

    private static final int DEFAULT_MAX_HEAP_MB = 2048;

    /** 与 pom.xml 中 planetiler.hppc.version 保持一致。 */
    private static final String PLANETILER_HPPC_VERSION = "0.10.0";

    private PlanetilerTileGenerator() {
    }

    /**
     * 父进程入口：启动独立 JVM 执行切片，并原子替换正式产物。
     *
     * @param source  待切片数据集
     * @param datapath 数据根目录
     * @param config  切片参数（层级、线程数、子进程堆上限）
     * @return 生成的 {@code <datapath>/tilesets/<name>.mbtiles}
     */
    public static File generate(TileSource source, File datapath, AppConfig config) throws IOException {
        File output = source.output(datapath);
        File tmpDir = new File(datapath, ".planetiler" + File.separator + source.name());
        cleanTmpDir(tmpDir);
        File staging = new File(tmpDir, "output.mbtiles");

        int threads = resolveThreads(config);
        int heapMb = config.getTilegenMaxHeapMb() > 0 ? config.getTilegenMaxHeapMb() : DEFAULT_MAX_HEAP_MB;
        String projection = source.kind() == DataSourceKind.SHAPEFILE && !hasProjectionFile(source.input())
                ? DEFAULT_SHAPEFILE_PROJECTION : "";

        File planetilerHppcJar = extractPlanetilerHppcJar(tmpDir);
        List<String> command = buildCommand(heapMb, source.kind(), source.input(), staging, tmpDir,
                config.getTilegenMinzoom(), config.getTilegenMaxzoom(), threads, projection, planetilerHppcJar);

        LOGGER.info("开始切片 [{}]：{} -> {}（heap={}m, threads={}）",
                source.kind().getFormat(), source.input(), output, heapMb, threads);

        try {
            // 工作目录必须放在 tmpDir 之外，见 runChild 的说明
            runChild(command, childWorkingDir(tmpDir), output.getName(), heapMb);
            if (!staging.isFile() || staging.length() == 0) {
                throw new IOException("Planetiler 子进程未生成有效的 mbtiles：" + staging);
            }
            Files.createDirectories(output.getParentFile().toPath());
            try {
                Files.move(staging.toPath(), output.toPath(), StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(staging.toPath(), output.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(staging.toPath());
            Files.deleteIfExists(planetilerHppcJar.toPath());
        }
        LOGGER.info("切片完成 [{}]：{}（{} 字节）", source.kind().getFormat(), output.getName(), output.length());
        return output;
    }

    /** 子进程入口，由 {@link #generate} 通过独立 JVM 调用。 */
    public static void main(String[] args) throws Exception {
        if (args.length < 8) {
            throw new IllegalArgumentException("需要 8 个参数：kind input staging tmpdir minzoom maxzoom threads projection");
        }
        DataSourceKind kind = DataSourceKind.valueOf(args[0]);
        File input = new File(args[1]);
        File staging = new File(args[2]);
        File tmpDir = new File(args[3]);
        int minzoom = Integer.parseInt(args[4]);
        int maxzoom = Integer.parseInt(args[5]);
        int threads = Integer.parseInt(args[6]);
        String projection = args[7].isEmpty() ? null : args[7];

        Map<String, String> argsMap = planetilerArguments(tmpDir, minzoom, maxzoom, threads);
        Planetiler planetiler = Planetiler.create(Arguments.of(argsMap))
                .setProfile(new OpenMapTilesProfile());
        switch (kind) {
            case OSM_PBF -> planetiler.addOsmSource(OpenMapTilesProfile.OSM_SOURCE, input.toPath());
            // 目录输入由 planetiler 自行按 *.shp 展开，GeoTools 负责投影与中文 DBF 属性；
            // 没有 .prj 时显式声明 WGS84(lon,lat)，否则 planetiler 拿到 null CRS 会直接报错
            case SHAPEFILE -> planetiler.addShapefileSource(projection, OpenMapTilesProfile.SHAPEFILE_SOURCE, input.toPath());
            case GPKG -> planetiler.addGeoPackageSource(OpenMapTilesProfile.GPKG_SOURCE, input.toPath(), null);
            default -> throw new IOException("不支持的切片数据源类型：" + kind);
        }
        planetiler.overwriteOutput(staging.toPath());
        planetiler.run();
    }

    private static Map<String, String> planetilerArguments(File tmpDir, int minzoom, int maxzoom, int threads) {
        Map<String, String> args = new LinkedHashMap<>();
        // 离线运行：source 目录就是唯一数据来源，绝不触发 planetiler 的下载逻辑
        args.put("download", "false");
        args.put("only_download", "false");
        args.put("refresh_sources", "false");
        args.put("force", "true");
        args.put("minzoom", Integer.toString(Math.max(0, minzoom)));
        args.put("maxzoom", Integer.toString(Math.min(24, Math.max(minzoom, maxzoom))));
        args.put("tmpdir", tmpDir.getAbsolutePath());
        args.put("threads", Integer.toString(Math.max(1, threads)));
        return args;
    }

    private static int resolveThreads(AppConfig config) {
        int configured = config.getTilegenThreads();
        return configured > 0
                ? configured
                : Math.min(Runtime.getRuntime().availableProcessors(), DEFAULT_MAX_THREADS);
    }

    /**
     * 切片子进程需要 HPPC 0.10.0（Planetiler 依赖 Accountable），而主进程因 GraphHopper 10.2 必须使用 HPPC 0.8.1。
     * 从 classpath 资源中取出随包携带的 HPPC 0.10.0 jar，供子进程通过 {@code -Xbootclasspath/a} 优先加载，
     * 使两个进程各自使用兼容的 HPPC 版本。
     */
    private static File extractPlanetilerHppcJar(File tmpDir) throws IOException {
        String resource = "/lib/hppc-" + PLANETILER_HPPC_VERSION + ".jar";
        try (java.io.InputStream in = PlanetilerTileGenerator.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IOException("classpath 缺少切片子进程所需的 HPPC 资源：" + resource);
            }
            File jar = Files.createTempFile("chilo-planetiler-hppc-", ".jar").toFile();
            Files.copy(in, jar.toPath(), StandardCopyOption.REPLACE_EXISTING);
            return jar;
        }
    }

    private static List<String> buildCommand(int heapMb, DataSourceKind kind, File input, File staging,
                                             File tmpDir, int minzoom, int maxzoom, int threads, String projection,
                                             File planetilerHppcJar) {
        String javaBin = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        List<String> command = new ArrayList<>();
        command.add(javaBin);
        // 让 Planetiler 子进程优先加载 HPPC 0.10.0，避免与主进程 GraphHopper 所需的 HPPC 0.8.1 冲突
        command.add("-Xbootclasspath/a:" + planetilerHppcJar.getAbsolutePath());
        command.add("-Xmx" + Math.max(512, heapMb) + "m");
        // 限制直接内存，避免 RocketDB / mmap 间接占用失控
        command.add("-XX:MaxDirectMemorySize=256m");
        // OOM 时立刻退出，避免长时间 Full GC 拖死子进程
        command.add("-XX:+ExitOnOutOfMemoryError");
        command.add("-Djava.awt.headless=true");
        command.add("-Dfile.encoding=UTF-8");
        command.add("-Dtilegen.child=true");

        String classpath = System.getProperty("java.class.path");
        String fatJar = findSpringBootFatJar(classpath);
        if (fatJar != null) {
            // spring-boot:repackage 生成的 jar 无法直接 -cp 展开 BOOT-INF/lib，
            // 用 PropertiesLauncher 把 fat jar 内的依赖暴露给子进程主类。
            command.add("-cp");
            command.add(fatJar);
            command.add("-Dloader.main=" + PlanetilerTileGenerator.class.getName());
            command.add("org.springframework.boot.loader.launch.PropertiesLauncher");
        } else {
            command.add("-cp");
            command.add(classpath);
            command.add(PlanetilerTileGenerator.class.getName());
        }
        command.add(kind.name());
        command.add(input.getAbsolutePath());
        command.add(staging.getAbsolutePath());
        command.add(tmpDir.getAbsolutePath());
        command.add(Integer.toString(minzoom));
        command.add(Integer.toString(maxzoom));
        command.add(Integer.toString(threads));
        command.add(projection == null ? "" : projection);
        return command;
    }

    /** 检测是否运行在 Spring Boot fat jar 中。 */
    private static String findSpringBootFatJar(String classpath) {
        if (classpath == null || classpath.isEmpty()) {
            return null;
        }
        for (String entry : classpath.split(File.pathSeparator)) {
            if (!entry.toLowerCase(Locale.ROOT).endsWith(".jar")) {
                continue;
            }
            File file = new File(entry);
            if (!file.isFile()) {
                continue;
            }
            try (ZipFile zip = new ZipFile(file)) {
                if (zip.getEntry("BOOT-INF/classes/") != null && zip.getEntry("BOOT-INF/lib/") != null) {
                    return file.getAbsolutePath();
                }
            } catch (IOException ignored) {
                // 继续检查下一个 classpath 条目
            }
        }
        return null;
    }

    /** 切片子进程的工作目录：必须是 Planetiler tmpdir 的父目录（{@code .planetiler}）。 */
    static File childWorkingDir(File tmpDir) {
        return tmpDir.getParentFile();
    }

    /**
     * 清理上一轮残留的 Planetiler 临时文件（node.db / feature.db / multipolygon.db / output.mbtiles）。
     * 目录被其它进程占有时直接抛出可读错误，避免子进程内 Planetiler 只记录一条删除失败日志后带病继续。
     */
    private static void cleanTmpDir(File tmpDir) throws IOException {
        Path path = tmpDir.toPath();
        if (Files.exists(path)) {
            try (var walker = Files.walk(path)) {
                for (Path entry : walker.sorted(Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(entry);
                }
            } catch (IOException e) {
                throw new IOException("Planetiler 临时目录被占用（可能存在残留的切片子进程），请结束占用进程后重试："
                        + path, e);
            }
        }
        Files.createDirectories(path);
    }

    /**
     * @param workingDir 子进程工作目录，需位于 Planetiler tmpdir 之外（这里传 {@code .planetiler}）。
     *                    Windows 会为运行中的进程持有当前目录句柄，若把工作目录设为 tmpdir，
     *                    Planetiler.run() 启动时清理临时目录的 {@code FileUtils.delete(tmpDir, ...)}
     *                    会因共享冲突报 "The process cannot access the file because it is being used by
     *                    another process"，残留临时文件也无法被清除。
     */
    private static void runChild(List<String> command, File workingDir, String outputName, int heapMb) throws IOException {
        Process process = new ProcessBuilder(command)
                .directory(workingDir)
                .inheritIO()
                .start();
        boolean interrupted = false;
        try {
            while (true) {
                if (process.waitFor(1, TimeUnit.SECONDS)) {
                    break;
                }
                if (Thread.currentThread().isInterrupted()) {
                    interrupted = true;
                    process.destroyForcibly();
                    process.waitFor(10, TimeUnit.SECONDS);
                    throw new IOException("切片被中断，已终止子进程：" + outputName);
                }
            }
        } catch (InterruptedException e) {
            interrupted = true;
            process.destroyForcibly();
            throw new IOException("切片被中断，已终止子进程：" + outputName, e);
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        int exitCode = process.exitValue();
        if (exitCode != 0) {
            throw new IOException("Planetiler 切片子进程失败（exit=" + exitCode + "，heap=" + heapMb
                    + "m），请查看上方日志或调大 tilegen.max-heap-mb");
        }
    }

    /** .shp 同级（或成套目录内）是否存在 .prj 投影文件。 */
    private static boolean hasProjectionFile(File input) {
        File folder = input.isDirectory() ? input : input.getParentFile();
        File[] files = folder == null ? null : folder.listFiles();
        if (files == null) {
            return false;
        }
        for (File file : files) {
            if (file.isFile() && file.getName().toLowerCase(Locale.ROOT).endsWith(".prj")) {
                return true;
            }
        }
        return false;
    }
}
