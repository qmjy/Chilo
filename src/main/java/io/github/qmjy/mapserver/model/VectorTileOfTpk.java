package io.github.qmjy.mapserver.model;

import com.esri.arcgisruntime.ArcGISRuntimeException;
import com.esri.arcgisruntime.arcgisservices.VectorTileSourceInfo;
import com.esri.arcgisruntime.data.VectorTileCache;
import com.esri.arcgisruntime.geometry.Envelope;
import com.esri.arcgisruntime.loadable.LoadStatus;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.qmjy.mapserver.config.AppConfig;
import io.github.qmjy.mapserver.spec.TileJSONV3;
import io.github.qmjy.mapserver.util.IOUtils;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

@EqualsAndHashCode(callSuper = true)
@Data
public class VectorTileOfTpk extends AbstractTile {
    /**
     * VTPK 内部瓦片目录前缀，ArcGIS Pro 不同版本分别使用 p12/tile、p12/tiles 或省略 p12。
     */
    private static final String[] TILE_FOLDER_PREFIXES = {"p12/tile/", "p12/tiles/", "tile/", "tiles/"};

    /**
     * 匹配 zip 内 L{z}/R{y}/C{x}.{ext} 形式的瓦片条目，用于路径模板不一致时兜底查找。
     */
    private static final Pattern TILE_ENTRY_PATTERN =
            Pattern.compile("(?:^|/)L(\\d{1,2})/R([0-9a-fA-F]+)/C([0-9a-fA-F]+)\\.([A-Za-z0-9]+)$");

    /**
     * VTPK 服务定义文件，里面的 tiles 模板与 tileInfo.format 声明了瓦片扩展名。
     */
    private static final String[] ROOT_JSON_PATHS = {"p12/root.json", "root.json"};

    private VectorTileCache tileCache;
    private ZipFile zipFile;
    private boolean loaded = false;
    /**
     * 从 vtpk 包内 root.json 解析出的瓦片扩展名，解析失败时回退为 pbf。
     * 该值写入 TileJSON.format，供列表页拼接带扩展名的瓦片 URI。
     */
    private String tileFormat = AppConfig.TILE_FORMAT_PBF;
    /**
     * 首次按固定路径找不到瓦片时构建的坐标索引，避免每次 404 都扫描整个 zip 中央目录。
     */
    @EqualsAndHashCode.Exclude
    private volatile Map<String, ZipEntry> tileEntryIndex;

    public VectorTileOfTpk(File tpk) {
        super(tpk.getAbsolutePath());
        this.fileLength = tpk.length();

        // 先打开 zip 并解析瓦片扩展名，避免异步加载回调与 zipFile 初始化产生竞态。
        try {
            this.zipFile = new ZipFile(tpk);
            this.tileFormat = detectTileFormat();
        } catch (IOException e) {
            throw new RuntimeException("Failed to open VTPK as Zip", e);
        }

        this.tileCache = new VectorTileCache(tpk.getAbsolutePath());
        this.tileCache.loadAsync();
        this.tileCache.addDoneLoadingListener(() -> {
            if (tileCache.getLoadStatus() == LoadStatus.LOADED) {
                logger.info("The vtpk file is loaded: {}", tpk.getName());
                if (loadMetadata()) {
                    this.valid = true;
                }
            } else if (tileCache.getLoadStatus() == LoadStatus.FAILED_TO_LOAD) {
                ArcGISRuntimeException error = tileCache.getLoadError();
                if (error != null) {
                    logger.error("{} 加载失败原因: {}", tpk.getName(), error.getMessage());
                } else {
                    logger.error("加载失败，但未捕获到具体的错误对象。");
                }
            } else {
                logger.error("Load vtpk failed: {}", tpk.getAbsolutePath());
            }
            this.loaded = true;
        });
    }

    /**
     * 从 vtpk 包内的 root.json 读取瓦片扩展名：优先用 tiles 模板
     * （如 "tile/{z}/{y}/{x}.pbf"），其次用 tileInfo.format（如 "pbf"）。
     * 读取失败或字段缺失时回退为 pbf，保证 TileJSON.format 永远有值。
     */
    private String detectTileFormat() {
        ObjectMapper objectMapper = new ObjectMapper();
        for (String path : ROOT_JSON_PATHS) {
            ZipEntry entry = zipFile.getEntry(path);
            if (entry == null) {
                continue;
            }
            try (InputStream is = zipFile.getInputStream(entry)) {
                String ext = parseTileFormat(objectMapper.readTree(is));
                if (ext != null) {
                    return ext;
                }
            } catch (IOException e) {
                logger.warn("Read {} of vtpk failed: {}", path, e.getMessage());
            }
        }
        return AppConfig.TILE_FORMAT_PBF;
    }

    /**
     * 解析 root.json 中的瓦片扩展名，包级可见以便单元测试。
     */
    static String parseTileFormat(JsonNode root) {
        JsonNode tiles = root.path("tiles");
        if (tiles.isArray()) {
            for (JsonNode template : tiles) {
                String ext = extensionOf(template.asText());
                if (ext != null) {
                    return ext;
                }
            }
        }
        String format = root.path("tileInfo").path("format").asText("");
        return format.isBlank() ? null : format.toLowerCase(Locale.ROOT);
    }

