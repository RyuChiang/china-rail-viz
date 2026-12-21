<template>
  <aside class="sidebar" :class="{ collapsed }">
    <button
      class="collapse-btn"
      :title="collapsed ? '展开工作台' : '收起工作台'"
      @click="$emit('toggle-collapse')"
    >
      {{ collapsed ? '▶' : '◀' }}
    </button>

    <div v-if="!collapsed" class="sidebar-inner">
      <header class="sidebar-header">
        <div class="app-title">全国多制式轨道交通可视化平台</div>
        <div class="app-subtitle">含中国大陆、香港、澳门、台湾融合路网 · {{ systemInfo.version }}</div>
      </header>

      <!-- 5 大核心功能 Tab -->
      <nav class="tab-bar">
        <button
          v-for="tab in tabs"
          :key="tab.id"
          :class="['tab-btn', { active: activeTab === tab.id }]"
          @click="activeTab = tab.id"
        >
          {{ tab.label }}
        </button>
      </nav>

      <!-- Tab 内容区 -->
      <section class="tab-content">
        <!-- 1. 车次/站点双向检索 -->
        <div v-if="activeTab === 'search'" class="search-panel">
          <div class="sub-switch">
            <button
              :class="['sub-btn', { active: activeSearchMode === 'train' }]"
              @click="$emit('update:active-search-mode', 'train')"
            >
              搜车次 / 时刻表
            </button>
            <button
              :class="['sub-btn', { active: activeSearchMode === 'station' }]"
              @click="$emit('update:active-search-mode', 'station')"
            >
              搜站点 / 接驳反查
            </button>
          </div>

          <!-- 1A. 车次检索 -->
          <template v-if="activeSearchMode === 'train'">
            <div class="search-box">
              <input
                v-model="trainKeyword"
                class="search-input"
                placeholder="输入车次或站名（如 G1、Z21、N48、V3、TRA-408）"
                @keyup.enter="loadTrains"
              />
              <button class="search-go" @click="loadTrains">检索</button>
            </div>

            <div class="chip-row">
              <button
                v-for="t in trainTypes"
                :key="t.value"
                :class="['chip-btn', { active: selectedTrainType === t.value }]"
                @click="selectTrainTypeFilter(t.value)"
              >
                {{ t.label }}
              </button>
            </div>

            <!-- 车次详情与经停时刻表 -->
            <div v-if="selectedTrain" class="detail-card">
              <div class="detail-header">
                <div>
                  <span class="badge">{{ selectedTrain.trainNo }}</span>
                  <span class="detail-route">
                    {{ selectedTrain.originStationName }} → {{ selectedTrain.destStationName }}
                  </span>
                </div>
                <button class="mini-btn" @click="$emit('clear-highlight')">返回列表</button>
              </div>
              <div class="detail-meta">
                <span>全程 {{ selectedTrain.totalDistanceKm }} km</span>
                <span>历时 {{ formatDuration(selectedTrain.totalDurationMin) }}</span>
                <span>经停 {{ selectedTrain.stops?.length || 0 }} 站</span>
              </div>
              <button class="profile-jump-btn" @click="jumpToTrainProfile(selectedTrain.trainNo)">
                ⛰ 查看海拔地形 &amp; 桥隧工程纵剖面
              </button>
              <div class="stop-table-wrap">
                <table class="stop-table">
                  <thead>
                    <tr>
                      <th>序</th>
                      <th>站名</th>
                      <th>到/发</th>
                      <th>停</th>
                      <th>里程</th>
                    </tr>
                  </thead>
                  <tbody>
                    <tr
                      v-for="s in selectedTrain.stops"
                      :key="s.stopSeq"
                      class="clickable-row"
                      @click="$emit('select-station', s.stationId)"
                    >
                      <td>{{ s.stopSeq }}</td>
                      <td>{{ s.stationName }}</td>
                      <td>{{ s.arriveTime }} / {{ s.departTime }}</td>
                      <td>{{ s.stayMin }}m</td>
                      <td>{{ s.mileageKm }}</td>
                    </tr>
                  </tbody>
                </table>
              </div>
            </div>

            <!-- 车次搜索结果列表 -->
            <div v-else class="result-list">
              <div v-if="trainLoading" class="empty-tip">正在检索车次...</div>
              <div v-else-if="trainList.length === 0" class="empty-tip">未找到匹配车次</div>
              <div v-if="!trainLoading && trainTotal > 0" class="limit-tip">
                <template v-if="trainTotal > trainList.length">
                  共 {{ trainTotal }} 趟，当前显示前 {{ trainList.length }} 趟（输入车次或站名可精准检索）
                </template>
                <template v-else>
                  共 {{ trainTotal }} 趟匹配车次
                </template>
              </div>
              <div
                v-for="item in trainList"
                :key="item.id"
                class="result-item"
                @click="$emit('select-train', item.trainNo)"
              >
                <div class="item-top">
                  <span class="badge">{{ item.trainNo }}</span>
                  <span class="item-title">{{ item.originStationName }} → {{ item.destStationName }}</span>
                </div>
                <div class="item-sub">
                  <span>{{ formatDuration(item.totalDurationMin) }}</span>
                  <span>{{ item.totalDistanceKm }} km</span>
                  <span>{{ regionLabel(item.regionType) }}</span>
                </div>
              </div>
            </div>
          </template>

          <!-- 1B. 站点反查 -->
          <template v-else>
            <div class="search-box">
              <input
                v-model="stationKeyword"
                class="search-input"
                placeholder="输入站名或城市（如 西九龙、台北、横琴）"
                @keyup.enter="loadStations"
              />
              <button class="search-go" @click="loadStations">检索</button>
            </div>

            <div class="chip-row">
              <button
                v-for="r in stationRegions"
                :key="r.value"
                :class="['chip-btn', { active: selectedStationRegion === r.value }]"
                @click="selectStationRegionFilter(r.value)"
              >
                {{ r.label }}
              </button>
            </div>

            <div class="chip-row">
              <button
                v-for="m in stationModes"
                :key="m.value"
                :class="['chip-btn', { active: selectedStationMode === m.value }]"
                @click="selectStationModeFilter(m.value)"
              >
                {{ m.label }}
              </button>
            </div>

            <!-- 站点详情 -->
            <div v-if="selectedStation" class="detail-card">
              <div class="detail-header">
                <div>
                  <div class="detail-title">{{ selectedStation.name }}</div>
                  <div class="detail-sub">
                    {{ selectedStation.province }} · {{ selectedStation.city }} ·
                    {{ getStationDisplaySystem(selectedStation) }}
                  </div>
                </div>
                <button class="mini-btn" @click="$emit('clear-highlight')">返回列表</button>
              </div>

              <div class="section-block">
                <div class="section-label">所属线路（{{ selectedStation.lines?.length || 0 }}）</div>
                <div class="tag-wrap">
                  <span
                    v-for="ln in selectedStation.lines"
                    :key="ln.id"
                    class="line-tag"
                    :style="{ borderColor: ln.color || '#38bdf8' }"
                  >
                    {{ ln.name }}
                  </span>
                </div>
              </div>

              <div class="section-block">
                <div class="section-label">
                  跨制式/枢纽换乘接驳（{{ selectedStation.transfers?.length || 0 }}）
                </div>
                <div v-if="!selectedStation.transfers?.length" class="empty-mini">暂无跨制式换乘边</div>
                <div
                  v-for="tr in selectedStation.transfers"
                  :key="tr.id"
                  class="transfer-item"
                  @click="$emit('select-station', tr.targetStationId)"
                >
                  <div class="tr-main">
                    <span>↔ {{ tr.targetStationName }}</span>
                    <span class="tr-time">约 {{ tr.transferMin }} 分钟</span>
                  </div>
                  <div class="tr-note">{{ tr.note }}（{{ tr.walkDistanceM }}m）</div>
                </div>
              </div>

              <div class="section-block">
                <div class="section-label">经停列车（{{ selectedStation.trains?.length || 0 }}）</div>
                <div v-if="!selectedStation.trains?.length" class="empty-mini">
                  城市轨交站暂无国铁车次经停
                </div>
                <div
                  v-for="t in selectedStation.trains"
                  :key="t.id"
                  class="train-mini-item"
                  @click="$emit('select-train', t.trainNo)"
                >
                  <span class="badge">{{ t.trainNo }}</span>
                  <span class="tr-route">{{ t.originStationName }} → {{ t.destStationName }}</span>
                  <span class="tr-clock">{{ t.departTime }}</span>
                </div>
              </div>
            </div>

            <!-- 站点搜索列表 -->
            <div v-else class="result-list">
              <div v-if="stationLoading" class="empty-tip">正在检索站点...</div>
              <div v-else-if="stationList.length === 0" class="empty-tip">未找到匹配站点</div>
              <div v-if="!stationLoading && stationTotal > 0" class="limit-tip">
                <template v-if="stationTotal > stationList.length">
                  共 {{ stationTotal }} 座，当前显示前 {{ stationList.length }} 座
                </template>
                <template v-else>
                  共 {{ stationTotal }} 座匹配站点
                </template>
              </div>
              <div
                v-for="st in stationList"
                :key="st.id"
                class="result-item"
                @click="$emit('select-station', st.id)"
              >
                <div class="item-top">
                  <span class="item-title">{{ st.name }}</span>
                  <span class="mode-pill">
                    {{ getStationDisplaySystem(st) }}
                  </span>
                </div>
                <div class="item-sub">
                  <span>{{ st.province }} · {{ st.city }}</span>
                  <span>{{ regionLabel(st.regionType) }}</span>
                </div>
              </div>
            </div>
          </template>
        </div>

        <!-- 2. 联合换乘规划 -->
        <TransferPanel
          v-else-if="activeTab === 'transfer'"
          @select-plan="$emit('select-transfer-plan', $event)"
          @clear-highlight="$emit('clear-highlight')"
        />

        <!-- 3. 等时圈可达性分析 -->
        <IsochronePanel
          v-else-if="activeTab === 'isochrone'"
          @update-isochrone="$emit('update-isochrone', $event)"
          @focus-station="$emit('focus-point', $event)"
          @clear-highlight="$emit('clear-highlight')"
        />

        <!-- 4. 拓扑与中断仿真 -->
        <TopologyPanel
          v-else-if="activeTab === 'topology'"
          @update-topology="$emit('update-topology', $event)"
          @focus-point="$emit('focus-point', $event)"
          @clear-highlight="$emit('clear-highlight')"
        />

        <!-- 5. 列车运行图（马兰图）与海拔桥隧纵剖面 -->
        <EngineeringPanel
          v-else-if="activeTab === 'engineering'"
          :external-profile-train-no="internalProfileTrain"
          @update-marey="$emit('update-marey', $event)"
          @update-profile="$emit('update-profile', $event)"
          @select-train="$emit('select-train', $event)"
          @focus-point="$emit('focus-point', $event)"
        />

        <!-- 6. 数据管理与 ECharts 统计看板 -->
        <DashboardPanel v-else :stats="systemInfo.stats" />
      </section>

      <!-- 底部后端状态 -->
      <footer class="sidebar-footer">
        <div class="conn-row">
          <span class="status-dot" :class="backendOnline ? 'ok' : 'err'"></span>
          <span>{{ backendOnline ? 'Spring Boot 后端联通正常' : '后端未连接（请启动 8080 端口）' }}</span>
          <button class="refresh-btn" @click="$emit('refresh-status')">刷新</button>
        </div>
        <div class="meta-row">
          <span>数据库：{{ systemInfo.database }}</span>
          <span>天地图：{{ systemInfo.tiandituConfigured ? '已配置' : '未配置' }}</span>
        </div>
      </footer>
    </div>
  </aside>
