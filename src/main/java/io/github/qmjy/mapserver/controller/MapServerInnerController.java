package io.github.qmjy.mapserver.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.qmjy.mapserver.config.AppConfig;
import io.github.qmjy.mapserver.util.ResponseMapUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;

/**
 * 系统内部REST接口
 */
@RestController
@RequestMapping("/inner")
public class MapServerInnerController {
    private final Logger logger = LoggerFactory.getLogger(MapServerInnerController.class);
    private final AppConfig appConfig;

    public MapServerInnerController(AppConfig appConfig) {
        this.appConfig = appConfig;
    }

    @PostMapping("/geojson/upload")
    public ResponseEntity<Map<String, Object>> uploadGeoJson(@RequestParam("file") MultipartFile file) {
        if (file.isEmpty()) {
            return ResponseEntity.badRequest().body(ResponseMapUtil.nok(ResponseMapUtil.STATUS_PARAM_CONFIG_ERROR_API, "文件为空"));
        }
        String originalFilename = file.getOriginalFilename();
        if (originalFilename == null || (!originalFilename.endsWith(".geojson") && !originalFilename.endsWith(".json"))) {
            return ResponseEntity.badRequest().body(ResponseMapUtil.nok(ResponseMapUtil.STATUS_PARAM_CONFIG_ERROR_API, "仅支持.geojson或.json文件"));
        }

        try {
            String dataPath = appConfig.getDataPath();
            Path tempDir = Paths.get(dataPath, "temp");
            Files.createDirectories(tempDir);

            String fileName = System.currentTimeMillis() + "_" + originalFilename;
            Path targetPath = tempDir.resolve(fileName);
            file.transferTo(targetPath.toFile());

            ObjectMapper objectMapper = new ObjectMapper();
            JsonNode rootNode = objectMapper.readTree(targetPath.toFile());
            JsonNode featuresNode = rootNode.get("features");

            Set<String> propertyKeys = new LinkedHashSet<>();
            int featureCount = 0;
            if (featuresNode != null && featuresNode.isArray()) {
                featureCount = featuresNode.size();
                for (JsonNode feature : featuresNode) {
                    JsonNode properties = feature.get("properties");
                    if (properties != null && properties.isObject()) {
                        Iterator<String> fieldNames = properties.fieldNames();
                        while (fieldNames.hasNext()) {
                            propertyKeys.add(fieldNames.next());
                        }
                    }
                }
            }

            Map<String, Object> data = new HashMap<>();
            data.put("fileName", fileName);
            data.put("filePath", targetPath.toString());
            data.put("featureCount", featureCount);
            data.put("properties", new ArrayList<>(propertyKeys));

            return ResponseEntity.ok().body(ResponseMapUtil.ok(data));
        } catch (IOException e) {
            logger.error("上传GeoJSON文件处理失败", e);
            return ResponseEntity.internalServerError().body(ResponseMapUtil.nok(ResponseMapUtil.STATUS_OTHERS, "文件处理失败: " + e.getMessage()));
        }
    }
}
