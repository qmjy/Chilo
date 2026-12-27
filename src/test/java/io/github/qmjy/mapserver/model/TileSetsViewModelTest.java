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

package io.github.qmjy.mapserver.model;

import io.github.qmjy.mapserver.spec.mapbox.TileJSONV3;
import org.junit.jupiter.api.Test;

import java.io.File;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 验证瓦片集列表接口输出的 format（瓦片 URI 扩展名）。
 */
public class TileSetsViewModelTest {

    @Test
    public void vtpkWithoutFormatInTileJsonFallsBackToPbf() {
        assertEquals("pbf", new TileSetsViewModel(new StubTile("china.vtpk", AbstractTile.TILE_FILE_TYPE_OF_VTPK, new TileJSONV3())).getFormat());
    }

    @Test
    public void vtpkWithoutTileJsonFallsBackToPbf() {
        assertEquals("pbf", new TileSetsViewModel(new StubTile("china.vtpk", AbstractTile.TILE_FILE_TYPE_OF_VTPK, null)).getFormat());
    }

    @Test
    public void directoryTilesFallsBackToPbf() {
        assertEquals("pbf", new TileSetsViewModel(new StubTile("tiles", AbstractTile.TILE_FILE_TYPE_OF_DIRECTORY, new TileJSONV3())).getFormat());
    }

    @Test
    public void declaredFormatIsKept() {
        TileJSONV3 tileJSON = new TileJSONV3();
        tileJSON.setFormat("png");
        assertEquals("png", new TileSetsViewModel(new StubTile("china.mbtiles", AbstractTile.TILE_FILE_TYPE_OF_MBTILES, tileJSON)).getFormat());
    }

    @Test
    public void unknownFormatStaysEmpty() {
        assertNull(new TileSetsViewModel(new StubTile("china.tpk", AbstractTile.TILE_FILE_TYPE_OF_TPK, new TileJSONV3())).getFormat());
    }

    private static class StubTile extends AbstractTile {
        private final int fileType;

        private StubTile(String name, int fileType, TileJSONV3 tileJSON) {
            super(new File("tilesets", name).getPath());
            this.fileType = fileType;
            this.tileJSON = tileJSON;
        }

        @Override
        public boolean loadMetadata() {
            return true;
        }

        @Override
        public int getTileFileType() {
            return fileType;
        }

        @Override
        public byte[] getTile(int zoom, int x, int y) {
            return new byte[0];
        }

        @Override
        public void countSize() {
        }

        @Override
        public boolean isCompressed() {
            return false;
        }

        @Override
        public boolean releaseResource() {
            return true;
        }
    }
}
