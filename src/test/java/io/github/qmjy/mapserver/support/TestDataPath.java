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

package io.github.qmjy.mapserver.support;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Properties;

/**
 * 测试用数据目录解析，不写死任何本机路径或用户名。
 *
 * <p>优先级（高 → 低）：</p>
 * <ol>
 *     <li>全局参数 {@code --CHILO_DATA_PATH=xxx} 或 JVM 属性 {@code -DCHILO_DATA_PATH=xxx}
 *         （Maven 下即 {@code mvn test -DCHILO_DATA_PATH=xxx}）；</li>
 *     <li>环境变量 {@code CHILO_DATA_PATH}；</li>
 *     <li>兼容旧参数 {@code --datapath} / {@code -Ddatapath} / {@code -DdataPath} /
 *         {@code -Ddata-path} 及环境变量 {@code CHILO_DATAPATH} / {@code DATAPATH}；</li>
 *     <li>本机配置文件 {@code src/test/resources/chilo-test.local.properties}（已在 .gitignore 中）；</li>
 *     <li>仓库内配置模板 {@code src/test/resources/chilo-test.properties}，默认留空。</li>
 * </ol>
 *
 * <p>未配置时 {@link #isConfigured()} 返回 false，集成用例通过 JUnit {@code Assumptions} 跳过，
 * 保证 CI / 克隆后直接 {@code mvn test} 也能通过。</p>
 */
public final class TestDataPath {

    /** 测试数据目录的全局参数名（JVM 属性 / 环境变量 / 配置文件键）。 */
    public static final String PROPERTY = "CHILO_DATA_PATH";
    private static final String LEGACY_PROPERTY = "datapath";
    public static final String LEGACY_TILESETS_PROPERTY = "chilo.tilesets.dir";

    private static final String CONFIG_RESOURCE = "chilo-test.properties";
    private static final String LOCAL_CONFIG_RESOURCE = "chilo-test.local.properties";
    private static final Path UNCONFIGURED_PLACEHOLDER = Path.of("testdata");

    private static final Properties CONFIG = loadConfig();
    private static final Optional<Path> ROOT = resolveRoot();

    private TestDataPath() {
    }

    public static boolean isConfigured() {
        return ROOT.isPresent();
    }

    /** 数据根目录。 */
    public static Optional<Path> get() {
        return ROOT;
    }

    /**
     * 瓦片集目录。未配置时返回一个不存在的相对占位目录，供 {@code Assumptions} 优雅跳过。
     */
    public static Path tilesets() {
        String override = firstNonBlank(System.getProperty(LEGACY_TILESETS_PROPERTY), config("tilesets.dir"));
        if (override != null) {
            return Path.of(override).toAbsolutePath().normalize();
        }
        return ROOT.map(path -> path.resolve("tilesets"))
                .orElse(UNCONFIGURED_PLACEHOLDER.resolve("tilesets"));
    }

    /** 按相对片段解析数据目录下的文件；未配置 CHILO_DATA_PATH 时返回 empty。 */
    public static Optional<Path> file(String... segments) {
        return ROOT.map(root -> {
            Path path = root;
            for (String segment : segments) {
                path = path.resolve(segment);
            }
            return path;
        });
    }

    /** 读取配置模板/本机配置中的键，未配置返回 null。 */
    public static String config(String key) {
        String value = CONFIG.getProperty(key);
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static Optional<Path> resolveRoot() {
        String value = firstNonBlank(
                commandLineOption(PROPERTY),
                System.getProperty(PROPERTY),
                System.getenv(PROPERTY),
                commandLineOption(LEGACY_PROPERTY),
                System.getProperty(LEGACY_PROPERTY),
                System.getProperty("dataPath"),
                System.getProperty("data-path"),
                System.getenv("CHILO_DATAPATH"),
                System.getenv("DATAPATH"),
                config(PROPERTY),
                config(LEGACY_PROPERTY));
        if (value == null) {
            return Optional.empty();
        }
        return Optional.of(Path.of(value).toAbsolutePath().normalize());
    }

    /** 兼容 {@code --CHILO_DATA_PATH=xxx} 与 {@code --CHILO_DATA_PATH xxx} 两种写法。 */
    private static String commandLineOption(String key) {
        String command = System.getProperty("sun.java.command");
        if (command == null || command.isBlank()) {
            return null;
        }
        String[] tokens = command.trim().split("\\s+");
        for (int i = 0; i < tokens.length; i++) {
            String prefix = "--" + key + "=";
            if (tokens[i].startsWith(prefix)) {
                return tokens[i].substring(prefix.length());
            }
            if (("--" + key).equals(tokens[i]) && i + 1 < tokens.length) {
                return tokens[i + 1];
            }
        }
        return null;
    }

    private static Properties loadConfig() {
        Properties properties = new Properties();
        // 模板先读，本机配置覆盖模板；两者都允许不存在。
        readInto(CONFIG_RESOURCE, properties);
        readInto(LOCAL_CONFIG_RESOURCE, properties);
        return properties;
    }

    private static void readInto(String resource, Properties properties) {
        try (InputStream stream = Thread.currentThread().getContextClassLoader().getResourceAsStream(resource)) {
            if (stream != null) {
                properties.load(stream);
            }
        } catch (IOException e) {
            throw new IllegalStateException("无法读取测试配置：" + resource, e);
        }
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return null;
    }

    /** 供断言友好地描述数据目录，不输出绝对路径以外的任何本机信息。 */
    public static String describe() {
        return ROOT.map(Path::toString).orElse("<未配置 CHILO_DATA_PATH>");
    }

    public static boolean isRegularFile(Path path) {
        return path != null && Files.isRegularFile(path);
    }
}
