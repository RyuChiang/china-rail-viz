@echo off
chcp 65001 >nul
setlocal
cd /d "%~dp0"

echo ============================================================
echo   全国轨道交通 OSM 数据一键精准下载与入库工具
echo ============================================================
echo.
echo [提示] 已启用远程 ZIP 分片精准下载（HTTP Range），仅提取铁路与车站，
echo        全国 29 省合计仅消耗约 30~60 MB 流量（节省约 99%% 流量）。
echo [提示] 已下载的省份会自动跳过，可随时运行。
echo.
echo   [1] 下载核心 9 省市（京津冀/长三角/粤港澳/川渝/湖北/陕西）
echo   [2] 下载全部 29 省包（覆盖全部中国大陆 + 港澳）
echo   [3] 仅将当前已下载的压缩包导入数据库（不下载）
echo   [0] 退出
echo.
set /p choice=请输入选项编号并回车 [1/2/3/0]: 

if "%choice%"=="1" goto core
if "%choice%"=="2" goto all
if "%choice%"=="3" goto import_only
if "%choice%"=="0" exit /b 0
echo 无效选项，已退出。
pause
exit /b 1

:core
echo.
echo [开始] 正在精准下载核心 9 省市（4 线程并发）...
python scripts\data\download_geofabrik.py --preset core --workers 4
goto ask_import

:all
echo.
echo [开始] 正在精准下载全部 29 个省级包（4 线程并发）...
python scripts\data\download_geofabrik.py --preset all --workers 4
goto ask_import

:ask_import
echo.
set /p do_import=下载阶段结束，是否立即导入数据库 rail.db？[Y/N]: 
if /i "%do_import%"=="Y" goto import_only
echo 已跳过导入，后续可随时双击本脚本选 [3] 导入。
pause
exit /b 0

:import_only
echo.
echo [开始] 正在解析压缩包并写入 backend\data\rail.db ...
python scripts\data\import_geofabrik_shp.py
echo.
echo [完成] 如后端正在运行，请重启后端后刷新浏览器即可看到最新路网与车站！
pause
exit /b 0
