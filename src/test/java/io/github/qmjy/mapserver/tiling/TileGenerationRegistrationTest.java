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

import io.github.qmjy.mapserver.MapServerDataCenter;
import io.github.qmjy.mapserver.config.AppConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 回归：osm.pbf 切片完成后必须自动登记为瓦片集，不能被重建期间的临时屏蔽拦住。
 *
 * <p>对应 WARN「切片产物已生成但未能登记为瓦片集」：重建前调用
 * {@code suppressUntilRegistered} 临时屏蔽增量扫描，若登记前未解除屏蔽，
 * {@code loadDataSource} 会直接返回 false。</p>
 */
public class TileGenerationRegistrationTest {

    @Test
    void generatedOsmPbfIsRegisteredAutomatically(@TempDir Path datapath) throws Exception {
        PlanetilerTileGeneratorTest.writeOsmPbf(datapath);
        AppConfig config = PlanetilerTileGeneratorTest.config(datapath);
        MapServerDataCenter dataCenter = new MapServerDataCenter();
        TileGenerationService service = new TileGenerationService(config, dataCenter);
        try {
            assertTrue(service.generate("demo", true), "应成功入队切片任务");

            TileGenerationService.Status status = waitForDone(service, "demo");
            assertEquals("DONE", status.state(), "切片任务应完成，实际：" + status.detail());
            assertNotNull(dataCenter.getTilesFileModel("demo.mbtiles"), "产物应自动登记为瓦片集");
            assertTrue(dataCenter.getTilesFileModel("demo.mbtiles").isValid());
            assertTrue(dataCenter.getDataSource("demo.mbtiles").isPresent(), "应提供可读的 JDBC 句柄");

            // 下一轮增量扫描不应破坏已登记状态
            service.scanAndGenerate();
            assertTrue(dataCenter.getDataSource("demo.mbtiles").isPresent());
        } finally {
            service.shutdown();
            dataCenter.shutdown();
        }
    }

    private static TileGenerationService.Status waitForDone(TileGenerationService service, String name)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + 60_000;
        while (System.currentTimeMillis() < deadline) {
            @SuppressWarnings("unchecked")
            Map<String, TileGenerationService.Status> tasks =
                    (Map<String, TileGenerationService.Status>) service.overview().get("tasks");
            TileGenerationService.Status status = tasks.get(name);
            if (status != null && ("DONE".equals(status.state()) || "FAILED".equals(status.state()))) {
                return status;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("切片任务超时未完成：" + name);
    }
}
