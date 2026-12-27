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

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 验证从 vtpk 内 root.json 解析瓦片扩展名的逻辑。
 */
public class VectorTileOfTpkTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    public void readsPbfFromTilesTemplate() throws Exception {
        String rootJson = "{\"tiles\":[\"tile/{z}/{y}/{x}.pbf\"],\"tileInfo\":{\"format\":\"pbf\"}}";
        assertEquals("pbf", VectorTileOfTpk.parseTileFormat(objectMapper.readTree(rootJson)));
    }

    @Test
    public void readsAndNormalizesTileInfoFormat() throws Exception {
        String rootJson = "{\"root\":true,\"tileInfo\":{\"format\":\"PBF\"}}";
        assertEquals("pbf", VectorTileOfTpk.parseTileFormat(objectMapper.readTree(rootJson)));
    }

    @Test
    public void supportsMvtTemplate() throws Exception {
        String rootJson = "{\"tiles\":[\"p12/tile/{z}/{y}/{x}.MVT\"]}";
        assertEquals("mvt", VectorTileOfTpk.parseTileFormat(objectMapper.readTree(rootJson)));
    }

    @Test
    public void returnsNullWhenFormatIsMissing() throws Exception {
        assertNull(VectorTileOfTpk.parseTileFormat(objectMapper.readTree("{\"tileInfo\":{}}")));
    }

    @Test
    public void fallsBackToTileInfoFormatWhenTilesArrayIsEmpty() throws Exception {
        String rootJson = "{\"tiles\":[],\"tileInfo\":{\"format\":\"MVT\"}}";
        assertEquals("mvt", VectorTileOfTpk.parseTileFormat(objectMapper.readTree(rootJson)));
    }

    @Test
    public void ignoresQueryStringInTilesTemplate() throws Exception {
        String rootJson = "{\"tiles\":[\"tile/{z}/{y}/{x}.pbf?token=abc\"],\"tileInfo\":{}}";
        assertEquals("pbf", VectorTileOfTpk.parseTileFormat(objectMapper.readTree(rootJson)));
    }

    @Test
    public void usesFirstUsableTilesTemplate() throws Exception {
        String rootJson = "{\"tiles\":[\"p12/tile/{z}/{y}/{x}\",\"tile/{z}/{y}/{x}.PBF\"]}";
        assertEquals("pbf", VectorTileOfTpk.parseTileFormat(objectMapper.readTree(rootJson)));
    }

    @Test
    public void extensionOfHandlesEdgeCases() {
        assertEquals("mvt", VectorTileOfTpk.extensionOf("tile/{z}/{y}/{x}.mvt"));
        assertNull(VectorTileOfTpk.extensionOf("tile/{z}/{y}/{x}"));
        assertNull(VectorTileOfTpk.extensionOf("tile/{z}/{y}/{x}."));
        assertNull(VectorTileOfTpk.extensionOf("tile/{z}/{y}/{x}.pbf/gzip"));
    }
}
