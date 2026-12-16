package io.github.qmjy.mapserver.async;

import io.github.qmjy.mapserver.MapServerDataCenter;
import io.github.qmjy.mapserver.config.AppConfig;
import io.github.qmjy.mapserver.data.DataSourceKind;
import io.github.qmjy.mapserver.data.MapDataSourceFinder;
import lombok.AllArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.io.File;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

@Component
@AllArgsConstructor
public class AsyncTask {
    private final Logger logger = LoggerFactory.getLogger(AsyncTask.class);
    private final AppConfig appConfig;
    private final MapServerDataCenter dataCenter;

    /**
     * 单轮扫描可能耗时超过 10 秒（大瓦片包的元数据解析），
     * 防止 cron 连续提交导致多批任务并发扫描同一目录。
     */
    private final AtomicBoolean scanning = new AtomicBoolean();

    /**
     * 每10秒执行一次增量扫描，只加载尚未登记的数据源文件。
     */
    @Async("asyncServiceExecutor")
    @Scheduled(cron = "0/10 * * * * ?")
    public void tasks() {
        if (!dataCenter.isInitialized() || !scanning.compareAndSet(false, true)) {
            return;
        }
        try {
            if (!StringUtils.hasLength(appConfig.getDataPath())) {
                return;
            }
            File dataFolder = new File(appConfig.getDataPath());
            if (!dataFolder.isDirectory() || !dataFolder.exists()) {
                return;
            }
            // 增量扫描同样只依赖 SPI 工厂声明的扩展名，新增格式无需改动本类
            Set<String> extensions = MapDataSourceFinder.getFileExtensions();
            File tilesetsFolder = new File(dataFolder, "tilesets");
            File[] files = tilesetsFolder.listFiles(File::isFile);
            if (files == null) {
                return;
            }
            for (File file : files) {
                String name = file.getName().toLowerCase(Locale.ROOT);
                if (extensions.stream().noneMatch(name::endsWith)) {
                    continue;
                }
                // 瓦片包走带 removedTiles 语义的索引入口，加载失败的文件不会每轮重试；
                // 其余格式由 loadDataSource 内部的前置去重负责。
                boolean tilePackage = MapDataSourceFinder.findFactory(file)
                        .map(factory -> factory.getKind() == DataSourceKind.TPK
                                || factory.getKind() == DataSourceKind.VTPK)
                        .orElse(false);
                if (tilePackage) {
                    dataCenter.indexTpk(file);
                } else {
                    dataCenter.loadDataSource(file);
                }
            }
        } finally {
            scanning.set(false);
        }
    }
}
