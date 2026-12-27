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
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

package io.github.qmjy.mapserver.tiling;

import io.github.qmjy.mapserver.MapServerDataCenter;
import io.github.qmjy.mapserver.config.AppConfig;
import io.github.qmjy.mapserver.spec.openmaptiles.OpenMapTilesProfile;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * 源目录扫描 → OpenMapTiles 切片 → 登记到瓦片服务的编排层。
 *
 * <p>启动后（以及每轮定时扫描）从 {@code <datapath>/source} 发现数据集，输出与源同名、
 * 仅扩展名改为 {@code .mbtiles} 的文件到 {@code <datapath>/tilesets}。
 * Planetiler 属于 CPU/磁盘密集型任务，用单线程队列串行执行，避免启动时把线程池打满；
 * 已有且不比源数据旧的 mbtiles 不会重复切。</p>
 *
 * <p>基于 JDK 21：编排线程使用虚拟线程（{@link Thread#ofVirtual()}），异常分类使用
 * switch 模式匹配，任务状态用 record + enum 表达；CPU 密集计算仍由 Planetiler 自己的线程池承担。</p>
 */
@Service
@Order(2)
public class TileGenerationService implements ApplicationRunner {

    private static final Logger LOGGER = LoggerFactory.getLogger(TileGenerationService.class);

    /** profile 版本号是常量，不必每次概览都新建实例。 */
    private static final String SCHEMA_VERSION = new OpenMapTilesProfile().version();

    private static final long SHUTDOWN_TIMEOUT_SECONDS = 5;

    /** 单个切片任务的状态（record，JDK 16+）；state 用字符串，签名不依赖其它嵌套类型，便于序列化与增量编译。 */
    public record Status(String name, String state, String detail, long startedAt, long finishedAt, String output) {
    }

    /** 任务状态，仅用于内部流转；写入 {@link Status} 时用 {@link Enum#name()} 转成原有字符串。 */
    public enum State { IDLE, QUEUED, RUNNING, DONE, FAILED }

    private final AppConfig appConfig;
    private final MapServerDataCenter dataCenter;
    private final ExecutorService worker;
    private final Map<String, Status> statuses = new ConcurrentHashMap<>();
    /** name -> 最近一次尝试对应的源数据修改时间快照，避免失败任务每轮重试。 */
    private final Map<String, Long> attempted = new ConcurrentHashMap<>();
    private final Set<String> pending = ConcurrentHashMap.newKeySet();

    public TileGenerationService(AppConfig appConfig, MapServerDataCenter dataCenter) {
        this.appConfig = appConfig;
        this.dataCenter = dataCenter;
        // JDK 21 虚拟线程：串行编排队列只需一个轻量守护线程，不再手工 new Thread + setDaemon
        this.worker = Executors.newSingleThreadExecutor(Thread.ofVirtual().name("chilo-tilegen").factory());
    }

    @Override
    public void run(ApplicationArguments args) {
        scanAndGenerate();
    }

    /** 增量扫描：新放入 source 的数据、或被更新过的源会自动重新切片。 */
    @Scheduled(fixedDelayString = "${tilegen.scan-interval-ms:30000}", initialDelayString = "${tilegen.scan-interval-ms:30000}")
    public void scanAndGenerate() {
        if (!appConfig.isEnableTilegen()) {
            return;
        }
        File datapath = datapath();
        if (datapath == null) {
            return;
        }
        for (TileSource source : TileSourceScanner.scan(datapath)) {
            if (pending.contains(source.name())) {
                continue;
            }
            if (needsGeneration(source, datapath, false)) {
                enqueue(source, datapath);
            } else {
                // 产物已是最新时只补登记，不重复切片
                registerIfMissing(source, datapath);
            }
        }
    }

    /** 列出 source 下的数据集及其产物状态。 */
    public List<Map<String, Object>> listSources() {
        File datapath = datapath();
        List<Map<String, Object>> result = new ArrayList<>();
        if (datapath == null) {
            return result;
        }
        for (TileSource source : TileSourceScanner.scan(datapath)) {
            Map<String, Object> item = source.describe(datapath);
            Status status = statuses.get(source.name());
            item.put("state", status == null ? State.IDLE.name() : status.state());
            item.put("detail", status == null ? null : status.detail());
            result.add(item);
        }
        return result;
    }

    /** 切片服务概览，供 REST 与页面观察进度。 */
    public Map<String, Object> overview() {
        File datapath = datapath();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("enabled", appConfig.isEnableTilegen());
        result.put("schema", "openmaptiles");
        result.put("version", SCHEMA_VERSION);
        result.put("layers", OpenMapTilesProfile.LAYERS);
        result.put("minzoom", appConfig.getTilegenMinzoom());
        result.put("maxzoom", appConfig.getTilegenMaxzoom());
        result.put("threads", appConfig.getTilegenThreads());
        result.put("maxHeapMb", appConfig.getTilegenMaxHeapMb());
        result.put("sourceDir", datapath == null ? null : SourceLayout.sourceDirectory(datapath).getAbsolutePath());
        result.put("tilesetsDir", datapath == null ? null : SourceLayout.tilesetsDirectory(datapath).getAbsolutePath());
        // 只读快照，避免把内部并发容器暴露给调用方
        result.put("tasks", Map.copyOf(statuses));
        return result;
    }

    /**
     * 手动触发一个数据集重新切片。
     *
     * @param name  数据集名（不含扩展名）
     * @param force 已有 mbtiles 时也强制重建
     * @return 是否成功入队
     */
    public boolean generate(String name, boolean force) {
        File datapath = datapath();
        if (datapath == null) {
            return false;
        }
        return TileSourceScanner.scan(datapath).stream()
                .filter(source -> source.name().equals(name))
                .findFirst()
                .map(source -> trigger(source, datapath, force))
                .orElse(false);
    }

    private boolean trigger(TileSource source, File datapath, boolean force) {
        if (pending.contains(source.name())) {
            return false;
        }
        if (needsGeneration(source, datapath, force)) {
            return enqueue(source, datapath);
        }
        registerIfMissing(source, datapath);
        return false;
    }

    private boolean enqueue(TileSource source, File datapath) {
        String name = source.name();
        if (!pending.add(name)) {
            return false;
        }
        // 入队时固定源的修改时间快照：切片过程中源被再次改动时，finally 不能用新时间戳记账，
        // 否则新一轮增量扫描会认为这次改动已经被处理过而漏切。
        long sourceStamp = source.lastModified();
        statuses.put(name, status(source, State.QUEUED, null, System.currentTimeMillis(), datapath));
        try {
            worker.submit(() -> generateNow(source, datapath, sourceStamp));
            return true;
        } catch (RejectedExecutionException e) {
            // 执行器已关闭：回滚占位与 QUEUED 状态，避免任务永久卡在队列里
            pending.remove(name);
            statuses.remove(name);
            LOGGER.warn("切片执行器已关闭，入队失败 [{}]：{}", name, e.getMessage());
            return false;
        }
    }

    private void generateNow(TileSource source, File datapath, long sourceStamp) {
        String name = source.name();
        long start = System.currentTimeMillis();
        statuses.put(name, status(source, State.RUNNING, null, start, datapath));
        try {
            // Windows 下被 JDBC 持有的 mbtiles 无法覆盖，先释放并屏蔽增量扫描重新加载旧文件；
            // 成功后由 SPI 重新登记新产物并自动解除屏蔽。
            dataCenter.suppressUntilRegistered(source.output(datapath).getName());
            File output = PlanetilerTileGenerator.generate(source, datapath, appConfig);
            registerOutput(output);
            statuses.put(name, status(source, State.DONE, null, start, datapath));
        } catch (Throwable t) {
            // 必须捕获 Throwable：依赖缺失（NoClassDefFoundError）、内存不足（OutOfMemoryError）等
            // 属于 Error 而非 Exception，若漏捕会导致 pending 被清理但状态永久停在 RUNNING。
            dataCenter.clearSuppression(source.output(datapath).getName());
            String detail = failureDetail(t);
            LOGGER.error("切片失败 [{}]：{}", name, detail, t);
            statuses.put(name, status(source, State.FAILED, detail, start, datapath));
        } finally {
            attempted.put(name, sourceStamp);
            pending.remove(name);
        }
    }

    /** JDK 21 switch 模式匹配：按异常类型给出可读的失败原因。 */
    private static String failureDetail(Throwable t) {
        return switch (t) {
            case IOException ioe -> "IO 异常：" + ioe.getMessage();
            case IllegalStateException ise -> "状态异常：" + ise.getMessage();
            case LinkageError le -> "依赖/类加载错误：" + le.getClass().getSimpleName() + "：" + le.getMessage();
            case Error err -> "JVM 错误：" + err.getClass().getSimpleName() + "：" + err.getMessage();
            case RuntimeException re -> "运行异常：" + re.getClass().getSimpleName() + "：" + re.getMessage();
            default -> t.toString();
        };
    }

    private void registerOutput(File output) {
        try {
            dataCenter.releaseDataSource(output.getName());
            // 解除重建期间的临时屏蔽，否则 loadDataSource 会因屏蔽标记直接返回 false
            dataCenter.clearSuppression(output.getName());
            if (dataCenter.getDataSource(output.getName()).isEmpty() && !dataCenter.loadDataSource(output)) {
                LOGGER.warn("切片产物已生成但未能登记为瓦片集：{}", output.getName());
            }
        } catch (RuntimeException e) {
            // 空瓦片集等边界情况不影响产物落盘，交给下一轮增量扫描重试登记
            LOGGER.warn("切片产物登记失败 {}：{}", output.getName(), e.getMessage());
        }
    }

    /**
     * 产物存在且比源新、但数据中心里没有对应 JDBC 句柄时只补登记。
     * 修正「登记失败交给下一轮扫描重试」的注释与实际行为不符的问题：
     * 旧实现里 needsGeneration 返回 false 后根本不会再接触该产物。
     */
    private void registerIfMissing(TileSource source, File datapath) {
        File output = source.output(datapath);
        if (!output.isFile()) {
            return;
        }
        try {
            if (dataCenter.getDataSource(output.getName()).isEmpty() && dataCenter.loadDataSource(output)) {
                LOGGER.info("补登记切片产物：{}", output.getName());
            }
        } catch (RuntimeException e) {
            LOGGER.warn("切片产物补登记失败 {}：{}", output.getName(), e.getMessage());
        }
    }

    private Status status(TileSource source, State state, String detail, long startedAt, File datapath) {
        long finishedAt = switch (state) {
            case DONE, FAILED -> System.currentTimeMillis();
            default -> 0L;
        };
        return new Status(source.name(), state.name(), detail, startedAt, finishedAt, source.output(datapath).getName());
    }

    private boolean needsGeneration(TileSource source, File datapath, boolean force) {
        if (force) {
            return true;
        }
        File output = source.output(datapath);
        if (output.isFile() && output.lastModified() >= source.lastModified()) {
            return false;
        }
        Long lastAttempt = attempted.get(source.name());
        return lastAttempt == null || lastAttempt < source.lastModified();
    }

    private File datapath() {
        if (!StringUtils.hasLength(appConfig.getDataPath())) {
            return null;
        }
        File folder = new File(appConfig.getDataPath());
        return folder.isDirectory() ? folder : null;
    }

    @PreDestroy
    public void shutdown() {
        worker.shutdownNow();
        // ExecutorService 在 JDK 21 已实现 AutoCloseable，但 close() 会一直等到任务终止；
        // Planetiler 可能忽略中断，所以这里用有限超时，避免拖住 Spring 关闭流程。
        try {
            if (!worker.awaitTermination(SHUTDOWN_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                LOGGER.warn("切片工作线程未在 {} 秒内结束，可能仍有 Planetiler 任务在运行", SHUTDOWN_TIMEOUT_SECONDS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
