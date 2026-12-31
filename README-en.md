# Chilo Map<a href="https://github.com/qmjy/Chilo/blob/main/README.md"><img align="right" src=".github/readme/lang-zh.svg" alt="中文"></a>
<!-- The language labels are images so that they can float beside the title. They float right, so they are listed in reverse display order. -->

![Chilo Map](assets/logo_320x320.png)

> Origin: "Qingluo" (青罗) alludes to Han Yu's poem "江作青罗带，山如碧玉簪" — "The river is like a green silk ribbon, the mountains like jade hairpins" — depicting the beauty of mountains and waters.
> Meaning: Comparing winding rivers and roads to a "green silk ribbon" vividly depicts the linear features on a map, giving the name a fresh, elegant and artistic feel.

Chilo Map aims to provide map service capabilities and solutions for private map deployments.
The project mainly supports map data in mbtiles, tpk/tpkx, vtpk, shapefile, osm.pbf and gpkg formats, primarily based on [OpenStreetMap](https://www.openstreetmap.org/) data. After startup, you can visit http://localhost:10101/ to view the system pages.

## Features

|           |      mbtiles       |        tpk         |       osm.pbf       |   OSMB(geojson)    |          osm.poi          |
|:---------:|:------------------:|:------------------:|:------------------:|:------------------:|:-------------------------:|
|   Base map tiles    | :white_check_mark: | :white_check_mark: | :white_check_mark: |                    |                           |
|   Reverse geocoding   |                    |                    |                    | :white_check_mark: |                           |
|   Route planning    |                    |                    | :white_check_mark: |                    |                           |
|  POI search   |                   |                    |                    |                    |   :white_check_mark:      |
|   Static map    |     :running:      |                    |                    |                    |                           |
| Administrative divisions (with boundaries) |                    |                    |                    | :white_check_mark: |                           |

1. Supports offline tile services, mainly for offline map server scenarios, and also supports metadata inspection of mvt (pbf) tile data;
2. Supports cascading global administrative division data queries and boundary data queries for the corresponding administrative divisions, with internationalization support and simple reverse geocoding;
3. Supports offline POI search (for data acquisition, please visit [POI](https://github.com/qmjy/poi));
4. Supports static resource HTTP server capabilities;
5. Supports tools: shapefile to geojson conversion and mbtiles merging;
6. Supports geographic calibration from image pixel coordinates to geographic latitude/longitude coordinates (projecting images onto the map);
7. New map tools: get center point coordinates, tile grid, etc.;
8. Supports Amap real-time traffic tile proxy, allowing a real-time traffic layer to be overlaid on offline base maps;
9. Supports tiling osm.pbf / shapefile into mbtiles.

For other customization requirements, please submit an [issue](https://github.com/qmjy/Chilo/issues); feedback is welcome.

## Installation and Startup

Assuming you have installed git, JDK 21 and Maven and configured the environment variables.

```bash
git clone git@github.com:qmjy/Chilo.git
```

```bash
cd Chilo
mvn clean package
```

Enter the build output directory and start the program:

```bash
cd target
java -jar Chilo-xxx.jar --datapath="your data path"
```

The data directory can also be configured as `data-path` in `application.yml` (or by setting the environment variable `DATAPATH`); `--dataPath` / `--data-path` are compatible aliases — all four forms are equivalent.

When running tests, inject the data directory via the global parameter `CHILO_DATA_PATH` (integration tests that depend on real data are skipped automatically when it is not provided):

```bash
mvn test -DCHILO_DATA_PATH="your data path"
```

You can also set the environment variable `CHILO_DATA_PATH="your data path"`, or write `CHILO_DATA_PATH=`
into `src/test/resources/chilo-test.local.properties` (which is ignored by `.gitignore`);
the repository's `chilo-test.properties` is only an empty template. The old parameter `datapath` is still kept as a compatible alias.

## Data Layout

- Before running this service, configure the data directory according to the structure below, then start the service with `--datapath=xxx`;
- Fonts are stored uniformly under `data/fonts` (uploads from the fonts.html page are also written to this directory);

```bash
data
├─fonts
│  └─Arial Regular
│         0-255.pbf
│         15616-15871.pbf
│         15872-16127.pbf
├─assets
│  ├─others
│  └─sprites
│     └─streets
│            sprite.json
│            sprite.png
│            sprite@2x.json
│            sprite@2x.png
├─styles
│      world.json
├─poi
│      xxx.osm.poi
├─source                     # Tiling source directory (incrementally scanned at startup and every 30s)
│  ├─China.geojson           # Administrative boundaries: only claimed by SPI to build the division index, not tiled
│  ├─osm.pbf
│  │      Chengdu.osm.pbf     → tilesets/Chengdu.mbtiles
│  ├─shapefile
│  │      roads.shp           → tilesets/roads.mbtiles
│  │      roads.dbf / roads.shx / roads.prj
│  │      chengdu/            # A shapefile set can also live in its own directory, outputting tilesets/chengdu.mbtiles
│  └─gpkg
│         chengdu.gpkg        → tilesets/chengdu.mbtiles
└─tilesets                   # Tile service directory and tiling output directory
       Chengdu.mbtiles
       Chengdu.tpk
```

## Resources

### Map Tile Data (mbtiles)

- Hebei Province - 250128: https://cloud.189.cn/web/share?code=iMzYNvfiEbIb (access code: 2p84)
- Sichuan Province - 240818: https://cloud.189.cn/web/share?code=VrmEFbiQRn6n (access code: qzv1)
- Guangxi Province - 241025: https://cloud.189.cn/web/share?code=jERjmaNFNRVv (access code: 6ye6)
- China - 240127: https://cloud.189.cn/web/share?code=qaqi227NnAJj (access code: 5xyc)

Other global maps can be customized; submit an issue if needed.

### Map Theme Styles

Reference: https://github.com/teamapps-org/maplibre-gl-styles

### Resource Download

For data acquisition, you can submit an [issue](https://github.com/qmjy/Chilo/issues) with your requirements and contact information. For already supported data service addresses, please refer to the [WIKI](https://github.com/qmjy/Chilo/wiki).

### Notes

- Supported platforms
  - Operating systems: Windows, Linux, macOS
  - CPU architectures: X86, ARM

- Tiling notes:
  - Tiling runs in an independent JVM child process, so the main service heap is not affected by Planetiler memory usage;
  - `tilegen.max-heap-mb` in `application.yml` (default 2048) sets the child process `-Xmx`; if OOM appears in logs for province-level or larger data, increase it (e.g. 4096); `tilegen.threads` defaults to at most 4 workers;
  - `tilegen.minzoom` / `tilegen.maxzoom` default to 0–14; lowering maxzoom significantly shortens tiling time and reduces output size.

- Common tiling APIs:
  - `GET /api/tilegen` (overview and task status)
  - `GET /api/tilegen/sources` (dataset list)
  - `POST /api/tilegen/scan` (scan immediately)
  - `POST /api/tilegen/{name}?force=true` (force rebuild)

### Social Media

QQ Group: [1005408393](https://qm.qq.com/q/12A9qSA33U)