</template>

<script setup>
import { computed, onMounted, ref, watch } from 'vue'
import { searchStations, searchTrains } from '../api/railApi'
import TransferPanel from './TransferPanel.vue'
import IsochronePanel from './IsochronePanel.vue'
import TopologyPanel from './TopologyPanel.vue'
import EngineeringPanel from './EngineeringPanel.vue'
import DashboardPanel from './DashboardPanel.vue'
import {
  getRegionLabel,
  getStationDisplaySystem,
  getStationFilterModes
} from '../utils/railLabels'

const props = defineProps({
  collapsed: { type: Boolean, default: false },
  backendOnline: { type: Boolean, default: false },
  systemInfo: { type: Object, required: true },
  selectedTrain: { type: Object, default: null },
  selectedStation: { type: Object, default: null },
  activeSearchMode: { type: String, default: 'train' }
})

const emit = defineEmits([
  'toggle-collapse',
  'refresh-status',
  'select-train',
  'select-station',
  'select-transfer-plan',
  'update-isochrone',
  'update-topology',
  'update-marey',
  'update-profile',
  'focus-point',
  'clear-highlight',
  'update:active-search-mode'
])

const activeTab = ref('search')
const internalProfileTrain = ref('')

const tabs = [
  { id: 'search', label: '车次/站点' },
  { id: 'transfer', label: '联合换乘' },
  { id: 'isochrone', label: '等时圈' },
  { id: 'topology', label: '拓扑仿真' },
  { id: 'engineering', label: '运行图/剖面' },
  { id: 'manage', label: '数据管理' }
]

