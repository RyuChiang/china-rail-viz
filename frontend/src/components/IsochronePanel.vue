<template>
  <div class="iso-panel">
    <div class="form-card">
      <div class="field-wrap">
        <label class="field-label">出发站</label>
        <input
          v-model="originQuery"
          class="field-input"
          placeholder="输入出发站（如 北京南、台北）"
          @focus="openSuggest('origin')"
          @input="onQueryInput('origin')"
          @blur="closeSuggestLater"
        />
        <div v-if="activeSuggest === 'origin' && suggestList.length" class="suggest-menu">
          <div
            v-for="st in suggestList"
            :key="st.id"
            class="suggest-item"
            @mousedown.prevent="pickStation('origin', st)"
          >
            <span class="s-name">{{ st.name }}</span>
            <span class="s-meta">{{ st.city }} · {{ st.trainCount }}趟</span>
          </div>
        </div>
      </div>

      <div class="field-wrap">
        <label class="field-label">对比站</label>
        <input
          v-model="compareQuery"
          class="field-input"
          placeholder="可选：选第二座站开启双城对比"
          @focus="openSuggest('compare')"
          @input="onQueryInput('compare')"
          @blur="closeSuggestLater"
        />
        <button v-if="compareStation" class="clr-x" title="取消对比站" @click="clearCompare">×</button>
        <div v-if="activeSuggest === 'compare' && suggestList.length" class="suggest-menu">
          <div
            v-for="st in suggestList"
            :key="st.id"
            class="suggest-item"
            @mousedown.prevent="pickStation('compare', st)"
          >
            <span class="s-name">{{ st.name }}</span>
            <span class="s-meta">{{ st.city }} · {{ st.trainCount }}趟</span>
          </div>
        </div>
      </div>

      <div class="opt-row">
        <span class="opt-label">时长上限</span>
        <button
          v-for="h in hourOptions"
          :key="h"
          :class="['chip-btn', { active: maxHours === h }]"
          @click="maxHours = h"
        >
          {{ h }}h
        </button>
      </div>

      <div class="action-row">
        <label class="check-opt">
          <input type="checkbox" v-model="hsrOnly" />
          <span>仅高铁/动车/城际</span>
        </label>
        <button class="run-btn" :disabled="loading || !originStation" @click="runAnalysis">
          {{ loading ? '计算中...' : '生成等时圈' }}
        </button>
      </div>
    </div>

    <div v-if="errorMsg" class="tip-box">{{ errorMsg }}</div>

    <!-- 单城结果统计 -->
    <template v-if="result && !result.compareMode">
      <div class="summary-card">
        <div class="sum-head">
          <span>
            <strong>{{ result.originStation?.name }}</strong> {{ result.maxHours }}h 内可达
            <strong>{{ result.totalStations }}</strong> 站 / <strong>{{ result.totalCities }}</strong> 城
          </span>
          <button class="mini-clear" @click="clearResult">清除</button>
        </div>

        <div class="tier-list">
          <button
            :class="['tier-pill', { active: activeTier === -1 }]"
            @click="activeTier = -1"
          >
            全部 ({{ result.totalStations }})
          </button>
          <button
            v-for="t in visibleTiers"
            :key="t.tier"
            :class="['tier-pill', { active: activeTier === t.tier }]"
            @click="activeTier = t.tier"
          >
            <span class="dot" :style="{ backgroundColor: t.color }"></span>
            {{ t.label }} ({{ t.stationCount }})
          </button>
        </div>
      </div>

      <div class="reach-list">
        <div
          v-for="st in filteredReachable.slice(0, 80)"
          :key="st.stationId"
          class="reach-item"
          @click="$emit('focus-station', st)"
        >
          <div class="r-left">
            <span class="dot" :style="{ backgroundColor: tierColor(st.tier) }"></span>
            <span class="r-name">{{ st.name }}</span>
            <span class="r-city">{{ st.city }}</span>
          </div>
          <div class="r-right">
            <span class="r-dur">{{ formatDur(st.durationMin) }}</span>
            <span class="r-tr">{{ st.transfers === 0 ? '直达' : `${st.transfers}转` }}</span>
          </div>
        </div>
      </div>
    </template>

    <!-- 双城对比结果 -->
    <template v-else-if="result && result.compareMode">
      <div class="summary-card">
        <div class="sum-head">
          <span>
            <strong>{{ result.originStation?.name }}</strong> vs
            <strong>{{ result.compareStation?.name }}</strong>（{{ result.maxHours }}h）
          </span>
          <button class="mini-clear" @click="clearResult">清除</button>
        </div>

        <div class="cmp-grid">
          <div class="cmp-box a">
            <div class="cmp-num">{{ result.compareSummary.onlyACount + result.compareSummary.aFasterCount }}</div>
            <div class="cmp-lbl">{{ result.originStation?.name }}占优/独享</div>
          </div>
          <div class="cmp-box b">
            <div class="cmp-num">{{ result.compareSummary.onlyBCount + result.compareSummary.bFasterCount }}</div>
            <div class="cmp-lbl">{{ result.compareStation?.name }}占优/独享</div>
          </div>
          <div class="cmp-box both">
            <div class="cmp-num">{{ result.compareSummary.bothCount }}</div>
            <div class="cmp-lbl">双城共同可达</div>
          </div>
        </div>
      </div>

      <div class="reach-list">
        <div
          v-for="st in (result.reachable || []).slice(0, 80)"
          :key="st.stationId"
          class="reach-item"
          @click="$emit('focus-station', st)"
        >
          <div class="r-left">
            <span class="dot" :style="{ backgroundColor: winnerColor(st.winner) }"></span>
            <span class="r-name">{{ st.name }}</span>
            <span class="r-city">{{ st.city }}</span>
          </div>
          <div class="r-right">
            <span class="r-cmp">
              A:{{ st.durationA == null ? '-' : formatDur(st.durationA) }} /
              B:{{ st.durationB == null ? '-' : formatDur(st.durationB) }}
            </span>
          </div>
        </div>
      </div>
    </template>
  </div>
