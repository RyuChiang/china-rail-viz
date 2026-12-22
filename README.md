# 全国多制式轨道交通融合路网分析与可视化系统

基于 **Java 21 + Spring Boot 3 + SQLite + Vue 3 + Leaflet + ECharts** 构建的多制式轨道交通可视化与图论分析平台，覆盖**中国大陆、香港、澳门、台湾及老挝（中老铁路）**真实轨道几何与全量列车时刻表。

---

## 核心特性

- **全量真实轨交底网（48 万+ OSM 轨道段 / 1.8 万+ 车站）**
  - 按区域独立制式体系：`中国大陆（国铁高铁 / 国铁 / 城际 / 地铁 / 轻轨）`、`中国香港（广深港高铁 / 港铁 / 港铁轻铁）`、`中国澳门（澳门轻轨）`、`中国台湾（台湾高铁 / 台铁 / 林铁与观光铁道 / 捷运 / 轻轨）`、`老挝（中老铁路）`。
  - 默认采用**天地图黑白地形无路网底图（`ter_w + cta_w`）**，仅保留地形地貌与城市/乡镇地名，消除道路干扰；支持切换矢量与卫星影像。
  - 自研单 `<canvas>` 高性能渲染器，支持缩放分级（LOD）站名与线路胶囊标签、**桥梁翼墙（`>—<`）与隧道点虚线**制图、以及全国约 50 座城市地铁官方线路配色。
- **全量真实时刻表与 98.1% 真实贴轨（13,301 趟车 / 13.4 万+ 经停）**
  - 集成中国国铁（含 2026 新规 `G/D/C/S/Z/N/V/Y` 与跨境香港/中老车次）、台铁（TRA）与台湾高铁（THSR）。
  - 基于本地 OSM 轨道图离线加权 A* 预计算相邻站间路径，`98.1%` 车次与换乘路线精确贴合真实铁轨走向。
- **6 大核心交互工作台 + AI 路网助手（Agent 双模式）**
  1. **车次 / 站点双向检索**：支持按车型、区域、制式筛选，展示准确筛选总数、经停时刻表与 301 条真实近邻跨制式换乘接驳。
  2. **联合换乘规划**：基于内存时刻表引擎毫秒级计算直达、1～2 次换乘与同城换乘方案，地图分段异色贴轨高亮。
  3. **等时圈可达性分析**：单源 Dijkstra 计算 `1h / 2h / 4h / 6h / 8h` 可达范围，支持极坐标平滑范围面绘制与**双城辐射圈对比**。
  4. **路网枢纽拓扑评估 & 中断仿真**：结合车次频次、度中心性与 Brandes 介数中心性输出核心枢纽气泡热力图；支持封锁任意枢纽统计波及车次并对比绕行替代路径。
  5. **列车运行图（马兰图）& 海拔桥隧纵剖面仪**：底部宽屏工程抽屉支持绘制经典走廊可缩放斜线运行图并自动检测**快车越行慢车**事件；基于全球 Terrarium DEM 瓦片与 15.6 万段真实桥隧数据，双线呈现“山体自然海拔 + 铁轨穿山跨谷轨面坡度”、桥隧比与地图/剖面双向联动定位标点。
  6. **数据管理 & ECharts 统计看板**：展示最繁忙车站 Top10、车型结构环形图、各制式轨道与桥隧里程统计，并支持按区域导出站点 CSV。
  7. **AI 路网助手（LLM Function Calling + 本地规则双模式）**：右下角悬浮对话窗，接入 7 个真实后端分析工具（车次时刻表、海拔桥隧剖面、列车运行图、联合换乘、等时圈、枢纽排行、中断仿真），支持用自然语言直接操控地图与图表；兼容任意 OpenAI 格式免费接口（如智谱 `glm-4-flash`、硅基流动、本地 Ollama），无 Key 时自动降级为本地规则意图解析。

---

## 效果预览

### 1. 联合换乘规划（分段贴轨高亮）
![联合换乘规划](docs/preview-transfer.jpg)

### 2. 高铁 / 轨交等时圈可达性分析（平滑范围面）
![等时圈可达性分析](docs/preview-isochrone.jpg)

### 3. 路网枢纽拓扑评估（Brandes 介数中心性气泡图）
![路网枢纽拓扑评估](docs/preview-topology.jpg)

### 4. 枢纽中断仿真与绕行对比
![枢纽中断仿真](docs/preview-disrupt.jpg)

### 5. 列车运行图（马兰图与快慢车越行分析）
![列车运行图](docs/preview-marey.jpg)

### 6. 海拔地形与桥隧超级工程纵剖面（西成高铁穿秦岭）
![海拔地形与桥隧纵剖面](docs/preview-profile.jpg)