const trainKeyword = ref('')
const selectedTrainType = ref('')
const trainList = ref([])
const trainTotal = ref(0)
const trainLoading = ref(false)

const stationKeyword = ref('')
const selectedStationRegion = ref('')
const selectedStationMode = ref('')
const stationList = ref([])
const stationTotal = ref(0)
const stationLoading = ref(false)

const stationRegions = [
  { label: '全部区域', value: '' },
  { label: '大陆', value: 'MAINLAND' },
  { label: '香港', value: 'HK' },
  { label: '澳门', value: 'MO' },
  { label: '台湾', value: 'TW' },
  { label: '老挝', value: 'LA' }
]

const stationModes = computed(() => getStationFilterModes(selectedStationRegion.value))

const trainTypes = [
  { label: '全部', value: '' },
  { label: 'G高铁', value: 'G,X' },
  { label: 'D动车', value: 'D' },
  { label: 'C/S城际', value: 'C,S' },
  { label: 'Z/N/V普速', value: 'Z,N,V,T,K,Y,P' },
  { label: '台铁', value: 'TRA' },
  { label: '台湾高铁', value: 'THSR' }
]

function regionLabel(reg) {
  return getRegionLabel(reg)
}

function formatDuration(minutes) {
  const m = Number(minutes || 0)
  const h = Math.floor(m / 60)
  const rem = m % 60
  return h > 0 ? `${h}h${rem}m` : `${rem}m`
}