</template>

<script setup>
import { computed, ref } from 'vue'
import { fetchIsochroneAnalysis, suggestAnalysisStations } from '../api/railApi'

const emit = defineEmits(['update-isochrone', 'focus-station', 'clear-highlight'])

const TIER_COLORS = ['#10b981', '#38bdf8', '#f59e0b', '#f97316', '#a855f7']
const hourOptions = [2, 4, 6, 8]

const originQuery = ref('')
const compareQuery = ref('')
const originStation = ref(null)
const compareStation = ref(null)
const activeSuggest = ref('')
const suggestList = ref([])
let suggestTimer = null

const maxHours = ref(6)
const hsrOnly = ref(false)
const loading = ref(false)
const errorMsg = ref('')
const result = ref(null)
const activeTier = ref(-1)

const visibleTiers = computed(() => {
  if (!result.value?.tiers) return []
  return result.value.tiers.filter((t) => t.stationCount > 0)
})

const filteredReachable = computed(() => {
  const list = result.value?.reachable || []
  if (activeTier.value < 0) return list
  return list.filter((s) => s.tier === activeTier.value)
})

function tierColor(tier) {
  return TIER_COLORS[tier] || '#94a3b8'
}

function winnerColor(w) {
  if (w === 'A_ONLY' || w === 'A_FASTER') return '#38bdf8'
  if (w === 'B_ONLY' || w === 'B_FASTER') return '#f97316'
  return '#a855f7'
}

function formatDur(minutes) {
  const m = Number(minutes || 0)
  const h = Math.floor(m / 60)
  const rem = m % 60
  return h > 0 ? `${h}h${rem}m` : `${rem}m`
}

async function fetchSuggest(kw) {
  try {
    suggestList.value = await suggestAnalysisStations(kw, 10)
  } catch {
    suggestList.value = []
  }
}

function openSuggest(side) {
  activeSuggest.value = side
  fetchSuggest(side === 'origin' ? originQuery.value : compareQuery.value)
}

function onQueryInput(side) {
  activeSuggest.value = side
  if (side === 'origin') originStation.value = null
  else compareStation.value = null
  clearTimeout(suggestTimer)
  suggestTimer = setTimeout(() => {
    fetchSuggest(side === 'origin' ? originQuery.value : compareQuery.value)
  }, 150)
}

function pickStation(side, st) {
  if (side === 'origin') {
    originStation.value = st
    originQuery.value = st.name
  } else {
    compareStation.value = st
    compareQuery.value = st.name
  }
  activeSuggest.value = ''
}

function clearCompare() {
  compareStation.value = null
  compareQuery.value = ''
}

function closeSuggestLater() {
  setTimeout(() => {
    activeSuggest.value = ''
  }, 160)
}

async function runAnalysis() {
  if (!originStation.value) return
  loading.value = true
  errorMsg.value = ''
  activeTier.value = -1
  try {
    const params = {
      originStationId: originStation.value.id,
      maxHours: maxHours.value,
      hsrOnly: hsrOnly.value ? 'true' : 'false'
    }
    if (compareStation.value && compareStation.value.id !== originStation.value.id) {
      params.compareStationId = compareStation.value.id
    }
    const res = await fetchIsochroneAnalysis(params)
    result.value = res
    if (res.message) {
      errorMsg.value = res.message
    }
    emit('update-isochrone', res)
  } catch (err) {
    errorMsg.value = err.message || '等时圈计算失败'
  } finally {
    loading.value = false
  }
}

function clearResult() {
  result.value = null
  activeTier.value = -1
  emit('clear-highlight')
}
</script>