### 7. ECharts 路网统计看板与全国底网总览
<table>
  <tr>
    <td width="35%"><img src="docs/preview-dashboard.png" alt="ECharts 统计看板" /></td>
    <td width="65%"><img src="docs/preview.jpg" alt="全国多制式轨交底网预览" /></td>
  </tr>
</table>

### 8. AI 路网助手（LLM Function Calling 联动地图与图表）
<table>
  <tr>
    <td width="50%"><img src="docs/preview-ai-isochrone.jpg" alt="AI 联动等时圈分析" /><br/><em>自然语言生成邓州东站 4h 等时圈（280 站 / 30 城）</em></td>
    <td width="50%"><img src="docs/preview-ai-profile.jpg" alt="AI 联动海拔桥隧纵剖面" /><br/><em>一句“Z21 海拔剖面”展开青藏铁路纵剖面（最高 5070m）</em></td>
  </tr>
  <tr>
    <td width="50%"><img src="docs/preview-ai-transfer.jpg" alt="AI 联动联合换乘规划" /><br/><em>成都东 → 上海虹桥换乘规划与贴轨高亮</em></td>
    <td width="50%"><img src="docs/preview-ai-disrupt.jpg" alt="AI 联动枢纽中断仿真" /><br/><em>模拟封锁郑州东站（波及 771 趟车 / 665 座关联站）</em></td>
  </tr>
</table>

---

## 目录结构

```text
rail/
├── backend/                          # Spring Boot 3 后端服务（端口 8080）
│   ├── application-local.yml         # 本地天地图 Key 配置（已忽略，不入库）
│   └── src/main/
│       ├── java/com/rail/
│       │   ├── controller/           # 地图底网、检索、换乘/等时圈/拓扑、统计看板接口
│       │   └── service/              # 内存图引擎、换乘、等时圈、Brandes 拓扑与看板聚合
│       └── resources/
│           ├── application.yml       # 主配置（启用 Gzip）
│           └── schema.sql            # 核心 8 张表结构
├── frontend/                         # Vue 3 + Vite + Leaflet + ECharts 前端（端口 5173）
│   └── src/
│       ├── components/               # RailMap / Sidebar / Transfer / Isochrone / Topology / Engineering / Dashboard
│       └── utils/                    # canvasRailLayer / isochroneHull / subwayColors / railLabels
├── docs/                             # 效果预览截图
└── scripts/
    ├── start-backend.ps1             # 局部使用 JDK 21 启动后端
    └── data/                         # 数据下载、OSM 入库、时刻表导入、离线 A* 贴轨与换乘边重建
```

---

## 本地配置与启动

### 1. 配置天地图 Key（及可选的 AI 模型 Key）
复制 `backend/application-local.yml.example` 为 `backend/application-local.yml`，填入天地图浏览器端 `tk`；如需启用云端 LLM 对话（兼容任意 OpenAI 格式接口，推荐智谱免费模型 `glm-4-flash`），可一并填写 `rail.ai`（留空则自动启用本地规则意图解析）：

```yaml
rail:
  map:
    tianditu-key: 你的天地图Key
  ai:
    base-url: "https://open.bigmodel.cn/api/paas/v4"
    api-key: ""
    model: "glm-4-flash"
    timeout-sec: 60
```

### 2. 启动后端（局部指定 JDK 21，不修改系统环境变量）
```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\start-backend.ps1
```

### 3. 启动前端
```powershell
cd frontend
npm install
npm run dev
```

浏览器访问：`http://localhost:5173`

---

## 数据采集与重建脚本（可选）

仓库不包含体积较大的 SQLite 数据库与 GeoJSON 缓存文件，可通过内置纯 Python 标准库脚本一键重建全量数据：

```powershell
# 1. 下载全国（含港澳台、老挝）Geofabrik OSM 铁路与车站数据包（HTTP Range 局部拉取，省流量）
python scripts/data/download_geofabrik.py --preset all --workers 4
python scripts/data/download_geofabrik.py --regions laos

# 2. 流式解析入库高精度轨道、桥隧标记与全量车站，生成全国干线 GeoJSON
python scripts/data/import_geofabrik_shp.py

# 3. 导入国铁 GTFS + 台铁 ODS + 台湾高铁全量真实时刻表
python scripts/data/import_timetables.py

# 4. 离线基于本地 OSM 轨道图执行加权 A*，生成相邻停站贴轨缓存
python scripts/data/build_train_routes.py

# 5. 基于全量真实站点坐标重建近邻跨制式换乘边（600m 内地铁/轻轨/捷运/口岸接驳）
python scripts/data/rebuild_transfer_edges.py
```
