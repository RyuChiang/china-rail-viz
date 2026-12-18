# 全国多制式轨道交通融合路网分析与可视化系统 V1.0

基于 **Java 21 + Spring Boot 3 + SQLite + Vue 3 + Leaflet** 构建的全国（含港澳台）多制式轨道交通可视化与图论分析平台。

## 效果预览

![全国多制式轨道交通可视化平台预览](docs/preview.jpg)

## 目录结构

```text
rail/
├── backend/                  # Spring Boot 3 后端服务（端口 8080）
│   ├── application-local.yml # 本地天地图 Key 配置（已忽略，不入库）
│   └── src/main/resources/
│       ├── application.yml   # 主配置
│       └── schema.sql        # 核心表结构（站点/线路/运行边/换乘边/车次/经停时刻）
├── frontend/                 # Vue 3 + Vite + Leaflet 前端（端口 5173）
└── scripts/
    └── start-backend.ps1     # 局部使用 JDK 21 启动后端的脚本
```

## 本地配置与启动

### 1. 配置天地图 Key（如尚未配置）
复制 `backend/application-local.yml.example` 为 `backend/application-local.yml`，填入天地图浏览器端 `tk`：

```yaml
rail:
  map:
    tianditu-key: 你的天地图Key
```

### 2. 启动后端（无需修改系统全局 JAVA_HOME）
在项目根目录运行：

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\start-backend.ps1
```

后端启动后可访问：`http://localhost:8080/api/system/info`

### 3. 启动前端
```powershell
cd frontend
npm install
npm run dev
```

浏览器打开：`http://localhost:5173`

### 4. 可选：导入全国及港澳台全量 OSM 真实轨道与车站（Geofabrik Shapefile）
如需在地图上加载全国（含大陆、香港、澳门、台湾）所有真实铁轨走向与车站：
1. 使用内置多线程断点续传脚本下载数据包（至 `scripts/data/raw/geofabrik/`）：
   ```powershell
   # 仅下载香港与澳门（约 57 MB）
   python scripts/data/download_geofabrik.py --preset hkm
   # 下载重点省市（京津沪粤港澳苏浙川渝鄂）
   python scripts/data/download_geofabrik.py --preset core
   # 下载全部 29 个不重叠省级包（覆盖中国大陆 + 港澳）
   python scripts/data/download_geofabrik.py --preset all --workers 4
   ```
2. 运行流式解析入库脚本（将高精度轨道写入 SQLite 支持视口按需加载，并校准/入库全量车站）：
   ```powershell
   python scripts/data/import_geofabrik_shp.py
   ```
3. 启动/重启后端并刷新浏览器即可使用。
