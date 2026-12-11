# 高德实时路况瓦片代理

> 接口：`GET /api/proxy/traffictile`
> 实现：`MapServerProxyController#proxyTrafficTile`
> 配置：`ProxyTrafficProperties`（`application.yml` 的 `chilo.proxy.traffic` 节点）

## 1. 功能与数据来源

本接口把高德地图 JS API 实时交通图层 `AMap.TileLayer.Traffic` 使用的**栅格路况瓦片**转发给私有化部署的地图前端，用于在 offline mbtiles/tpk 底图之上叠加实时交通态势。它只做转发与校验，不生成、不落盘、不二次渲染瓦片。

| 参考 | 链接 |
| --- | --- |
| 官方图层教程（实时交通图层、180s 刷新、颜色含义） | <https://lbs.amap.com/api/jsapi-v2/guide/layers> |
| 官方示例「函数加载栅格图」（给出瓦片地址写法） | <https://developer.amap.com/demo/Javascript-api/example/thirdlayer/functile> |
| 图层 API 参考 | <https://lbs.amap.com/api/javascript-api/reference/layer> |
| 交通态势查询（JSON，非瓦片，需 Web 服务 Key） | <https://lbs.amap.com/api/webservice/guide/api-advanced/traffic-situation-inquiry> |

官方说明：实时交通图层「暗红色代表极度拥堵，绿色代表通畅，灰色代表路况不明」，`autoRefresh` 默认关闭，`interval` 默认 **180 秒**。

### 瓦片数据特征（2026-12-03 实测）

- 返回 **256 × 256、8 位 RGBA 的 PNG**，背景透明，透明区域表示该范围内没有路况数据；无数据的小瓦片（约 1~3 KB）是正常结果，不是错误。
- 上游地址为 `https://tm.amap.com/trafficengine/mapabc/traffictile`，响应 `Content-Type: image/png`，不返回任何缓存头。
- 有效层级 **z = 6 ~ 18**；z < 6、z ≥ 19 或 `x/y` 越出 `2^z` 网格时上游返回 404（HTML 错误页）。z=18 基本为空瓦片，实用层级建议 6~17。
- 同一瓦片连续多次请求内容略有差异，属于实时数据在刷新，**不能长期缓存**。

## 2. 上游参数语义

代理只向上游发送白名单参数 `v/t/x/y/z`：

| 参数 | 值 | 说明 |
| --- | --- | --- |
| `v` | `1.0` | 瓦片服务版本，官方示例固定值 |
| `t` | `1` 或毫秒时间戳 | 官方示例用固定值 `1`；本项目默认用时间戳穿透中间链路缓存，可用 `cache-bust: false` 改回 `t=1` |
| `x` / `y` | 瓦片列号 / 行号 | 标准 Web 墨卡托 XYZ 瓦片坐标，范围 `[0, 2^z)` |
| `z` | 瓦片层级 | 标准层级写法，本项目使用此形式 |

官方示例使用的是反向层级写法：

```js
// https://developer.amap.com/demo/Javascript-api/example/thirdlayer/functile
var a = 'https://tm.amap.com/trafficengine/mapabc/traffictile?v=1.0&t=1&zoom=' + (17 - z) + '&x=' + x + '&y=' + y;
```

即 `zoom = 17 - z`。逐级实测（z=6~18）确认两种写法取到的是同一网格的同一张瓦片，因此本项目统一用更直观的 `z`。

> ⚠️ **`key` 是上游保留参数**：上游会把 `key` 识别为高德开放平台 Key，传入非法值会直接返回 400/404。因此本接口的 `key` 是**代理自身的访问授权 Key**，仅在本地校验，**绝不转发**给高德。请勿在 `upstream-url` 中附加 `key`。

## 3. 接口定义

`GET /api/proxy/traffictile`

### 请求参数