async function loadTrains() {
  trainLoading.value = true
  try {
    const res = await searchTrains({
      keyword: trainKeyword.value,
      trainType: selectedTrainType.value
    })
    if (Array.isArray(res)) {
      trainList.value = res
      trainTotal.value = res.length
    } else {
      trainList.value = res?.items || []
      trainTotal.value = Number(res?.total ?? trainList.value.length)
    }
  } catch {
    trainList.value = []
    trainTotal.value = 0
  } finally {
    trainLoading.value = false
  }
}

async function loadStations() {
  stationLoading.value = true
  try {
    const res = await searchStations({
      keyword: stationKeyword.value,
      transportMode: selectedStationMode.value,
      regionType: selectedStationRegion.value
    })
    if (Array.isArray(res)) {
      stationList.value = res
      stationTotal.value = res.length
    } else {
      stationList.value = res?.items || []
      stationTotal.value = Number(res?.total ?? stationList.value.length)
    }
  } catch {
    stationList.value = []
    stationTotal.value = 0
  } finally {
    stationLoading.value = false
  }
}

function selectTrainTypeFilter(val) {
  selectedTrainType.value = val
  emit('clear-highlight')
  loadTrains()
}

function selectStationRegionFilter(val) {
  selectedStationRegion.value = val
  selectedStationMode.value = ''
  emit('clear-highlight')
  loadStations()
}

