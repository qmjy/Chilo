package io.github.qmjy.mapserver.model;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.qmjy.mapserver.spec.mapbox.TileJSONV3;
import io.github.qmjy.mapserver.spec.mapbox.VectorLayer;
import io.github.qmjy.mapserver.util.IOUtils;
import io.github.qmjy.mapserver.util.JdbcUtils;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import org.apache.commons.lang3.ArrayUtils;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.File;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

@EqualsAndHashCode(callSuper = true)
@Data
@NoArgsConstructor
public class TileOfMbtiles extends AbstractTile {

    private JdbcTemplate jdbcTemplate;

    @EqualsAndHashCode.Exclude
    private final AtomicBoolean released = new AtomicBoolean(false);

    public TileOfMbtiles(File file) {
        super(file.getAbsolutePath());
        this.fileLength = file.length();
        initJdbc(file);
        if (jdbcTemplate == null) {
            return;
        }
        try {
            if (loadMetadata()) {
                countSize();
                this.isGzip = isCompressed();
                this.valid = true;
            }
        } catch (RuntimeException e) {
            // 元数据解析失败时立即释放连接，否则 Windows 下会持续锁住这个文件
            releaseResource();
            throw e;
        }
    }

    @Override
    public boolean loadMetadata() {
        this.tileJSON = new TileJSONV3();

        try {
            List<Map<String, Object>> mapList = jdbcTemplate.queryForList("SELECT * FROM metadata");
            for (Map<String, Object> map : mapList) {
                String key = map.get("name").toString();
                String value = map.get("value").toString();
                switch (key) {
                    case "name":
                        tileJSON.setName(value);
                        break;
                    case "description":
                        tileJSON.setDescription(value);
                        break;
                    case "version":
                        tileJSON.setVersion(value);
                        break;
                    case "center":
                        Float[] array = Arrays.stream(value.split(",")).map(Float::valueOf).toArray(Float[]::new);
                        tileJSON.setCenter(ArrayUtils.toPrimitive(array));
                        break;
                    case "attribution":
                        tileJSON.setAttribution(value);
                        break;
                    case "scheme":
                        tileJSON.setScheme(value);
                        break;
                    case "minzoom":
                        tileJSON.setMinzoom(Integer.parseInt(value));
                        break;
                    case "maxzoom":
                        tileJSON.setMaxzoom(Integer.parseInt(value));
                        break;
                    case "json":
                        tileJSON.setVector_layers(convertVec(value));
                        break;
                    case "bounds":
                        Float[] floatObjArray = Arrays.stream(value.split(","))
                                .map(Float::valueOf).toArray(Float[]::new);
                        tileJSON.setBounds(ArrayUtils.toPrimitive(floatObjArray));
                        break;
                    case "format":
                        tileJSON.setFormat(value);
                        break;
                }
            }
            return true;
        } catch (DataAccessException e) {
            logger.error("Load map meta data failed: {}", filePath);
            return false;
        }
    }

    private List<VectorLayer> convertVec(String value) {
        try {
            ObjectMapper objectMapper = new ObjectMapper();
            Map<String, Object> rootMap = objectMapper.readValue(value, new TypeReference<Map<String, Object>>() {
            });
            Object layersObj = rootMap.get("vector_layers");
            // 将 vector_layers 数组转换为 List<VectorLayer>
            return objectMapper.convertValue(layersObj, new TypeReference<List<VectorLayer>>() {
                    }
            );
        } catch (Exception e) {
            logger.error("Parse vector_layers failed: {}", filePath);
            return null;
        }
    }

    @Override
    public int getTileFileType() {
        return TILE_FILE_TYPE_OF_MBTILES;
    }

    @Override
    public byte[] getTile(int zoom, int x, int y) {
        return new byte[0];
    }

    @Override
    public void countSize() {
        // Planetiler 生成的 mbtiles 用 tiles_shallow + tiles_data + VIEW tiles 去重存储，
        // 直接对视图 COUNT(*) 会连带扫描 tiles_data；从浅表计数即可且结果完全一致。
        String sql = hasTable("tiles_shallow") ? "SELECT COUNT(*) AS count FROM tiles_shallow"
                : "SELECT COUNT(*) AS count FROM tiles";
        Map<String, Object> result = jdbcTemplate.queryForMap(sql);
        tilesCount = (int) result.get("count");
    }

    private boolean hasTable(String name) {
        try {
            Integer count = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name=?", Integer.class, name);
            return count != null && count > 0;
        } catch (DataAccessException e) {
            return false;
        }
    }

    @Override
    public boolean isCompressed() {
        String sql = "SELECT tile_data FROM tiles limit 1";
        try {
            byte[] data = jdbcTemplate.queryForObject(sql, (rs, rowNum) -> rs.getBytes(1));
            if (data == null || data.length < 2) {
                return false;
            }
            return IOUtils.isGZIP(data);
        } catch (EmptyResultDataAccessException e) {
            return false;
        }
    }

    /**
     * 返回当前可用的 JdbcTemplate；若底层连接池已被外部关闭，则自动重建，
     * 避免预览请求因失效连接持续报错。
     */
    public synchronized JdbcTemplate ensureJdbcTemplate() {
        if (jdbcTemplate != null && JdbcUtils.getInstance().isUsable(jdbcTemplate)) {
            return jdbcTemplate;
        }
        JdbcTemplate previous = jdbcTemplate;
        this.jdbcTemplate = JdbcUtils.getInstance().getJdbcTemplate(filePath);
        if (previous != null) {
            JdbcUtils.getInstance().releaseJdbcTemplate(previous, filePath);
        }
        return jdbcTemplate;
    }

    @Override
    public boolean releaseResource() {
        if (!released.compareAndSet(false, true) || jdbcTemplate == null) {
            return true;
        }
        JdbcTemplate jdbc = jdbcTemplate;
        this.jdbcTemplate = null;
        try {
            //执行检查点操作，将所有WAL内容写入主数据库文件
            jdbc.execute("PRAGMA wal_checkpoint(FULL)");
        } catch (DataAccessException ignored) {
            // 只读连接或无 WAL 文件时该指令会失败，不影响释放
        }
        // 只归还自己持有的引用；若多个模型共享同一连接池，最后一个释放时才真正关闭
        JdbcUtils.getInstance().releaseJdbcTemplate(jdbc, filePath);
        return true;
    }

    private void initJdbc(File file) {
        this.jdbcTemplate = JdbcUtils.getInstance().getJdbcTemplate(file.getAbsolutePath());
    }
}
