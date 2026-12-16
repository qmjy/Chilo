package io.github.qmjy.mapserver.async;

import io.github.qmjy.mapserver.MapServerDataCenter;
import io.github.qmjy.mapserver.config.AppConfig;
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

@Component
@AllArgsConstructor
public class AsyncTask {
    private final Logger logger = LoggerFactory.getLogger(AsyncTask.class);
    private final AppConfig appConfig;
    private final MapServerDataCenter dataCenter;

    /**
     * 每10秒执行一次
     */
    @Async
    @Scheduled(cron = "0/10 * * * * ?")
    public void tasks() {
        if (!dataCenter.isInitialized()) {
            return;
        }

        if (StringUtils.hasLength(appConfig.getDataPath())) {
            File dataFolder = new File(appConfig.getDataPath());
            if (dataFolder.isDirectory() && dataFolder.exists()) {
                // 增量扫描同样只依赖 SPI 工厂声明的扩展名，新增格式无需改动本类
                Set<String> extensions = MapDataSourceFinder.getFileExtensions();
                File tilesetsFolder = new File(dataFolder, "tilesets");
                File[] files = tilesetsFolder.listFiles(File::isFile);
                if (files != null) {
                    for (File file : files) {
                        String name = file.getName().toLowerCase(Locale.ROOT);
                        if (extensions.stream().anyMatch(name::endsWith)) {
                            dataCenter.loadDataSource(file);
                        }
                    }
                }
            }
        }
    }
}

