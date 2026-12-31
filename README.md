# 青罗地图<a href="https://github.com/qmjy/Chilo/blob/main/README-en.md"><img align="right" src=".github/readme/lang-en.svg" alt="English"></a>
<!-- The language labels are images so that they can float beside the title. They float right, so they are listed in reverse display order. -->

![青罗地图](assets/logo_320x320.png)

> 出处：“青罗”化用韩愈诗句“江作青罗带，山如碧玉簪”，描绘山水之美。  
> 寓意：将蜿蜒的江河道路比作“青罗带”，非常形象地描绘了地图上的线性要素，名字清新雅致，富有艺术感。

青罗地图旨在提供地图服务能力，为私有化地图部署提供解决方案。  
项目主要支持mbtiles、tpk/tpkx、vtpk、shapefile、osm.pbf、gpkg格式的地图数据，数据主要以[OpenStreetMap](https://www.openstreetmap.org/)数据为主，项目启动后可以通过 http://localhost:10101/ 查看系统页面。

## 特性列表

|           |      mbtiles       |        tpk         |       osm.pbf       |   OSMB(geojson)    |          osm.poi          |
|:---------:|:------------------:|:------------------:|:------------------:|:------------------:|:-------------------------:|
|   底图切片    | :white_check_mark: | :white_check_mark: | :white_check_mark: |                    |                           |
|   地理逆编码   |                    |                    |                    | :white_check_mark: |                           |
|   路径规划    |                    |                    | :white_check_mark: |                    |                           |
|   POI搜索   |                   |                    |                    |                    |   :white_check_mark:      |
|   静态地图    |     :running:      |                    |                    |                    |                           |
| 行政区划（含边界） |                    |                    |                    | :white_check_mark: |                           |

1. 支持离线瓦片服务，主要用于Map服务器离线场景，也支持mvt（pbf）瓦片数据的元数据查看；
2. 支持全球行政区划级联数据查询，也支持对应行政区划边界数据查询，查询时支持国际化，支持简易地理逆编码；
3. 支持离线POI搜索能力（数据获取请访问[POI](https://github.com/qmjy/poi)）；
4. 支持静态资源HTTP服务器能力；
5. 支持工具能力：shapefile转geojson，支持mbtiles合并；
6. 支持图片像素坐标到地理经纬度坐标的地理信息校准（图片投影到地图上）；
7. 新增地图工具：获取中心点坐标，瓦片网格等；
8. 支持高德实时路况瓦片代理，可为离线底图叠加实时交通态势图层；
9. 支持osm.opf/shapefile切片mbtiels。

其他定制需求可通过提交[issue](https://github.com/qmjy/Chilo/issues)，欢迎反馈。

## 安装启动程序

假设您已经安装完成git、JDK21、Maven程序并设置好了环境变量。

```bash
git clone git@github.com:qmjy/Chilo.git
```

```bash
cd Chilo
mvn clean package
```

进入编译结果目录并启动程序

```bash
cd target
java -jar Chilo-xxx.jar --datapath="your data path"
```

数据目录也可写在 `application.yml` 的 `data-path`（或设置环境变量 `DATAPATH`）中；
`--dataPath` / `--data-path` 为兼容别名，四种写法等价。

运行测试时通过全局参数 `CHILO_DATA_PATH` 注入数据目录（未注入时依赖真实数据的集成用例会自动跳过）：

```bash
mvn test -DCHILO_DATA_PATH="your data path"
```

也可以设置环境变量 `CHILO_DATA_PATH="your data path"`，或把 `CHILO_DATA_PATH=`
写进 `src/test/resources/chilo-test.local.properties`（已被 `.gitignore`
忽略），仓库内的 `chilo-test.properties` 只是空值模板。旧参数 `datapath` 仍作为兼容别名保留。

## 资源结构

- 在运行本服务之前需要按照如下结构配置数据目录，然后通过“--datapath=xxx”的方式启动服务；
- 字体库统一放在 `data/fonts`（fonts.html 页面上传也写入该目录）；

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
├─source                     # 切片数据源目录（服务启动时与每 30 秒增量扫描）
│  ├─China.geojson           # 行政区划边界：仅由 SPI 认领建区划索引，不参与切片
│  ├─osm.pbf
│  │      Chengdu.osm.pbf     → tilesets/Chengdu.mbtiles
│  ├─shapefile
│  │      roads.shp           → tilesets/roads.mbtiles
│  │      roads.dbf / roads.shx / roads.prj
│  │      chengdu/            # 也支持一套 shapefile 一个目录，输出 tilesets/chengdu.mbtiles
│  └─gpkg
│         chengdu.gpkg        → tilesets/chengdu.mbtiles
└─tilesets                   # 瓦片服务目录，也是切片产物目录
       Chengdu.mbtiles
       Chengdu.tpk
```

## 资源

### 地图瓦片数据（mbtiles）

- 河北省-250128：https://cloud.189.cn/web/share?code=iMzYNvfiEbIb（访问码：2p84）
- 四川省-240818: https://cloud.189.cn/web/share?code=VrmEFbiQRn6n（访问码：qzv1）  
- 广西省-241025: https://cloud.189.cn/web/share?code=jERjmaNFNRVv（访问码：6ye6）  
- 中国-240127: https://cloud.189.cn/web/share?code=qaqi227NnAJj（访问码：5xyc）  

其他全球地图支持定制，需要可提交issue。

### 地图主题风格

参考：https://github.com/teamapps-org/maplibre-gl-styles

### 资源下载

数据获取可通过[issue](https://github.com/qmjy/Chilo/issues)反馈需求并留下联系方式，已经支持的数据服务地址，请参考[WIKI](https://github.com/qmjy/Chilo/wiki)介绍。


### 说明

- 支持的平台
  - 操作系统：Windows、Linux、MacOS
  - CPU架构：X86、ARM

- 瓦片切片说明：
  - 切片在独立 JVM 子进程中运行，主服务堆不受 Planetiler 内存占用影响；
  - `application.yml` 中 `tilegen.max-heap-mb`（默认 2048）限定子进程 `-Xmx`，省级以上数据若日志出现 OOM 可调大（如 4096）；`tilegen.threads` 默认最多 4 个 worker；
  - `tilegen.minzoom` / `tilegen.maxzoom` 默认 0～14，调低 maxzoom 可显著缩短切片时间并减小产物体积。

- 瓦片切片常用接口：
  - `GET /api/tilegen`（概览与任务状态）
  - `GET /api/tilegen/sources`（数据集清单）、
  - `POST /api/tilegen/scan`（立即扫描）、
  - `POST /api/tilegen/{name}?force=true`（强制重建）。

### 社交媒体
QQ群：[1005408393](https://qm.qq.com/q/12A9qSA33U)