| 参数 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `key` | string | 条件必填 | 代理授权 Key。配置 `chilo.proxy.traffic.access-key` 后必填且必须完全一致；留空配置时可省略 |
| `x` | int | 是 | 瓦片列号，`[0, 2^z)` |
| `y` | int | 是 | 瓦片行号，`[0, 2^z)` |
| `z` | int | 是 | 瓦片层级，默认允许 6~18（可配置） |

### 响应

成功时返回 `200`，`body` 为原始 PNG 字节；携带如下响应头：

| 响应头 | 示例 | 说明 |
| --- | --- | --- |
| `Content-Type` | `image/png` | 固定为 PNG |
| `Content-Length` | `45056` | 瓦片字节数 |
| `Cache-Control` | `public, max-age=120, must-revalidate` | 由 `cache-seconds` 控制，默认 120s |
| `X-Content-Type-Options` | `nosniff` | 禁止浏览器猜测 MIME |

> 不提供 `ETag` / `304`：上游多个节点返回的实时快照略有差异，内容哈希几乎不会重复，协商缓存反而会误导客户端；新鲜度完全由 `max-age` + `must-revalidate` 控制。

### 状态码

| 状态码 | 含义 | 常见原因 |
| --- | --- | --- |
| `200` | 返回 PNG 瓦片 | — |
| `400` | 参数不合法 | z 超出 `min-zoom ~ max-zoom`、`x/y` 越界或为负（旧实现的 416 已统一为 400） |
| `401` | 鉴权失败 | 已配置 `access-key` 但请求未带或带错 `key` |
| `404` | 上游无该瓦片 | 上游返回 404，或响应体为空 |
| `502` | 上游异常 | 上游非 2xx、返回 HTML 错误页伪装成 200、响应体不是 PNG、其他请求失败 |
| `503` | 代理已关闭 | `chilo.proxy.traffic.enabled=false` |
| `504` | 上游超时 | 连接/读取超过 `connect-timeout`、`read-timeout` |

所有错误响应都不带响应体，便于地图前端直接按瓦片加载失败处理。接口同时在 `springdoc-openapi` 中生成文档（服务启动后访问 `/swagger-ui.html`）。

## 4. 配置

`src/main/resources/application.yml`：

```yaml
chilo:
  proxy:
    traffic:
      enabled: true
      access-key: ""            # 留空 = 不鉴权；生产环境务必设置
      upstream-url: https://tm.amap.com/trafficengine/mapabc/traffictile
      min-zoom: 6
      max-zoom: 18
      connect-timeout: 3s
      read-timeout: 5s
      cache-seconds: 120
      cache-bust: true
      referer: https://www.amap.com/
      user-agent: Mozilla/5.0 (compatible; Chilo-MapServer/1.0; +https://github.com/qmjy/Chilo)
```

| 配置项 | 默认值 | 说明 |
| --- | --- | --- |
| `enabled` | `true` | 关闭后接口统一返回 503 |
| `access-key` | 空 | 代理鉴权 Key，本地常量时间比较；**不是高德 Key** |
| `upstream-url` | `https://tm.amap.com/trafficengine/mapabc/traffictile` | 便于切换到自建/网关地址 |
| `min-zoom` / `max-zoom` | `6` / `18` | 上游实测可用范围；超过范围直接 400，不再回源 |
| `connect-timeout` / `read-timeout` | `3s` / `5s` | 通过 `RestTemplateBuilder` 设置，全服务复用一个 `RestTemplate` |
| `cache-seconds` | `120` | 客户端缓存时长；官方图层 180s 刷新，不建议超过 180 |
| `cache-bust` | `true` | `true` 用毫秒时间戳作 `t`；`false` 用官方固定值 `t=1` |
| `referer` / `user-agent` | 见上 | 模拟浏览器/JS API 请求，可按上游策略调整 |

生产环境不要把 Key 写进仓库，用环境变量或启动参数注入：

```bash
java -jar Chilo-xxx.jar \
  --dataPath="your data path" \
  --chilo.proxy.traffic.access-key='<your-proxy-secret>'
# 或环境变量 CHILO_PROXY_TRAFFIC_ACCESS_KEY
```

## 5. 快速验证

