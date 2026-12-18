export const REGION_LABELS = {
  MAINLAND: '中国大陆',
  HK: '中国香港',
  MO: '中国澳门',
  TW: '中国台湾',
  LA: '老挝（中老铁路）'
}

export const MODE_COLORS = {
  HSR: '#ef4444',
  RAIL: '#f59e0b',
  INTERCITY: '#a855f7',
  SUBWAY: '#38bdf8',
  LIGHT_RAIL: '#22c55e',
  FOREST_RAIL: '#10b981'
}

const LOCALIZED_MODE_NAMES = {
  MAINLAND: {
    HSR: '国铁高铁',
    RAIL: '国铁',
    INTERCITY: '城际铁路',
    SUBWAY: '地铁',
    LIGHT_RAIL: '轻轨',
    FOREST_RAIL: '特色铁道'
  },
  HK: {
    HSR: '广深港高铁',
    SUBWAY: '港铁',
    LIGHT_RAIL: '港铁轻铁',
    RAIL: '港铁东铁/城际'
  },
  MO: {
    LIGHT_RAIL: '澳门轻轨'
  },
  TW: {
    HSR: '台湾高铁',
    RAIL: '台铁',
    FOREST_RAIL: '林铁/观光铁道',
    SUBWAY: '捷运',
    LIGHT_RAIL: '轻轨'
  },
  LA: {
    HSR: '中老铁路',
    RAIL: '老挝铁路'
  }
}

export function getRegionLabel(regionType) {
  return REGION_LABELS[regionType] || regionType || '中国大陆'
}

export function getLocalizedModeLabel(mode, regionType = 'MAINLAND') {
  const regMap = LOCALIZED_MODE_NAMES[regionType] || LOCALIZED_MODE_NAMES.MAINLAND
  return regMap[mode] || LOCALIZED_MODE_NAMES.MAINLAND[mode] || mode
}

export function getStationDisplaySystem(station) {
  if (!station) return ''
  if (station.railSystem && String(station.railSystem).trim() !== '') {
    return station.railSystem
  }
  return getLocalizedModeLabel(station.transportMode, station.regionType)
}

export function getStationFilterModes(regionType) {
  if (regionType === 'HK') {
    return [
      { label: '全部', value: '' },
      { label: '广深港高铁', value: 'HSR' },
      { label: '港铁', value: 'SUBWAY' },
      { label: '港铁轻铁', value: 'LIGHT_RAIL' }
    ]
  }
  if (regionType === 'MO') {
    return [
      { label: '全部', value: '' },
      { label: '澳门轻轨', value: 'LIGHT_RAIL' }
    ]
  }
  if (regionType === 'TW') {
    return [
      { label: '全部', value: '' },
      { label: '台湾高铁', value: 'HSR' },
      { label: '台铁', value: 'RAIL' },
      { label: '林铁/观光铁道', value: 'FOREST_RAIL' },
      { label: '捷运', value: 'SUBWAY' },
      { label: '轻轨', value: 'LIGHT_RAIL' }
    ]
  }
  if (regionType === 'MAINLAND') {
    return [
      { label: '全部', value: '' },
      { label: '国铁高铁', value: 'HSR' },
      { label: '国铁', value: 'RAIL' },
      { label: '城际铁路', value: 'INTERCITY' },
      { label: '地铁', value: 'SUBWAY' },
      { label: '轻轨', value: 'LIGHT_RAIL' }
    ]
  }
  return [
    { label: '全部', value: '' },
    { label: '高铁/台高', value: 'HSR' },
    { label: '国铁/台铁', value: 'RAIL' },
    { label: '城际', value: 'INTERCITY' },
    { label: '地铁/港铁/捷运', value: 'SUBWAY' },
    { label: '轻轨/澳轻', value: 'LIGHT_RAIL' },
    { label: '林铁/观光铁道', value: 'FOREST_RAIL' }
  ]
}

export function createRegionalLayerState() {
  return [
    {
      region: 'MAINLAND',
      title: '中国大陆',
      enabled: true,
      items: [
        { mode: 'HSR', label: '国铁高铁', color: MODE_COLORS.HSR, visible: true },
        { mode: 'RAIL', label: '国铁', color: MODE_COLORS.RAIL, visible: true },
        { mode: 'INTERCITY', label: '城际铁路', color: MODE_COLORS.INTERCITY, visible: true },
        { mode: 'SUBWAY', label: '地铁', color: MODE_COLORS.SUBWAY, visible: false },
        { mode: 'LIGHT_RAIL', label: '轻轨', color: MODE_COLORS.LIGHT_RAIL, visible: true }
      ]
    },
    {
      region: 'HK',
      title: '中国香港',
      enabled: true,
      items: [
        { mode: 'HSR', label: '广深港高铁', color: '#ec4899', visible: true },
        { mode: 'SUBWAY', label: '港铁', color: MODE_COLORS.SUBWAY, visible: false },
        { mode: 'LIGHT_RAIL', label: '港铁轻铁', color: MODE_COLORS.LIGHT_RAIL, visible: true }
      ]
    },
    {
      region: 'MO',
      title: '中国澳门',
      enabled: true,
      items: [
        { mode: 'LIGHT_RAIL', label: '澳门轻轨', color: MODE_COLORS.LIGHT_RAIL, visible: true }
      ]
    },
    {
      region: 'TW',
      title: '中国台湾',
      enabled: true,
      items: [
        { mode: 'HSR', label: '台湾高铁', color: '#f97316', visible: true },
        { mode: 'RAIL', label: '台铁', color: MODE_COLORS.RAIL, visible: true },
        { mode: 'FOREST_RAIL', label: '林铁/观光铁道', color: MODE_COLORS.FOREST_RAIL, visible: true },
        { mode: 'SUBWAY', label: '捷运', color: MODE_COLORS.SUBWAY, visible: false },
        { mode: 'LIGHT_RAIL', label: '轻轨', color: MODE_COLORS.LIGHT_RAIL, visible: true }
      ]
    },
    {
      region: 'LA',
      title: '老挝 · 中老铁路',
      enabled: true,
      items: [
        { mode: 'HSR', label: '中老铁路', color: MODE_COLORS.HSR, visible: true },
        { mode: 'RAIL', label: '老泰米轨/站线', color: MODE_COLORS.RAIL, visible: true }
      ]
    }
  ]
}