    static String extensionOf(String template) {
        int dot = template.lastIndexOf('.');
        if (dot < 0 || dot == template.length() - 1) {
            return null;
        }
        String ext = template.substring(dot + 1);
        return ext.matches("[A-Za-z0-9]+") ? ext.toLowerCase(Locale.ROOT) : null;
    }

    @Override
    public boolean loadMetadata() {
        this.tileJSON = new TileJSONV3();
        // VTPK 没有 mbtiles 那样的 metadata.format 字段，需显式写出对外服务的瓦片扩展名；
        // 否则 /api/tilesets 返回 format=null，tilesets.html 拼不出带扩展名的瓦片 URI。
        tileJSON.setFormat(tileFormat);
        try {
            VectorTileSourceInfo sourceInfo = tileCache.getSourceInfo();

            sourceInfo.getDefaultStyle();
            sourceInfo.getOrigin();
            sourceInfo.getName();
            sourceInfo.getDefaultStyleUri();

            tileJSON.setMinzoom(sourceInfo.getLevelsOfDetail().getFirst().getLevel());
            tileJSON.setMaxzoom(sourceInfo.getLevelsOfDetail().getLast().getLevel());

            Envelope fullExtent = tileCache.getSourceInfo().getFullExtent();
            tileJSON.setBounds(new float[]{(float) fullExtent.getXMin(), (float) fullExtent.getYMin(), (float) fullExtent.getXMax(), (float) fullExtent.getYMax()});
            return true;
        } catch (RuntimeException e) {
            logger.error("Read tpk failed: {}", e.getMessage());
            return false;
        }
    }


    @Override
    public int getTileFileType() {
        return TILE_FILE_TYPE_OF_VTPK;
    }

    @Override
    public byte[] getTile(int zoom, int x, int y) {
        if (zipFile == null) {
            return null;
        }
        try {
            ZipEntry entry = findTileEntry(zoom, x, y);
            if (entry == null) {
                return null;
            }
            try (InputStream is = zipFile.getInputStream(entry)) {
                byte[] data = is.readAllBytes();
                // VTPK 的 resourceInfo.tileCompression 常为 gzip，包内瓦片是 gzip 流；
                // 对外返回的是未压缩的 MVT，否则前端无法解码。
                return IOUtils.isGZIP(data) ? IOUtils.unGzip(data) : data;
            }
        } catch (IOException | IllegalStateException e) {
            logger.error("Read vtpk tile {}/{}/{} failed: {}", zoom, x, y, e.getMessage());
            return null;
        }
    }

    /**
     * VTPK 内部瓦片通常为 p12/tile/L{z}/R{y}/C{x}.pbf，行列为 8 位十六进制；
     * 目录名、大小写及扩展名在不同 ArcGIS Pro 版本中可能不同，这里逐个尝试后再扫描兜底。
     */
    private ZipEntry findTileEntry(int zoom, int x, int y) {
        String level = String.format("L%02d", zoom);
        String[] rows = {String.format("R%08x", y), String.format("R%08X", y)};
        String[] cols = {String.format("C%08x", x), String.format("C%08X", x)};

        for (String prefix : TILE_FOLDER_PREFIXES) {
            for (String row : rows) {
                for (String col : cols) {
                    for (String ext : new String[]{tileFormat, AppConfig.TILE_FORMAT_PBF, "mvt"}) {
                        ZipEntry entry = zipFile.getEntry(prefix + level + "/" + row + "/" + col + "." + ext);
                        if (entry != null) {
                            return entry;
                        }
                    }
                }
            }
        }
        return scanTileEntry(zoom, x, y);
    }

    /**
     * 兜底：按坐标（而非固定路径模板）在 zip 内查找瓦片，兼容层级补零方式不同的包。
     * 索引只构建一次，后续命中与未命中都是 O(1)。
     */
    private ZipEntry scanTileEntry(int zoom, int x, int y) {
        Map<String, ZipEntry> index = tileEntryIndex;
        if (index == null) {
            synchronized (this) {
                index = tileEntryIndex;
                if (index == null) {
                    index = buildTileEntryIndex();
                    tileEntryIndex = index;
                }
            }
        }
        return index.get(zoom + "/" + y + "/" + x);
    }

    private Map<String, ZipEntry> buildTileEntryIndex() {
        Map<String, ZipEntry> index = new HashMap<>();
        Enumeration<? extends ZipEntry> entries = zipFile.entries();
        while (entries.hasMoreElements()) {
            ZipEntry entry = entries.nextElement();
            Matcher matcher = TILE_ENTRY_PATTERN.matcher(entry.getName());
            if (!matcher.find()) {
                continue;
            }
            try {
                int level = Integer.parseInt(matcher.group(1));
                int row = Integer.parseInt(matcher.group(2), 16);
                int column = Integer.parseInt(matcher.group(3), 16);
                index.put(level + "/" + row + "/" + column, entry);
            } catch (NumberFormatException ignored) {
                // 超出 int 范围的十六进制行列号，跳过该条目
            }
        }
        return index;
    }

    @Override
    public void countSize() {
        // TODO: 实现 TPK 瓦片计数逻辑
    }

    @Override
    public boolean isCompressed() {
        // TODO: 实现 TPK 压缩检查逻辑
        return false;
    }

    @Override
    public boolean releaseResource() {
        tileEntryIndex = null;
        if (zipFile != null) {
            try {
                zipFile.close();
            } catch (IOException e) {
                return false;
            }
        }
        return true;
    }
}
