package io.github.qmjy.mapserver.service.impl;

import org.locationtech.jts.geom.Geometry;

import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

class TileSplitServiceImplTest {
//    /**
//     * 主函数     *
//     * @param args 命令行参数: GeoJSON文件路径 输出目录 缩放级别(可选，多个用逗号分隔)
//     */
//    public void main(String[] args) {
//        TileSplitServiceImpl tileSplitService = new TileSplitServiceImpl();
//
//        if (args.length < 2) {
//            System.out.println("Usage: java GeoJsonToMvtTiler <geojson-file> <output-dir> [zoom-levels]");
//            System.out.println("Example: java GeoJsonToMvtTiler input.geojson ./tiles 10,12,14");
//            System.exit(1);
//        }
//
//        String geojsonPath = args[0];
//        String outputDir = args[1];
//        Set<Integer> zoomLevels = new HashSet<>();
//
//        if (args.length > 2) {
//            String[] string = args[2].split(",");
//            for (String zoomStr : string) {
//                try {
//                    zoomLevels.add(Integer.parseInt(zoomStr.trim()));
//                } catch (NumberFormatException e) {
//                    System.err.println("Invalid zoom level: " + zoomStr);
//                }
//            }
//        } else {
//            zoomLevels.add(10);
//            zoomLevels.add(12);
//            zoomLevels.add(14);
//        }
//
//        try {
//            System.out.println("Reading GeoJSON file: " + geojsonPath);
//            Map<String, List<Geometry>> geometryMap = tileSplitService.readGeoJson(geojsonPath, "type");
//            System.out.println("Read layers of " + geometryMap.size());
//
//            for (int zoom : zoomLevels) {
//                System.out.println("Generating tiles for zoom level: " + zoom);
//                tileSplitService.generateTilesForZoom(geometryMap, outputDir, zoom);
//            }
//
//            System.out.println("Tile generation completed successfully!");
//
//        } catch (IOException e) {
//            System.err.println("Error processing files: " + e.getMessage());
//        } catch (Exception e) {
//            throw new RuntimeException(e);
//        }
//    }
}