function selectStationModeFilter(val) {
  selectedStationMode.value = val
  emit('clear-highlight')
  loadStations()
}

function jumpToTrainProfile(trainNo) {
  if (!trainNo) return
  internalProfileTrain.value = ''
  setTimeout(() => {
    internalProfileTrain.value = trainNo
  }, 0)
  activeTab.value = 'engineering'
}

watch(
  () => [props.selectedTrain, props.selectedStation],
  ([t, s]) => {
    if ((t || s) && activeTab.value !== 'engineering') {
      activeTab.value = 'search'
    }
  }
)

watch(
  () => props.backendOnline,
  (online) => {
    if (online) {
      loadTrains()
      loadStations()
    }
  }
)

onMounted(() => {
  if (props.backendOnline) {
    loadTrains()
    loadStations()
  }
})
</script>

<style scoped>
.sidebar {
  position: absolute;
  top: 16px;
  left: 16px;
  bottom: 16px;
  width: 356px;
  z-index: 950;
  background: var(--bg-panel);
  border: 1px solid var(--border-color);
  border-radius: 12px;
  backdrop-filter: blur(12px);
  box-shadow: 0 12px 32px rgba(0, 0, 0, 0.4);
  transition: width 0.2s ease;
  display: flex;
  flex-direction: column;
}

.sidebar.collapsed {
  width: 0;
  border: none;
  background: transparent;
  box-shadow: none;
}

.collapse-btn {
  position: absolute;
  top: 14px;
  right: -34px;
  width: 28px;
  height: 36px;
  border: 1px solid var(--border-color);
  border-radius: 8px;
  background: var(--bg-panel);
  color: var(--text-primary);
  cursor: pointer;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 12px;
}

.sidebar-inner {
  display: flex;
  flex-direction: column;
  height: 100%;
  padding: 16px;
  gap: 10px;
  overflow: hidden;
}

.sidebar-header {
  border-bottom: 1px solid var(--border-color);
  padding-bottom: 10px;
}

.app-title {
  font-size: 16px;
  font-weight: 700;
  color: var(--text-primary);
}

.app-subtitle {
  margin-top: 4px;
  font-size: 12px;
  color: var(--text-secondary);
}

.tab-bar {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 6px;
}

.tab-btn {
  border: 1px solid var(--border-color);
  background: var(--bg-card);
  color: var(--text-secondary);
  font-size: 12px;
  padding: 6px 6px;
  border-radius: 7px;
  cursor: pointer;
  transition: all 0.15s ease;
}

.tab-btn:hover {
  color: var(--text-primary);
  border-color: var(--accent);
}

.tab-btn.active {
  background: rgba(56, 189, 248, 0.18);
  border-color: var(--accent);
  color: var(--accent);
  font-weight: 600;
}

.tab-content {
  flex: 1;
  overflow-y: auto;
  padding-right: 2px;
}

