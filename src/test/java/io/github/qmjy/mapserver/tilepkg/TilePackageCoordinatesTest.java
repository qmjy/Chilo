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

package io.github.qmjy.mapserver.tilepkg;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** TMS 行号 ↔ Esri 包内行号（top-left 原点）的换算。 */
public class TilePackageCoordinatesTest {

    @Test
    void zoomZeroIsTheSameInBothSchemes() {
        assertEquals(0, TilePackageCoordinates.toPackageRow(0, 0));
        assertEquals(-1, TilePackageCoordinates.toPackageRow(0, 1));
    }

    @Test
    void flipsRowAroundTheEquator() {
        assertEquals(7, TilePackageCoordinates.toPackageRow(3, 0));
        assertEquals(0, TilePackageCoordinates.toPackageRow(3, 7));
        assertEquals(3, TilePackageCoordinates.toPackageRow(3, 4));
        assertEquals(4, TilePackageCoordinates.toPackageRow(3, 3));
    }

    /** 用真实 vtpk 的深圳范围核对：包内 row≈114208，对应 TMS y≈147935。 */
    @Test
    void matchesRealVtpkTileCoordinates() {
        int packageRow = 114208;
        int tmsRow = (1 << 18) - 1 - packageRow;
        assertEquals(147935, tmsRow);
        assertEquals(packageRow, TilePackageCoordinates.toPackageRow(18, tmsRow));
    }

    @Test
    void rejectsOutOfRangeCoordinates() {
        assertEquals(-1, TilePackageCoordinates.toPackageRow(-1, 0));
        assertEquals(-1, TilePackageCoordinates.toPackageRow(3, -1));
        assertEquals(-1, TilePackageCoordinates.toPackageRow(3, 8));
    }
}
