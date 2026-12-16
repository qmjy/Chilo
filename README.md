# 青罗地图

![青罗地图](assets/logo_320x320.png)

> 出处：“青罗”化用韩愈诗句“江作青罗带，山如碧玉簪”，描绘山水之美。  
> 寓意：将蜿蜒的江河道路比作“青罗带”，非常形象地描绘了地图上的线性要素，名字清新雅致，富有艺术感。

青罗地图旨在提供地图服务能力，为私有化地图部署提供解决方案。  
项目主要支持mbtiles、tpk/tpkx、vtpk格式的地图数据，项目启动后可以通过 http://localhost:10101/ 查看系统页面。

## 特性列表

|           |      mbtiles       |        tpk         |       osm.pbf       |   OSMB(geojson)    |          osm.poi          |
|:---------:|:------------------:|:------------------:|:------------------:|:------------------:|:-------------------------:|
|   底图切片    | :white_check_mark: | :white_check_mark: |                    |                    |                           |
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

运行测试时同样用 `--datapath` 注入数据目录（未注入时依赖真实数据的集成用例会自动跳过）：

```bash
mvn test -Ddatapath="your data path"
```

也可以把 `datapath=` 写进 `src/test/resources/chilo-test.local.properties`（已被 `.gitignore`
忽略），仓库内的 `chilo-test.properties` 只是空值模板。

## 资源结构

> 本项目自带了WGS84(WKID=4326)、CGCS2000(WKID=4490)坐标系的Mapbox资源文件。

- 行政区划服务需提供 GeoJSON 资源（`OSMB` 目录），也支持放在 `geojson` 目录；
  `.geojson` 按后缀识别，`.json` 按 RFC 7946 顶层 `type` 嗅探识别，普通 JSON 不会被误登记为数据源；
  OSM-Boundaries 输出的 `osm_id` / `admin_level` / `parents` 用于构建区划层级树，父级要素缺失时
  只跳过该链路、不会中断服务启动；SPI 工厂会把要素归一到同一套 GeoTools `SimpleFeatureType`，
  保证属性或几何类型逐要素变化时不会丢失后续要素。`OsmbGeoJsonLoadingTest` 为上述链路的看护用例；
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
├─osm.pbf
│      Chengdu.osm.pbf
├─gpkg
│      chengdu.gpkg
├─tilesets
│      Chengdu.mbtiles
│      Chengdu.tpk
├─geojson
│      points.geojson
└─OSMB
       China.geojson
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

> 当前项目已经整合部分主题样式到地图预览界面，可按需查看。
> tpk / tpkx / vtpk 依据 [Esri/tile-package-spec](https://github.com/Esri/tile-package-spec) 与 [Esri/raster-tiles-compactcache](https://github.com/Esri/raster-tiles-compactcache) 开放规范解析，
> 使用 JDK zip + GeoTools 读取 conf.xml / root.json 与 Compact Cache V1/V2 bundle，坐标系换算由 GeoTools 完成，支持X86和ARM架构。


### 资源下载

数据获取可通过[issue](https://github.com/qmjy/Chilo/issues)反馈需求并留下联系方式，已经支持的数据服务地址，请参考[WIKI](https://github.com/qmjy/Chilo/wiki)介绍。

### 社交媒体
QQ群：[1005408393](https://qm.qq.com/q/12A9qSA33U)