.search-panel {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.sub-switch {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 6px;
}

.sub-btn {
  border: 1px solid var(--border-color);
  background: rgba(15, 23, 42, 0.6);
  color: var(--text-secondary);
  padding: 6px;
  border-radius: 7px;
  font-size: 12px;
  cursor: pointer;
}

.sub-btn.active {
  background: var(--accent);
  border-color: var(--accent);
  color: #0f172a;
  font-weight: 600;
}

.search-box {
  display: flex;
  gap: 6px;
}

.search-input {
  flex: 1;
  min-width: 0;
  border: 1px solid var(--border-color);
  background: rgba(15, 23, 42, 0.75);
  color: var(--text-primary);
  border-radius: 7px;
  padding: 7px 10px;
  font-size: 12px;
  outline: none;
}

.search-input:focus {
  border-color: var(--accent);
}

.search-go {
  border: none;
  background: var(--accent);
  color: #0f172a;
  font-weight: 600;
  font-size: 12px;
  padding: 0 12px;
  border-radius: 7px;
  cursor: pointer;
}

.chip-row {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
}

.chip-btn {
  border: 1px solid var(--border-color);
  background: var(--bg-card);
  color: var(--text-secondary);
  font-size: 11px;
  padding: 3px 8px;
  border-radius: 999px;
  cursor: pointer;
}

.chip-btn.active {
  border-color: var(--accent);
  color: var(--accent);
  background: rgba(56, 189, 248, 0.14);
}

.result-list {
  display: flex;
  flex-direction: column;
  gap: 7px;
}

.limit-tip {
  font-size: 11px;
  color: var(--text-secondary);
  background: rgba(56, 189, 248, 0.08);
  border: 1px dashed rgba(56, 189, 248, 0.3);
  border-radius: 6px;
  padding: 6px 8px;
  text-align: center;
}

.result-item {
  background: var(--bg-card);
  border: 1px solid var(--border-color);
  border-radius: 8px;
  padding: 9px 10px;
  cursor: pointer;
  transition: border-color 0.15s ease;
}

.result-item:hover {
  border-color: var(--accent);
}

.item-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.item-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--text-primary);
}

.item-sub {
  margin-top: 5px;
  display: flex;
  justify-content: space-between;
  font-size: 11px;
  color: var(--text-secondary);
}

.badge {
  display: inline-block;
  background: rgba(56, 189, 248, 0.2);
  color: var(--accent);
  border: 1px solid rgba(56, 189, 248, 0.45);
  border-radius: 5px;
  padding: 1px 6px;
  font-size: 11px;
  font-weight: 700;
  margin-right: 6px;
}

.mode-pill {
  font-size: 11px;
  color: var(--text-secondary);
  border: 1px solid var(--border-color);
  padding: 1px 6px;
  border-radius: 5px;
}

.detail-card {
  background: var(--bg-card);
  border: 1px solid var(--accent);
  border-radius: 10px;
  padding: 11px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.profile-jump-btn {
  border: 1px solid rgba(168, 85, 247, 0.55);
  background: rgba(168, 85, 247, 0.16);
  color: #e9d5ff;
  font-size: 12px;
  font-weight: 600;
  padding: 6px 10px;
  border-radius: 7px;
  cursor: pointer;
  text-align: center;
}

.profile-jump-btn:hover {
  background: rgba(168, 85, 247, 0.28);
}

.detail-header {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: 8px;
}

.detail-route {
  font-size: 13px;
  font-weight: 600;
}

.detail-title {
  font-size: 15px;
  font-weight: 700;
}

.detail-sub {
  font-size: 11px;
  color: var(--text-secondary);
  margin-top: 2px;
}

.mini-btn {
  border: 1px solid var(--border-color);
  background: rgba(15, 23, 42, 0.7);
  color: var(--text-primary);
  font-size: 11px;
  padding: 3px 8px;
  border-radius: 5px;
  cursor: pointer;
  flex-shrink: 0;
}

.detail-meta {
  display: flex;
  justify-content: space-between;
  font-size: 11px;
  color: var(--text-secondary);
  background: rgba(15, 23, 42, 0.5);
  padding: 6px 8px;
  border-radius: 6px;
}

.stop-table-wrap {
  max-height: 290px;
  overflow-y: auto;
}

.stop-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 11px;
}

