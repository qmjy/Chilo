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

package io.github.qmjy.mapserver.util;

import io.github.qmjy.mapserver.MapServerDataCenter;
import io.github.qmjy.mapserver.model.TileOfMbtiles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.File;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 回归：多个模型共享同一 mbtiles 的 JDBC 句柄时，释放其中一个不能关闭另一个仍在使用的连接。
 *
 * <p>对应线上错误 {@code Connection was closed in SingleConnectionDataSource}：</p>
 * <p>切片重建与 10 秒增量扫描并发加载同一文件时，落选的 {@link TileOfMbtiles} 会释放
 * 与已登记模型共享的连接，导致瓦片预览请求全部失败。</p>
 */
public class JdbcUtilsTest {

    @Test
    void releasingOneSharedModelDoesNotBreakTheOther(@TempDir Path tempDir) throws Exception {
        File file = createMbtiles(tempDir.resolve("shared.mbtiles"));

        TileOfMbtiles first = new TileOfMbtiles(file);
        TileOfMbtiles second = new TileOfMbtiles(file);
        assertTrue(first.isValid());
        assertTrue(second.isValid());

        JdbcTemplate jdbc = first.getJdbcTemplate();
        assertNotNull(jdbc);
        // 两个模型拿到同一个缓存连接池
        assertEquals(jdbc, second.getJdbcTemplate());

        // 落选的模型被丢弃并释放（模拟 DataSourceHandle.close()）
        second.releaseResource();
        assertArrayEquals(new byte[]{1, 2, 3}, queryTile(jdbc));

        // 已登记模型仍可正常提供瓦片； ensureJdbcTemplate 也应返回可用句柄
        assertArrayEquals(new byte[]{1, 2, 3}, queryTile(first.ensureJdbcTemplate()));
        first.releaseResource();
        assertTrue(!JdbcUtils.getInstance().isUsable(jdbc), "最后一个模型释放后连接池应关闭");
    }

    @Test
    void concurrentLoadAndReleaseKeepServingTiles(@TempDir Path tempDir) throws Exception {
        File file = createMbtiles(tempDir.resolve("concurrent.mbtiles"));
        MapServerDataCenter center = new MapServerDataCenter();
        try {
            ExecutorService pool = Executors.newFixedThreadPool(6);
            try {
                List<Callable<Boolean>> tasks = new ArrayList<>();
                for (int i = 0; i < 12; i++) {
                    final int index = i;
                    if (index % 3 == 0) {
                        tasks.add(() -> center.loadDataSource(file));
                    } else if (index % 3 == 1) {
                        tasks.add(() -> {
                            center.getDataSource(file.getName())
                                    .ifPresent(jdbc -> queryTile(jdbc));
                            return true;
                        });
                    } else {
                        tasks.add(() -> {
                            center.releaseDataSource(file.getName());
                            return true;
                        });
                    }
                }
                for (Future<Boolean> future : pool.invokeAll(tasks)) {
                    future.get();
                }
            } finally {
                pool.shutdownNow();
            }

            // 无论并发交错顺序如何，最终重新登记并读取都应成功
            if (center.getDataSource(file.getName()).isEmpty()) {
                assertTrue(center.loadDataSource(file));
            }
            JdbcTemplate jdbc = center.getDataSource(file.getName()).orElseThrow();
            assertArrayEquals(new byte[]{1, 2, 3}, queryTile(jdbc));
        } finally {
            center.shutdown();
        }
    }

    @Test
    void staleConnectionIsReplacedOnDemand(@TempDir Path tempDir) throws Exception {
        File file = createMbtiles(tempDir.resolve("stale.mbtiles"));
        TileOfMbtiles model = new TileOfMbtiles(file);
        JdbcTemplate original = model.getJdbcTemplate();
        assertNotNull(original);

        // 模拟外部把连接池关闭（例如历史遗留的 SingleConnectionDataSource.destroy()）
        JdbcUtils.getInstance().releaseJdbcTemplate(original, file.getName());
        assertTrue(!JdbcUtils.getInstance().isUsable(original), "释放后连接池应已关闭");

        JdbcTemplate renewed = model.ensureJdbcTemplate();
        assertArrayEquals(new byte[]{1, 2, 3}, queryTile(renewed));
        model.releaseResource();
    }

    private static byte[] queryTile(JdbcTemplate jdbc) {
        return jdbc.queryForObject("SELECT tile_data FROM tiles WHERE zoom_level = 0 AND tile_column = 0 AND tile_row = 0",
                (rs, rowNum) -> rs.getBytes(1));
    }

    private static File createMbtiles(Path path) throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + path);
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE metadata (name TEXT, value TEXT)");
            statement.execute("INSERT INTO metadata VALUES ('name', 'test'), ('format', 'pbf'), ('minzoom', '0'), ('maxzoom', '0')");
            statement.execute("CREATE TABLE tiles (zoom_level INTEGER, tile_column INTEGER, tile_row INTEGER, tile_data BLOB)");
            statement.execute("INSERT INTO tiles VALUES (0, 0, 0, X'010203')");
        }
        return path.toFile();
    }
}
