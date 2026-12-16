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

package io.github.qmjy.mapserver.data;

import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.github.qmjy.mapserver.MapServerDataCenter;
import io.github.qmjy.mapserver.model.RasterTileOfTpk;
import io.github.qmjy.mapserver.tilepkg.TilePackageFixtures;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 回归：定时增量扫描不得重复打开已加载的瓦片包。
 *
 * <p>「The tpk/vtpk file is loaded」打印在 {@link RasterTileOfTpk} 的构造函数里，
 * 因此日志条数等价于模型构造次数，可直接用来验证前置去重是否早于 SPI 打开。</p>
 */
public class DataSourceRescanTest {

    @Test
    void repeatedScanDoesNotReopenTilePackages(@TempDir Path tempDir) throws IOException {
        LinkedHashMap<String, byte[]> entries = TilePackageFixtures.entries();
        entries.put("root.json", TilePackageFixtures.bytes(TilePackageFixtures.tpkxRootJson("CompactV2")));
        entries.put("tile/L00/R0000C0000.bundle",
                TilePackageFixtures.compactV2Bundle(0, TilePackageFixtures.PNG_TILE));
        Path file = tempDir.resolve("rescan.tpkx");
        TilePackageFixtures.writeZip(file, entries);

        MapServerDataCenter center = new MapServerDataCenter();
        ListAppender<ILoggingEvent> appender = attach();
        try {
            assertTrue(center.loadDataSource(file.toFile()), "首次加载应成功登记");
            assertNotNull(center.getTilesFileModel(file.getFileName().toString()));

            // 模拟每 10 秒一轮的定时扫描：两条入口都不应再次构造模型
            for (int i = 0; i < 3; i++) {
                assertFalse(center.loadDataSource(file.toFile()));
                center.indexTpk(file.toFile());
            }

            assertEquals(1, loadedLogs(appender), "已登记的数据源不得被重复构造/打印加载日志");
            assertEquals(1, center.getTilesMap().size());
            assertEquals(1, center.getDataSources().size());
        } finally {
            detach(appender);
            center.shutdown();
        }
    }

    private static ListAppender<ILoggingEvent> attach() {
        ch.qos.logback.classic.Logger logger =
                ((LoggerContext) LoggerFactory.getILoggerFactory()).getLogger(RasterTileOfTpk.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        return appender;
    }

    private static void detach(ListAppender<ILoggingEvent> appender) {
        ch.qos.logback.classic.Logger logger =
                ((LoggerContext) LoggerFactory.getILoggerFactory()).getLogger(RasterTileOfTpk.class);
        logger.detachAppender(appender);
        appender.stop();
    }

    private static long loadedLogs(ListAppender<ILoggingEvent> appender) {
        return appender.list.stream()
                .filter(event -> event.getFormattedMessage().contains("file is loaded"))
                .count();
    }
}