.stop-table th,
.stop-table td {
  padding: 5px 4px;
  border-bottom: 1px solid var(--border-color);
  text-align: left;
}

.stop-table th {
  color: var(--text-secondary);
  font-weight: 600;
}

.clickable-row {
  cursor: pointer;
}

.clickable-row:hover {
  background: rgba(56, 189, 248, 0.12);
}

.section-block {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.section-label {
  font-size: 12px;
  font-weight: 600;
  color: var(--text-secondary);
}

.tag-wrap {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
}

.line-tag {
  font-size: 11px;
  padding: 2px 7px;
  border-radius: 5px;
  border: 1px solid var(--accent);
  background: rgba(15, 23, 42, 0.6);
}

.transfer-item,
.train-mini-item {
  background: rgba(15, 23, 42, 0.55);
  border: 1px solid var(--border-color);
  border-radius: 6px;
  padding: 6px 8px;
  font-size: 11px;
  cursor: pointer;
}

.transfer-item:hover,
.train-mini-item:hover {
  border-color: var(--accent);
}

.tr-main {
  display: flex;
  justify-content: space-between;
  font-weight: 600;
}

.tr-time {
  color: var(--success);
}

.tr-note {
  color: var(--text-secondary);
  margin-top: 2px;
}

.train-mini-item {
  display: flex;
  align-items: center;
  gap: 6px;
}

.tr-route {
  flex: 1;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.tr-clock {
  color: var(--accent);
  font-weight: 600;
}

.empty-tip,
.empty-mini {
  text-align: center;
  font-size: 12px;
  color: var(--text-secondary);
  padding: 12px 6px;
}

.panel-card {
  background: var(--bg-card);
  border: 1px solid var(--border-color);
  border-radius: 10px;
  padding: 14px;
}

.panel-card h3 {
  font-size: 14px;
  margin-bottom: 8px;
  color: var(--text-primary);
}

.desc {
  font-size: 12px;
  line-height: 1.6;
  color: var(--text-secondary);
  margin-bottom: 12px;
}

.placeholder-box {
  border: 1px dashed var(--border-color);
  border-radius: 8px;
  padding: 14px 10px;
  text-align: center;
  font-size: 12px;
  color: var(--accent);
  background: rgba(15, 23, 42, 0.45);
}

.stats-grid {
  display: grid;
  grid-template-columns: repeat(2, 1fr);
  gap: 8px;
}

.stat-item {
  background: rgba(15, 23, 42, 0.6);
  border: 1px solid var(--border-color);
  border-radius: 8px;
  padding: 8px 10px;
  display: flex;
  flex-direction: column;
}

.stat-num {
  font-size: 18px;
  font-weight: 700;
  color: var(--accent);
}

.stat-label {
  font-size: 11px;
  color: var(--text-secondary);
}

.sidebar-footer {
  border-top: 1px solid var(--border-color);
  padding-top: 10px;
  display: flex;
  flex-direction: column;
  gap: 6px;
  font-size: 12px;
  color: var(--text-secondary);
}

.conn-row {
  display: flex;
  align-items: center;
  gap: 8px;
}

.status-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
}

.status-dot.ok {
  background: var(--success);
  box-shadow: 0 0 8px var(--success);
}

.status-dot.err {
  background: var(--danger);
}

.refresh-btn {
  margin-left: auto;
  border: 1px solid var(--border-color);
  background: var(--bg-card);
  color: var(--text-primary);
  font-size: 11px;
  padding: 3px 8px;
  border-radius: 5px;
  cursor: pointer;
}

.meta-row {
  display: flex;
  justify-content: space-between;
  font-size: 11px;
}
</style>
