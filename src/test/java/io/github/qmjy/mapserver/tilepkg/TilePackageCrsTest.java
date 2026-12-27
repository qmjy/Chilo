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

import org.geotools.api.referencing.crs.CoordinateReferenceSystem;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 验证元数据中的坐标系确实交由 GeoTools 解析/换算，
 * 而不是把 Web Mercator 米制坐标直接写进 TileJSON.bounds。
 */
public class TilePackageCrsTest {

    private static final double TOLERANCE = 0.001;

    @Test
    void esriLegacyWkid102100IsNormalizedToEpsg3857() {
        CoordinateReferenceSystem crs = TilePackageCrs.resolve("102100", "3857", null);
        assertNotNull(crs);
        float[] bounds = TilePackageCrs.toWgs84Bounds(
                new double[]{-20037508.342787, -20037508.342787, 20037508.342787, 20037508.342787}, crs);
        assertNotNull(bounds);
        assertEquals(-180, bounds[0], TOLERANCE);
        assertEquals(-85.0511, bounds[1], TOLERANCE);
        assertEquals(180, bounds[2], TOLERANCE);
        assertEquals(85.0511, bounds[3], TOLERANCE);
    }

    @Test
    void geographicWkid4326KeepsLongitudeLatitude() {
        CoordinateReferenceSystem crs = TilePackageCrs.resolve("4326", null, null);
        assertNotNull(crs);
        float[] bounds = TilePackageCrs.toWgs84Bounds(new double[]{108.9, 22.1, 111.5, 23.2}, crs);
        assertNotNull(bounds);
        assertEquals(108.9, bounds[0], TOLERANCE);
        assertEquals(22.1, bounds[1], TOLERANCE);
        assertEquals(111.5, bounds[2], TOLERANCE);
        assertEquals(23.2, bounds[3], TOLERANCE);
    }

    @Test
    void esriWktIsParsedByGeoTools() {
        String wkt = "PROJCS[\"WGS_1984_Web_Mercator_Auxiliary_Sphere\","
                + "GEOGCS[\"GCS_WGS_1984\",DATUM[\"D_WGS_1984\","
                + "SPHEROID[\"WGS_1984\",6378137.0,298.257223563]],"
                + "PRIMEM[\"Greenwich\",0.0],UNIT[\"Degree\",0.0174532925199433]],"
                + "PROJECTION[\"Mercator_Auxiliary_Sphere\"],"
                + "PARAMETER[\"False_Easting\",0.0],PARAMETER[\"False_Northing\",0.0],"
                + "PARAMETER[\"Central_Meridian\",0.0],PARAMETER[\"Standard_Parallel_1\",0.0],"
                + "UNIT[\"Meter\",1.0],AUTHORITY[\"EPSG\",3857]]";
        CoordinateReferenceSystem crs = TilePackageCrs.resolve(null, null, wkt);
        assertNotNull(crs, "GeoTools 应能解析 conf.xml 中的 ESRI WKT");
        float[] bounds = TilePackageCrs.toWgs84Bounds(new double[]{0, 0, 156543.033928, 156543.033928}, crs);
        assertNotNull(bounds);
        assertTrue(bounds[0] >= -0.001 && bounds[0] <= 0.001);
        assertTrue(bounds[3] > 1.4 && bounds[3] < 1.5);
    }

    @Test
    void unknownWkidFallsBackGracefully() {
        assertNull(TilePackageCrs.resolve("99999999", null, null));
        float[] bounds = TilePackageCrs.toWgs84Bounds(new double[]{-180, -85, 180, 85}, null);
        assertNotNull(bounds);
        assertEquals(-180, bounds[0], TOLERANCE);
    }

    @Test
    void storageFormatDetectionFollowsEsriNames() {
        assertEquals(TilePackageStorage.COMPACT_V1, TilePackageStorage.of("esriMapCacheStorageModeCompact"));
        assertEquals(TilePackageStorage.COMPACT_V2, TilePackageStorage.of("esriMapCacheStorageModeCompactV2"));
        assertEquals(TilePackageStorage.COMPACT_V2, TilePackageStorage.of("compactV2"));
        assertEquals(TilePackageStorage.UNKNOWN, TilePackageStorage.of(null));
    }
}