启动服务（默认端口 `10101`）后，取成都附近的一张瓦片：

```bash
# 未配置 access-key 时
curl -v -o tile.png \
  'http://localhost:10101/api/proxy/traffictile?x=3232&y=1681&z=12'

# 已配置 access-key 时
curl -v -o tile.png \
  'http://localhost:10101/api/proxy/traffictile?key=<your-proxy-secret>&x=3232&y=1681&z=12'
```

预期：`HTTP/1.1 200`、`Content-Type: image/png`、PNG 文件头为 `89 50 4E 47 0D 0A 1A 0A`。用图片查看器打开应看到透明底上的绿色/黄色/红色路网线条。

```bash
# 直接验证上游（排查代理问题时对比用）
curl -o upstream.png -w '%{http_code} %{content_type} %{size_download}\n' \
  'https://tm.amap.com/trafficengine/mapabc/traffictile?v=1.0&t=1&x=3232&y=1681&z=12'
```

## 6. 前端接入

### MapLibre GL JS / Mapbox GL JS（栅格 source）

```js
map.addSource('amap-traffic', {
  type: 'raster',
  tiles: [
    'http://localhost:10101/api/proxy/traffictile?key=<your-proxy-secret>&x={x}&y={y}&z={z}'
  ],
  tileSize: 256,
  minzoom: 6,
  maxzoom: 18,
  // 与高德官方图层保持一致：每 180 秒刷新一次可见瓦片
});
map.addLayer({
  id: 'amap-traffic-layer',
  type: 'raster',
  source: 'amap-traffic',
  paint: { 'raster-opacity': 0.85 }
});
```

> MapLibre 的 `{x}/{y}/{z}` 占位符可以出现在 URL 的查询串中。若需强制刷新，可给 source 调用 `map.triggerRepaint()`，或在瓦片 URL 后追加一个按分钟变化的自定义参数（代理只转发白名单参数，客户端侧的附加参数仅用于绕过浏览器缓存）。

### OpenLayers

```js
import TileLayer from 'ol/layer/Tile.js';
import XYZ from 'ol/source/XYZ.js';

const traffic = new TileLayer({
  source: new XYZ({
    url: 'http://localhost:10101/api/proxy/traffictile?key=<your-proxy-secret>&x={x}&y={y}&z={z}',
    maxZoom: 18,
    minZoom: 6,
    crossOrigin: 'anonymous',
    transition: 0
  })
});
```

### Leaflet

```js
L.tileLayer(
  'http://localhost:10101/api/proxy/traffictile?key=<your-proxy-secret>&x={x}&y={y}&z={z}',
  { minZoom: 6, maxZoom: 18, tileSize: 256, opacity: 0.85 }
).addTo(map);
```

### 直接使用高德 JS API（联网场景推荐）

```js
const traffic = new AMap.TileLayer.Traffic({ autoRefresh: true, interval: 180 });
map.add(traffic);
```

只要页面本来就用高德底图，就不需要本代理；代理的价值在于**自有/离线底图由 Chilo 提供、路况由高德提供**的混合部署场景。

## 7. ⚠️ 坐标系一致性（务必确认）

高德瓦片使用 **GCJ-02（火星坐标系）**，而 Chilo 自带的离线底图资源是 **WGS84 / CGCS2000**。两者在中国大陆存在数百米量级偏移，直接叠加会出现「路况线错位到旁边街道」的现象。可选方案：

1. **底图也用 GCJ-02**：私有化部署时把底图数据统一到 GCJ-02，路况天然对齐（推荐）；
2. **转换矢量数据**：生成 MVT/GeoJSON 时用项目内的 `CoordinateTransformUtil.gps84ToGcj02(lat, lon)` 转换几何坐标；
3. **前端做瓦片偏移重采样**：对栅格路况瓦片按当地偏移量做像素级平移，精度有限、维护成本高，不建议；
4. **仅用于示意/演示**：明确告知用户图层存在偏移。