<style scoped>
.iso-panel {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.form-card,
.summary-card {
  background: var(--bg-card);
  border: 1px solid var(--border-color);
  border-radius: 10px;
  padding: 10px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.field-wrap {
  position: relative;
  display: flex;
  align-items: center;
  gap: 6px;
}

.field-label {
  width: 42px;
  font-size: 11px;
  color: var(--text-secondary);
  flex-shrink: 0;
}

.field-input {
  flex: 1;
  min-width: 0;
  border: 1px solid var(--border-color);
  background: rgba(15, 23, 42, 0.75);
  color: var(--text-primary);
  border-radius: 6px;
  padding: 6px 8px;
  font-size: 12px;
  outline: none;
}

.field-input:focus {
  border-color: var(--accent);
}

.clr-x {
  border: none;
  background: transparent;
  color: var(--text-secondary);
  font-size: 15px;
  cursor: pointer;
  padding: 0 4px;
}

.suggest-menu {
  position: absolute;
  top: calc(100% + 2px);
  left: 48px;
  right: 0;
  z-index: 40;
  max-height: 200px;
  overflow-y: auto;
  background: #0f172a;
  border: 1px solid var(--accent);
  border-radius: 7px;
  box-shadow: 0 8px 20px rgba(0, 0, 0, 0.45);
}

.suggest-item {
  display: flex;
  justify-content: space-between;
  padding: 6px 9px;
  font-size: 12px;
  cursor: pointer;
}

.suggest-item:hover {
  background: rgba(56, 189, 248, 0.16);
}

.s-name {
  color: var(--text-primary);
  font-weight: 600;
}

.s-meta {
  font-size: 11px;
  color: var(--text-secondary);
}

.opt-row {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.opt-label {
  font-size: 11px;
  color: var(--text-secondary);
}

.chip-btn {
  border: 1px solid var(--border-color);
  background: rgba(15, 23, 42, 0.6);
  color: var(--text-secondary);
  font-size: 11px;
  padding: 3px 9px;
  border-radius: 999px;
  cursor: pointer;
}

.chip-btn.active {
  border-color: var(--accent);
  color: var(--accent);
  background: rgba(56, 189, 248, 0.15);
}

.action-row {
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.check-opt {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 11px;
  color: var(--text-secondary);
  cursor: pointer;
}

.run-btn {
  border: none;
  background: var(--accent);
  color: #0f172a;
  font-weight: 700;
  font-size: 12px;
  padding: 6px 14px;
  border-radius: 7px;
  cursor: pointer;
}

.run-btn:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

.tip-box {
  font-size: 12px;
  color: #fca5a5;
  background: rgba(239, 68, 68, 0.12);
  border: 1px solid rgba(239, 68, 68, 0.35);
  border-radius: 7px;
  padding: 8px 10px;
}

.sum-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  font-size: 12px;
  color: var(--text-primary);
}

.mini-clear {
  border: 1px solid var(--border-color);
  background: transparent;
  color: var(--text-secondary);
  font-size: 11px;
  padding: 2px 7px;
  border-radius: 5px;
  cursor: pointer;
}

.tier-list {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
}

.tier-pill {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  border: 1px solid var(--border-color);
  background: rgba(15, 23, 42, 0.6);
  color: var(--text-secondary);
  font-size: 11px;
  padding: 3px 7px;
  border-radius: 999px;
  cursor: pointer;
}

.tier-pill.active {
  border-color: var(--accent);
  color: var(--text-primary);
  background: rgba(56, 189, 248, 0.16);
}

.dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  flex-shrink: 0;
}

.cmp-grid {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 6px;
}

.cmp-box {
  border-radius: 7px;
  padding: 7px 6px;
  text-align: center;
  background: rgba(15, 23, 42, 0.65);
  border: 1px solid var(--border-color);
}

.cmp-box.a { border-color: rgba(56, 189, 248, 0.55); }
.cmp-box.b { border-color: rgba(249, 115, 22, 0.55); }
.cmp-box.both { border-color: rgba(168, 85, 247, 0.55); }

.cmp-num {
  font-size: 15px;
  font-weight: 700;
  color: var(--text-primary);
}

.cmp-lbl {
  font-size: 10px;
  color: var(--text-secondary);
  margin-top: 2px;
}

.reach-list {
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.reach-item {
  display: flex;
  justify-content: space-between;
  align-items: center;
  background: var(--bg-card);
  border: 1px solid var(--border-color);
  border-radius: 7px;
  padding: 7px 9px;
  cursor: pointer;
  font-size: 12px;
}

.reach-item:hover {
  border-color: var(--accent);
}

.r-left,
.r-right {
  display: flex;
  align-items: center;
  gap: 6px;
}

.r-name {
  font-weight: 600;
  color: var(--text-primary);
}

.r-city,
.r-tr,
.r-cmp {
  font-size: 11px;
  color: var(--text-secondary);
}

.r-dur {
  font-weight: 700;
  color: var(--accent);
}
</style>
