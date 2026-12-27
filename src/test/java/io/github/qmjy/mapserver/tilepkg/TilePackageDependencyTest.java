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

package io.github.qmjy.mapserver.tilepkg;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 防止 arcgis-java（含 JNI 本地库、JavaFX）依赖被重新引入；
 * 同时确保 GeoTools 仍在依赖中，作为坐标系解析的基础。
 */
public class TilePackageDependencyTest {

    @Test
    void pomHasNoArcgisRuntimeOrJavaFx() throws IOException {
        Path basedir = Path.of(System.getProperty("basedir", System.getProperty("user.dir")));
        String pom = Files.readString(basedir.resolve("pom.xml"));

        assertFalse(pom.contains("com.esri.arcgisruntime"), "不应再声明 arcgis-java 相关 artifact");
        assertFalse(pom.contains("arcgis-java"), "不应再出现 arcgis-java 依赖或资源解包配置");
        assertFalse(pom.contains("<arcgis.version>"), "arcgis.version 属性应被移除");
        assertFalse(pom.contains("unpack-arcgis-resources"), "不应再解包 ArcGIS 本地资源/JNI 库");
        assertFalse(pom.contains("org.openjfx"), "JavaFX 仅为 arcgis-java 运行库引入，应一并移除");
        assertFalse(pom.contains("javafx.version"), "javafx.version 属性应被移除");

        assertTrue(pom.contains("org.geotools"), "坐标系解析依赖 GeoTools");
    }
}
