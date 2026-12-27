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

import org.geotools.api.data.DataAccessFactory.Param;
import org.geotools.data.DataUtilities;
import org.geotools.util.URLs;

import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;

/**
 * SPI 工厂公共骨架，参数模型与 GeoTools 的 {@code DataStoreFactorySpi} 保持一致。
 */
public abstract class AbstractMapDataSourceFactory implements MapDataSourceFactorySpi {

    /** 与 GeoTools 各文件型 DataStore 工厂一致的必需参数 key。 */
    public static final Param URLP = new Param("url", URL.class, "URL to a data source file", true);

    private static final Param[] PARAMETERS = {URLP};

    @Override
    public Param[] getParametersInfo() {
        return PARAMETERS.clone();
    }

    @Override
    public boolean canProcess(Map<String, ?> params) {
        if (!DataUtilities.canProcess(params, getParametersInfo())) {
            return false;
        }
        try {
            URL url = (URL) URLP.lookUp(params);
            File file = URLs.urlToFile(url);
            if (file == null || !file.isFile()) {
                return false;
            }
            String name = file.getName().toLowerCase(Locale.ROOT);
            for (String extension : getFileExtensions()) {
                if (name.endsWith(extension)) {
                    return true;
                }
            }
            return false;
        } catch (IOException e) {
            return false;
        }
    }

    @Override
    public boolean isAvailable() {
        return true;
    }

    @Override
    public Map<java.awt.RenderingHints.Key, ?> getImplementationHints() {
        return Collections.emptyMap();
    }

    /** 从 GeoTools 风格的参数 Map 中解析出本地文件。 */
    protected File fileOf(Map<String, ?> params) throws IOException {
        URL url = (URL) URLP.lookUp(params);
        File file = URLs.urlToFile(url);
        if (file == null) {
            throw new IOException("Parameter url is not a local file: " + url);
        }
        return file;
    }
}