CGCS2000 与 WGS84 在实用精度上基本一致，因此二者都存在同样的偏移问题。若使用项目里 `mapbox-gl-js/cgcs2000` 那套资源，也需按上述方案处理。

## 8. 缓存、频率与合规

- 上游**不返回缓存头**，路况约 2~3 分钟更新；本代理默认给客户端 `max-age=120, must-revalidate`，并由 `t` 时间戳保证回源新鲜度。请勿把 `cache-seconds` 调到远大于 180。请求始终回源，因此瓦片数量会随可见范围线性增长，请在网关层做必要的频率限制。
- 全局 CORS 已在 `WebMvcConfig` 中放开；对外部署时请务必配置 `access-key`，并在网关层做 IP/频率限制，避免代理被当成免费高德瓦片服务滥用。
- `tm.amap.com` 是 JS API 图层内部使用的瓦片地址，**不是对外公开签约的 REST 接口**，高德可能随时调整参数或下线。生产环境的合规做法是使用官方 JS API 的 `AMap.TileLayer.Traffic`（需申请 JS API Key 与安全密钥），或采购商业授权。
- 禁止批量抓取、长期存储/转存瓦片、对外提供公开代理或转售数据，并遵守《高德地图开放平台服务协议》与调用量限制。
- 若业务需要**结构化**的路况数据（道路名、拥堵等级、车速、polyline），请改用官方 Web 服务「交通态势查询」`https://restapi.amap.com/v3/traffic/status/rectangle`（需要 Web 服务 Key、可选数字签名 `sig`，矩形对角线不超过 10 公里，约 2 分钟更新）。本接口只返回栅格瓦片，不提供 JSON 数据。

## 9. 排查表

| 现象 | 检查点 |
| --- | --- |
| 401 | `access-key` 已配置但 URL 里 `key` 缺失/不一致；Key 区分大小写与前后空格 |
| 400 | `z` 是否在 6~18；`x/y` 是否小于 `2^z` |
| 大量 404 | 地图前端层级超出上游范围，或瓦片坐标来自反向 Y 轴（TMS）网格 |
| 502 | 上游返回 HTML/被风控；用第 5 节的 curl 直接请求上游对比；检查 `referer`/`user-agent` |
| 504 | 服务器无法访问 `tm.amap.com`（出站网络/代理/防火墙），或超时配置过小 |
| 瓦片全透明 | 该区域无路况覆盖，或层级过高（z=18）；换城市中心 z=12 验证 |
| 路况与道路错位 | 见第 7 节，GCJ-02 与 WGS84/CGCS2000 未统一 |
| 路况长时间不变化 | 浏览器/CDN 缓存过久；检查 `Cache-Control`，必要时前端按 180s 刷新 source |

## 10. 本次实现修正点

| 旧实现问题 | 现在 |
| --- | --- |
| URL 写成 `...&;t=1`，参数名变成 `;t` | 用 `UriComponentsBuilder` 构造白名单参数 `v/t/x/y/z` |
| `key` 标注 `TODO KEY need to implement`，完全未使用 | 本地鉴权（常量时间比较），并明确不转发给高德 |
| 每次请求 `restTemplateBuilder.build()`，连接池反复创建 | 构造器里复用一个 `RestTemplate`，并配置连接/读取超时 |
| 仅判断 `x/y/z < 0` 就返回 416 | 完整校验层级范围与 `2^z` 网格，统一返回 400 |
| 上游 4xx/5xx 会抛异常导致 500，且可能把 HTML 错误页当 PNG 输出 | 映射 404/502/504，并校验 PNG 文件头与 `Content-Type` |
| 无任何缓存头 | `Cache-Control` + `nosniff` + `Content-Length` |
| 无 Swagger 文档 | 补全 `@Operation`、`@ApiResponses`、`@Parameter` 示例 |

单元测试：`src/test/java/io/github/qmjy/mapserver/controller/MapServerProxyControllerTest.java`（鉴权、坐标边界、URL 白名单、PNG 头校验），运行：

```bash
mvn -Dtest=MapServerProxyControllerTest test
```
