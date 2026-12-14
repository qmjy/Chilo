package io.github.qmjy.mapserver.model;

import io.github.qmjy.mapserver.config.AppConfig;
import io.github.qmjy.mapserver.spec.mapbox.TileJSON;
import lombok.Data;

@Data
public class TileSetsViewModel {
    private final String name;
    private final long tilesCount;
    private final long fileLength;
    private final String format;

    private final TileJSON tileJSON;

    public TileSetsViewModel(AbstractTile tilesFileModel) {
        this.name = tilesFileModel.getName();
        this.tilesCount = tilesFileModel.getTilesCount();
        this.fileLength = tilesFileModel.getFileLength();
        this.tileJSON = tilesFileModel.getTileJSON();
        this.format = resolveFormat(tilesFileModel, tileJSON);
    }

    /**
     * 瓦片扩展名优先取 TileJSON 的 format；vtpk / 松散 pbf 目录可能没有该字段，
     * 此时按瓦片集类型兜底，避免列表接口返回 null 导致页面拼出 ".null" 之类的无效 URI。
     */
    private static String resolveFormat(AbstractTile tilesFileModel, TileJSON tileJSON) {
        if (tileJSON != null && tileJSON.getFormat() != null && !tileJSON.getFormat().isBlank()) {
            return tileJSON.getFormat();
        }
        return switch (tilesFileModel.getTileFileType()) {
            case AbstractTile.TILE_FILE_TYPE_OF_VTPK, AbstractTile.TILE_FILE_TYPE_OF_DIRECTORY ->
                    AppConfig.TILE_FORMAT_PBF;
            default -> null;
        };
    }
}
