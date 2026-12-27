/*
 * Copyright (c) 2024 QMJY.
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

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import javax.sql.DataSource;
import java.io.File;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * SQLite JDBC 句柄缓存。
 *
 * <p>按文件绝对路径缓存连接池，并对每个 {@link JdbcTemplate} 做引用计数：
 * 瓦片服务、定时增量扫描与切片重建可能同时持有同一个 mbtiles 的模型，只有最后一个
 * 持有者调用 {@link #releaseJdbcTemplate} 时才真正关闭连接池，避免某个模型释放了
 * 另一个模型仍在使用的连接（{@code Connection was closed in SingleConnectionDataSource}）。</p>
 *
 * <p>用 Hikari 小连接池替代 {@link SingleConnectionDataSource}：后者只支持单线程共享
 * 一个物理连接，而瓦片预览会并发读取同一个 mbtiles；只读 SQLite 连接之间互不干扰。</p>
 */
public class JdbcUtils {

    private static final Logger logger = LoggerFactory.getLogger(JdbcUtils.class);
    private static final JdbcUtils INSTANCE = new JdbcUtils();

    /** 单个 mbtiles 的只读并发连接上限。 */
    private static final int POOL_SIZE = 4;
    private static final long BUSY_TIMEOUT_MS = 5000L;

    private static final class Holder {
        final String key;
        final HikariDataSource dataSource;
        final JdbcTemplate jdbcTemplate;
        final AtomicInteger refs = new AtomicInteger(1);

        Holder(String key, HikariDataSource dataSource) {
            this.key = key;
            this.dataSource = dataSource;
            this.jdbcTemplate = new JdbcTemplate(dataSource);
        }

        boolean isUsable() {
            return dataSource.isRunning();
        }

        void close() {
            if (dataSource.isRunning()) {
                dataSource.close();
            }
        }
    }

    private final Map<String, Holder> holders = new ConcurrentHashMap<>();
    /** 按 JdbcTemplate 实例身份反查持有者，保证释放时只影响自己持有的那一份连接。 */
    private final Map<JdbcTemplate, Holder> holderByTemplate = new ConcurrentHashMap<>();

    private JdbcUtils() {
    }

    public static JdbcUtils getInstance() {
        return INSTANCE;
    }

    /**
     * 获取（或新建）指定 SQLite 文件的 JdbcTemplate，并增加一次引用计数。
     *
     * @param filePath SQLite 文件路径
     * @return JdbcTemplate；连接创建失败时返回 null
     */
    public JdbcTemplate getJdbcTemplate(String filePath) {
        String key = keyOf(filePath);
        Holder holder = holders.compute(key, (ignored, existing) -> {
            if (existing != null && existing.isUsable()) {
                existing.refs.incrementAndGet();
                return existing;
            }
            // 旧连接池已关闭或失效，新建一份；旧持有者按实例身份释放，不会误伤新池
            HikariDataSource dataSource = createDataSource(key);
            if (dataSource == null) {
                return null;
            }
            Holder created = new Holder(key, dataSource);
            holderByTemplate.put(created.jdbcTemplate, created);
            return created;
        });
        return holder == null ? null : holder.jdbcTemplate;
    }

    /**
     * 释放一个 JdbcTemplate 的引用计数，归零后关闭其连接池。
     *
     * <p>{@code fileName} 仅为兼容旧调用方保留；释放按 {@code jdbcTemplate} 实例身份匹配，
     * 因此文件名参数不一致也不会误关其他文件的连接。</p>
     *
     * @param jdbcTemplate 待释放的 JdbcTemplate
     * @param fileName     兼容参数（忽略）
     */
    public void releaseJdbcTemplate(JdbcTemplate jdbcTemplate, String fileName) {
        if (jdbcTemplate == null) {
            return;
        }
        Holder holder = holderByTemplate.get(jdbcTemplate);
        if (holder == null) {
            return;
        }
        if (holder.refs.decrementAndGet() <= 0) {
            holderByTemplate.remove(jdbcTemplate, holder);
            holders.remove(holder.key, holder);
            holder.close();
        }
    }

    /** 判断 JdbcTemplate 是否仍可安全使用（连接池已关闭则视为失效）。 */
    public boolean isUsable(JdbcTemplate jdbcTemplate) {
        if (jdbcTemplate == null) {
            return false;
        }
        Holder holder = holderByTemplate.get(jdbcTemplate);
        if (holder != null) {
            return holder.isUsable();
        }
        DataSource dataSource = jdbcTemplate.getDataSource();
        if (dataSource instanceof HikariDataSource hikari) {
            return hikari.isRunning();
        }
        if (dataSource instanceof SingleConnectionDataSource scds) {
            try (Connection ignored = scds.getConnection()) {
                return true;
            } catch (SQLException | IllegalStateException e) {
                return false;
            }
        }
        return true;
    }

    private static String keyOf(String filePath) {
        return new File(filePath).getAbsolutePath();
    }

    private static HikariDataSource createDataSource(String key) {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl("jdbc:sqlite:file:" + key + "?readonly=true");
        config.setDriverClassName("org.sqlite.JDBC");
        config.setMaximumPoolSize(POOL_SIZE);
        config.setMinimumIdle(1);
        config.setConnectionTimeout(10_000);
        config.addDataSourceProperty("busy_timeout", String.valueOf(BUSY_TIMEOUT_MS));
        try {
            return new HikariDataSource(config);
        } catch (RuntimeException e) {
            logger.error("创建SQLite连接失败: {}", key, e);
            return null;
        }
    }
}
