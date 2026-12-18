import L from 'leaflet'
import { MODE_COLORS } from './railLabels'
import { resolveSubwayLineColor } from './subwayColors'

const MODE_PRIORITY = {
  HSR: 6,
  RAIL: 5,
  INTERCITY: 4,
  SUBWAY: 3,
  LIGHT_RAIL: 2,
  FOREST_RAIL: 1
}

const DRAW_ORDER = {
  RAIL: 1,
  FOREST_RAIL: 2,
  LIGHT_RAIL: 3,
  SUBWAY: 4,
  INTERCITY: 5,
  HSR: 6
}

function getRailLineWeight(mode, z) {
  if (mode === 'HSR') return z <= 5 ? 1.8 : z >= 9 ? 2.8 : 2.3
  if (mode === 'INTERCITY') return z <= 5 ? 1.5 : z >= 9 ? 2.3 : 1.9
  if (mode === 'RAIL') return z <= 5 ? 1.0 : z >= 9 ? 1.8 : 1.35
  if (mode === 'SUBWAY') return z >= 11 ? 2.8 : z >= 9 ? 2.1 : 1.4
  return z >= 11 ? 2.2 : 1.4
}

function sortStationsByPriority(stations) {
  if (!Array.isArray(stations) || !stations.length) return []
  return [...stations].sort((a, b) => {
    const hlDiff = Number(b.hubLevel || 1) - Number(a.hubLevel || 1)
    if (hlDiff !== 0) return hlDiff
    const hubDiff = Number(b.isHub || 0) - Number(a.isHub || 0)
    if (hubDiff !== 0) return hubDiff
    const aSeed = String(a.code || '').startsWith('OSM_') ? 0 : 1
    const bSeed = String(b.code || '').startsWith('OSM_') ? 0 : 1
    if (bSeed !== aSeed) return bSeed - aSeed
    return (MODE_PRIORITY[b.transportMode] || 0) - (MODE_PRIORITY[a.transportMode] || 0)
  })
}

function getZoomLodConfig(z) {
  if (z <= 4) return { minHub: 5, allowUrban: false, minGapPx: 36, maxLabels: 24 }
  if (z === 5) return { minHub: 4, allowUrban: false, minGapPx: 26, maxLabels: 40 }
  if (z === 6) return { minHub: 4, allowUrban: false, minGapPx: 18, maxLabels: 55 }
  if (z === 7) return { minHub: 3, allowUrban: false, minGapPx: 16, maxLabels: 65 }
  if (z === 8) return { minHub: 3, allowUrban: false, minGapPx: 11, maxLabels: 75 }
  if (z === 9) return { minHub: 1, allowUrban: true, urbanMinHub: 3, minGapPx: 7, maxLabels: 80 }
  if (z === 10) return { minHub: 1, allowUrban: true, urbanMinHub: 3, minGapPx: 0, maxLabels: 80 }
  if (z === 11) return { minHub: 1, allowUrban: true, urbanMinHub: 1, minGapPx: 6, maxLabels: 80 }
  return { minHub: 1, allowUrban: true, urbanMinHub: 1, minGapPx: 0, maxLabels: 80 }
}

const NOISY_LINE_RE =
  /测试线|測試線|测试轨|測試軌|试车线|試車線|洗车线|洗車線|基地侧线|基地側線|停车线|停車線|存车线|存車線|牵出线|牽出線|出入段线|出入场线|折返线/

function formatShortStationLabel(name) {
  if (!name) return ''
  const idx = name.search(/\s+[A-Za-z]/)
  const clean = idx > 0 ? name.slice(0, idx) : name
  return clean.replace(/\(.*?\)$/, '')
}

function formatLineLabel(rawName, region, mode) {
  if (!rawName) return ''
  let s = String(rawName).trim()
  if (!s || NOISY_LINE_RE.test(s)) return ''
  // 去掉港澳台双语尾部英文/葡文名（如 "港鐵東鐵綫 MTR East Rail Line"）
  s = s.replace(/\s+[A-Za-z][A-Za-z0-9\s\-–—/().']*$/, '').trim()
  // 去掉尾部方向/分期括号及正线/上下行后缀
  s = s
    .replace(/[（(][^）)]*(上行|下行|左线|右线|左線|右線|一期|二期|三期|东段|西段|南段|北段|支线|支線|正线|正線|Phase)[^）)]*[）)]$/i, '')
    .replace(/(东正线|西正线|南正线|北正线|正线|東正線|西正線|南正線|北正線|正線|上行线|下行线|上行|下行|左线|右线|左線|右線)$/, '')
    .trim()
  if (!s || NOISY_LINE_RE.test(s)) return ''
  if (region === 'TW' && mode === 'HSR' && s === '高速鐵路') return '台灣高鐵'
  if (mode === 'HSR' && s.endsWith('高速线')) return `${s.slice(0, -3)}高铁`
  if (mode === 'HSR' && s.endsWith('高速線')) return `${s.slice(0, -3)}高鐵`
  return s
}

function getLineLabelConfig(z) {
  if (z <= 4) {
    return { maxLabels: 10, minSegPx: 26, sameNameGapPx: 260, allowIntercity: false, allowRail: false, allowForest: false, allowUrban: false }
  }
  if (z === 5) {
    return { maxLabels: 18, minSegPx: 22, sameNameGapPx: 240, allowIntercity: true, allowRail: false, allowForest: false, allowUrban: false }
  }
  if (z === 6) {
    return { maxLabels: 28, minSegPx: 20, sameNameGapPx: 220, allowIntercity: true, allowRail: true, allowForest: false, allowUrban: false }
  }
  if (z <= 8) {
    return { maxLabels: 42, minSegPx: 18, sameNameGapPx: 210, allowIntercity: true, allowRail: true, allowForest: true, allowUrban: false }
  }
  if (z <= 10) {
    return { maxLabels: 60, minSegPx: 16, sameNameGapPx: 190, allowIntercity: true, allowRail: true, allowForest: true, allowUrban: true }
  }
  return { maxLabels: 85, minSegPx: 14, sameNameGapPx: 170, allowIntercity: true, allowRail: true, allowForest: true, allowUrban: true }
}

function isLineModeLabelAllowed(mode, cfg) {
  if (mode === 'HSR') return true
  if (mode === 'INTERCITY') return cfg.allowIntercity
  if (mode === 'RAIL') return cfg.allowRail
  if (mode === 'FOREST_RAIL') return cfg.allowForest
  if (mode === 'SUBWAY' || mode === 'LIGHT_RAIL') return cfg.allowUrban
  return false
}

function drawRoundedRect(ctx, x, y, w, h, r) {
  const radius = Math.min(r, w / 2, h / 2)
  ctx.beginPath()
  ctx.moveTo(x + radius, y)
  ctx.lineTo(x + w - radius, y)
  ctx.quadraticCurveTo(x + w, y, x + w, y + radius)
  ctx.lineTo(x + w, y + h - radius)
  ctx.quadraticCurveTo(x + w, y + h, x + w - radius, y + h)
  ctx.lineTo(x + radius, y + h)
  ctx.quadraticCurveTo(x, y + h, x, y + h - radius)
  ctx.lineTo(x, y + radius)
  ctx.quadraticCurveTo(x, y, x + radius, y)
  ctx.closePath()
}

function pointToSegmentDistSq(px, py, x1, y1, x2, y2) {
  const dx = x2 - x1
  const dy = y2 - y1
  if (dx === 0 && dy === 0) return (px - x1) * (px - x1) + (py - y1) * (py - y1)
  const t = Math.max(0, Math.min(1, ((px - x1) * dx + (py - y1) * dy) / (dx * dx + dy * dy)))
  const projX = x1 + t * dx
  const projY = y1 + t * dy
  return (px - projX) * (px - projX) + (py - projY) * (py - projY)
}

/**
 * 将 GeoJSON FeatureCollection 预编译为普通 JS 线段数组并计算包围盒，避免渲染期重复解析。
 */
export function prepareGeoSegments(geojson) {
  const features = geojson?.features
  if (!Array.isArray(features) || !features.length) return []

  const result = []
  for (let i = 0; i < features.length; i++) {
    const f = features[i]
    const coords = f?.geometry?.coordinates
    if (!Array.isArray(coords) || coords.length < 2) continue

    let minLon = Infinity
    let maxLon = -Infinity
    let minLat = Infinity
    let maxLat = -Infinity
    for (let j = 0; j < coords.length; j++) {
      const lon = coords[j][0]
      const lat = coords[j][1]
      if (lon < minLon) minLon = lon
      if (lon > maxLon) maxLon = lon
      if (lat < minLat) minLat = lat
      if (lat > maxLat) maxLat = lat
    }

    const props = f.properties || {}
    const mode = props.mode || 'RAIL'
    const region = props.region || 'MAINLAND'
    const rawName = props.name || ''
    const needOfficialColor =
      mode === 'SUBWAY' || mode === 'LIGHT_RAIL' || (region === 'HK' && mode === 'RAIL')
    const lineColor = needOfficialColor
      ? resolveSubwayLineColor(rawName, region, (minLon + maxLon) * 0.5, (minLat + maxLat) * 0.5)
      : null
    result.push({
      coords,
      mode,
      region,
      rawName,
      label: formatLineLabel(rawName, region, mode),
      lineColor,
      isBridge: Boolean(props.b || props.bridge),
      isTunnel: Boolean(props.t || props.tunnel),
      minLon,
      maxLon,
      minLat,
      maxLat
    })
  }
  return result
}

/**
 * 预解析数据库基准线路 GeoJSON
 */
export function prepareSeedLines(lines) {
  if (!Array.isArray(lines) || !lines.length) return []
  const result = []
  for (let i = 0; i < lines.length; i++) {
    const ln = lines[i]
    if (!ln?.geojson) continue
    try {
      const geo = JSON.parse(ln.geojson)
      const coords = geo?.coordinates
      if (!Array.isArray(coords) || coords.length < 2) continue

      let minLon = Infinity
      let maxLon = -Infinity
      let minLat = Infinity
      let maxLat = -Infinity
      for (let j = 0; j < coords.length; j++) {
        const lon = coords[j][0]
        const lat = coords[j][1]
        if (lon < minLon) minLon = lon
        if (lon > maxLon) maxLon = lon
        if (lat < minLat) minLat = lat
        if (lat > maxLat) maxLat = lat
      }
      const mode = ln.transportMode || 'RAIL'
      const region = ln.regionType || 'MAINLAND'
      const rawName = ln.name || ''
      result.push({
        coords,
        mode,
        region,
        rawName,
        label: formatLineLabel(rawName, region, mode),
        color: ln.color || MODE_COLORS[mode] || '#38bdf8',
        minLon,
        maxLon,
        minLat,
        maxLat
      })
    } catch {
      // 忽略无效 GeoJSON
    }
  }
  return result
}

/**
 * 创建基于单个 HTML5 Canvas 的高性能轨道与站点批量渲染图层（含缩放分级 LOD 与标签防重叠）
 */
export function createRailCanvasLayer() {
  const RailCanvasLayer = L.Layer.extend({
    initialize() {
      this._canvas = null
      this._ctx = null
      this._rafId = 0
      this._padding = 0.25
      this._zoomAnimated = false
      this._center = null
      this._zoom = null
      this._size = null
      this._dirty = true
      this._visibleStations = []
      this._visibleLabeledSegs = []
      this._rawStationsRef = null
      this._sortedStations = []
      this._state = {
        osmTrunk: [],
        osmDetail: [],
        osmDetailBounds: null,
        osmMeta: null,
        seedLines: [],
        stations: [],
        transferEdges: [],
        hasHighlight: false,
        globalLayers: { hub: true, osmOverlay: true, lineLabels: true },
        isRegionalModeVisible: () => true
      }
    },

    onAdd(map) {
      this._map = map
      this._zoomAnimated = Boolean(map.options.zoomAnimation && L.Browser.any3d)
      if (!this._canvas) {
        const cls = this._zoomAnimated ? 'leaflet-layer leaflet-zoom-animated' : 'leaflet-layer'
        const canvas = L.DomUtil.create('canvas', cls)
        canvas.style.pointerEvents = 'none'
        this._canvas = canvas
        this._ctx = canvas.getContext('2d')
      }
      map.getPanes().overlayPane.appendChild(this._canvas)
      map.on('viewreset zoomend', this._onViewReset, this)
      map.on('moveend', this._onMoveEnd, this)
      map.on('resize', this._onResize, this)
      map.on('zoomstart', this._onZoomStart, this)
      map.on('zoom', this._onZoom, this)
      if (this._zoomAnimated) {
        map.on('zoomanim', this._onZoomAnim, this)
      }
      this._redraw()
    },

    onRemove(map) {
      if (this._rafId) {
        cancelAnimationFrame(this._rafId)
        this._rafId = 0
      }
      map.off('viewreset zoomend', this._onViewReset, this)
      map.off('moveend', this._onMoveEnd, this)
      map.off('resize', this._onResize, this)
      map.off('zoomstart', this._onZoomStart, this)
      map.off('zoom', this._onZoom, this)
      map.off('zoomanim', this._onZoomAnim, this)
      if (this._canvas && this._canvas.parentNode) {
        this._canvas.parentNode.removeChild(this._canvas)
      }
      this._map = null
    },

    setState(partial) {
      if (partial.stations && partial.stations !== this._rawStationsRef) {
        this._rawStationsRef = partial.stations
        this._sortedStations = sortStationsByPriority(partial.stations)
      }
      Object.assign(this._state, partial)
      this._dirty = true
      this.scheduleRedraw()
    },

    scheduleRedraw() {
      if (!this._map || this._rafId || this._map._animatingZoom) return
      this._rafId = requestAnimationFrame(() => {
        this._rafId = 0
        if (!this._map || this._map._animatingZoom) return
        this._redraw()
      })
    },

    findStationAt(containerPoint, maxDistPx = 10) {
      const pts = this._visibleStations
      let best = null
      let bestD2 = maxDistPx * maxDistPx
      const px = containerPoint.x
      const py = containerPoint.y
      for (let i = pts.length - 1; i >= 0; i--) {
        const item = pts[i]
        const dx = item.x - px
        const dy = item.y - py
        const d2 = dx * dx + dy * dy
        if (d2 <= bestD2) {
          bestD2 = d2
          best = item.st
        }
      }
      return best
    },

    findLineAt(containerPoint, maxDistPx = 7) {
      const map = this._map
      const segs = this._visibleLabeledSegs
      if (!map || !segs.length) return null

      const px = containerPoint.x
      const py = containerPoint.y
      const ll = map.containerPointToLatLng(containerPoint)
      const ll2 = map.containerPointToLatLng([px + maxDistPx, py + maxDistPx])
      const padLon = Math.abs(ll2.lng - ll.lng) + 1e-4
      const padLat = Math.abs(ll2.lat - ll.lat) + 1e-4
      const qLon = ll.lng
      const qLat = ll.lat

      const maxD2 = maxDistPx * maxDistPx
      let best = null
      let bestD2 = maxD2
      let bestPrio = -1

      for (let i = 0; i < segs.length; i++) {
        const seg = segs[i]
        if (
          qLon < seg.minLon - padLon ||
          qLon > seg.maxLon + padLon ||
          qLat < seg.minLat - padLat ||
          qLat > seg.maxLat + padLat
        ) {
          continue
        }
        const coords = seg.coords
        let pPrev = map.latLngToContainerPoint([coords[0][1], coords[0][0]])
        let segMinD2 = Infinity
        for (let j = 1; j < coords.length; j++) {
          const pCur = map.latLngToContainerPoint([coords[j][1], coords[j][0]])
          const d2 = pointToSegmentDistSq(px, py, pPrev.x, pPrev.y, pCur.x, pCur.y)
          if (d2 < segMinD2) segMinD2 = d2
          pPrev = pCur
        }
        if (segMinD2 <= maxD2) {
          const prio = DRAW_ORDER[seg.mode] || 0
          if (prio > bestPrio || (prio === bestPrio && segMinD2 < bestD2)) {
            bestPrio = prio
            bestD2 = segMinD2
            best = {
              label: seg.label,
              rawName: seg.rawName,
              mode: seg.mode,
              region: seg.region
            }
          }
        }
      }
      return best
    },

    _onZoomStart() {
      if (this._rafId) {
        cancelAnimationFrame(this._rafId)
        this._rafId = 0
      }
    },

    _onZoom() {
      if (!this._map) return
      this._updateTransform(this._map.getCenter(), this._map.getZoom())
    },

    _onZoomAnim(e) {
      if (!this._map) return
      this._updateTransform(e.center, e.zoom)
    },

    _updateTransform(center, zoom) {
      const map = this._map
      const canvas = this._canvas
      if (!map || !canvas || this._center === null || this._zoom === null || !this._size) return

      const scale = map.getZoomScale(zoom, this._zoom)
      const position = L.DomUtil.getPosition(canvas)
      const padX = Math.round(this._size.x * this._padding)
      const padY = Math.round(this._size.y * this._padding)
      const viewHalf = L.point(this._size.x * 0.5 + padX, this._size.y * 0.5 + padY)
      const currentCenterPoint = map.project(this._center, zoom)
      const destCenterPoint = map.project(center, zoom)
      const centerOffset = destCenterPoint.subtract(currentCenterPoint)
      const topLeftOffset = viewHalf
        .multiplyBy(-scale)
        .add(position)
        .add(viewHalf)
        .subtract(centerOffset)

      L.DomUtil.setTransform(canvas, topLeftOffset, scale)
    },

    _onViewReset() {
      if (this._rafId) {
        cancelAnimationFrame(this._rafId)
        this._rafId = 0
      }
      this._redraw()
    },

    _onMoveEnd() {
      const map = this._map
      if (!map || map._animatingZoom) return
      const curSize = map.getSize()
      const sameView =
        !this._dirty &&
        this._zoom === map.getZoom() &&
        this._center &&
        this._center.equals(map.getCenter()) &&
        this._size &&
        this._size.equals(curSize)
      if (sameView) return
      this.scheduleRedraw()
    },

    _onResize() {
      this._dirty = true
      this.scheduleRedraw()
    },

    _redraw() {
      const map = this._map
      const canvas = this._canvas
      const ctx = this._ctx
      if (!map || !canvas || !ctx || map._animatingZoom) return

      const size = map.getSize()
      const padX = Math.round(size.x * this._padding)
      const padY = Math.round(size.y * this._padding)
      const canvasW = size.x + padX * 2
      const canvasH = size.y + padY * 2
      const dpr = Math.min(window.devicePixelRatio || 1, 2)
      const topLeft = map.containerPointToLayerPoint([-padX, -padY]).round()

      this._center = map.getCenter()
      this._zoom = map.getZoom()
      this._size = size
      this._dirty = false

      L.DomUtil.setPosition(canvas, topLeft)

      const targetW = Math.round(canvasW * dpr)
      const targetH = Math.round(canvasH * dpr)
      if (canvas.width !== targetW || canvas.height !== targetH) {
        canvas.width = targetW
        canvas.height = targetH
        canvas.style.width = `${canvasW}px`
        canvas.style.height = `${canvasH}px`
      }

      ctx.setTransform(dpr, 0, 0, dpr, padX * dpr, padY * dpr)
      ctx.clearRect(-padX, -padY, canvasW, canvasH)

      const z = this._zoom
      const viewBounds = map.getBounds()
      const bounds = viewBounds.pad(this._padding + 0.08)
      const vMinLon = bounds.getWest()
      const vMaxLon = bounds.getEast()
      const vMinLat = bounds.getSouth()
      const vMaxLat = bounds.getNorth()

      const {
        osmTrunk,
        osmDetail,
        osmDetailBounds,
        osmMeta,
        seedLines,
        transferEdges,
        hasHighlight,
        globalLayers,
        isRegionalModeVisible
      } = this._state
      const stations = this._sortedStations

      const baseAlpha = hasHighlight ? 0.3 : 0.88
      const osmEnabled = Boolean(globalLayers.osmOverlay)
      const lineLabelsEnabled = globalLayers.lineLabels !== false
      const osmCovered = new Set(osmEnabled ? osmMeta?.coveredRegions || [] : [])

      const svMinLon = viewBounds.getWest()
      const svMaxLon = viewBounds.getEast()
      const svMinLat = viewBounds.getSouth()
      const svMaxLat = viewBounds.getNorth()
      const pxPerDegLon = size.x / Math.max(1e-6, svMaxLon - svMinLon)
      const pxPerDegLat = size.y / Math.max(1e-6, svMaxLat - svMinLat)
      const lineCfg = getLineLabelConfig(z)
      const lineCandidateMap = new Map()
      const visibleLabeledSegs = []

      const collectLineCandidate = (seg, color) => {
        if (!seg.label) return
        if (seg.maxLon < svMinLon || seg.minLon > svMaxLon || seg.maxLat < svMinLat || seg.minLat > svMaxLat) {
          return
        }
        visibleLabeledSegs.push(seg)
        if (!lineLabelsEnabled || hasHighlight || !isLineModeLabelAllowed(seg.mode, lineCfg)) return
        const approxPx = Math.hypot(
          (seg.maxLon - seg.minLon) * pxPerDegLon,
          (seg.maxLat - seg.minLat) * pxPerDegLat
        )
        if (approxPx < lineCfg.minSegPx) return
        const midLon = (Math.max(seg.minLon, svMinLon) + Math.min(seg.maxLon, svMaxLon)) * 0.5
        const midLat = (Math.max(seg.minLat, svMinLat) + Math.min(seg.maxLat, svMaxLat)) * 0.5
        const gx = Math.floor(((midLon - svMinLon) * pxPerDegLon) / lineCfg.sameNameGapPx)
        const gy = Math.floor(((svMaxLat - midLat) * pxPerDegLat) / lineCfg.sameNameGapPx)
        const cKey = `${seg.label}|${gx}|${gy}`
        const prev = lineCandidateMap.get(cKey)
        if (!prev || approxPx > prev.approxPx) {
          lineCandidateMap.set(cKey, {
            seg,
            color,
            approxPx,
            midLon,
            midLat,
            prio: DRAW_ORDER[seg.mode] || 0
          })
        }
      }

      // 1. 绘制 OSM 真实轨道（按制式层级排序 + color|weight 分桶批量 stroke，确保高铁/城际不被普速遮盖）
      // 当细节数据尚未覆盖当前视口时，临时回退到 trunk，避免缩放/平移后出现矩形裁切空洞
      if (osmEnabled) {
        const detailCoversView =
          z >= 9 &&
          osmDetail.length > 0 &&
          (!osmDetailBounds || osmDetailBounds.contains(viewBounds))
        const activeSegs = detailCoversView ? osmDetail : osmTrunk
        if (activeSegs.length) {
          const buckets = new Map()
          const bridgeSegs = []
          for (let i = 0; i < activeSegs.length; i++) {
            const seg = activeSegs[i]
            if (seg.maxLon < vMinLon || seg.minLon > vMaxLon || seg.maxLat < vMinLat || seg.minLat > vMaxLat) {
              continue
            }
            const mode = seg.mode
            if ((mode === 'SUBWAY' || mode === 'LIGHT_RAIL') && z < 8) continue
            if (mode === 'FOREST_RAIL' && z < 7) continue
            if (!isRegionalModeVisible(seg.region, mode)) continue

            const color = seg.lineColor || MODE_COLORS[mode] || '#94a3b8'
            const weight = getRailLineWeight(mode, z)
            const order = DRAW_ORDER[mode] || 0
            const tunnelFlag = seg.isTunnel ? 1 : 0
            const key = `${order}|${color}|${weight}|${tunnelFlag}`
            let list = buckets.get(key)
            if (!list) {
              list = []
              buckets.set(key, list)
            }
            list.push(seg.coords)
            if (seg.isBridge && !seg.isTunnel) {
              bridgeSegs.push({ coords: seg.coords, weight })
            }
            collectLineCandidate(seg, color)
          }

          const sortedKeys = Array.from(buckets.keys()).sort()
          ctx.lineCap = 'round'
          ctx.lineJoin = 'round'
          for (let k = 0; k < sortedKeys.length; k++) {
            const key = sortedKeys[k]
            const linesList = buckets.get(key)
            const parts = key.split('|')
            const isTunnel = parts[3] === '1'
            ctx.strokeStyle = parts[1]
            ctx.lineWidth = Number(parts[2])
            ctx.globalAlpha = isTunnel ? baseAlpha * 0.78 : baseAlpha
            ctx.setLineDash(isTunnel ? [1.6, 3.8] : [])
            ctx.beginPath()
            for (let i = 0; i < linesList.length; i++) {
              const coords = linesList[i]
              const p0 = map.latLngToContainerPoint([coords[0][1], coords[0][0]])
              ctx.moveTo(p0.x, p0.y)
              for (let j = 1; j < coords.length; j++) {
                const pj = map.latLngToContainerPoint([coords[j][1], coords[j][0]])
                ctx.lineTo(pj.x, pj.y)
              }
            }
            ctx.stroke()
          }

          // 桥梁两端绘制经典地图风格八字形翼墙标记（>—<）
          if (bridgeSegs.length && z >= 8) {
            const minBridgePx = z >= 11 ? 8 : 11
            ctx.globalAlpha = hasHighlight ? 0.3 : 0.88
            ctx.strokeStyle = '#0f172a'
            ctx.lineWidth = 1.4
            ctx.setLineDash([])
            ctx.beginPath()
            for (let i = 0; i < bridgeSegs.length; i++) {
              const { coords, weight } = bridgeSegs[i]
              const len = coords.length
              if (len < 2) continue
              const p0 = map.latLngToContainerPoint([coords[0][1], coords[0][0]])
              const pLast = map.latLngToContainerPoint([coords[len - 1][1], coords[len - 1][0]])
              if (Math.hypot(pLast.x - p0.x, pLast.y - p0.y) < minBridgePx) continue

              const g = weight * 0.5 + 1.0
              const outLen = 2.8
              const sideLen = 2.6

              // 起点端头（向外）
              let p1 = pLast
              for (let j = 1; j < len; j++) {
                const pj = map.latLngToContainerPoint([coords[j][1], coords[j][0]])
                if (Math.hypot(pj.x - p0.x, pj.y - p0.y) > 0.5) {
                  p1 = pj
                  break
                }
              }
              const d0 = Math.hypot(p1.x - p0.x, p1.y - p0.y)
              if (d0 > 0.1) {
                const ux = (p1.x - p0.x) / d0
                const uy = (p1.y - p0.y) / d0
                const px = -uy
                const py = ux
                ctx.moveTo(p0.x + px * g, p0.y + py * g)
                ctx.lineTo(p0.x + px * (g + sideLen) - ux * outLen, p0.y + py * (g + sideLen) - uy * outLen)
                ctx.moveTo(p0.x - px * g, p0.y - py * g)
                ctx.lineTo(p0.x - px * (g + sideLen) - ux * outLen, p0.y - py * (g + sideLen) - uy * outLen)
              }

              // 终点端头（向外）
              let pPrev = p0
              for (let j = len - 2; j >= 0; j--) {
                const pj = map.latLngToContainerPoint([coords[j][1], coords[j][0]])
                if (Math.hypot(pLast.x - pj.x, pLast.y - pj.y) > 0.5) {
                  pPrev = pj
                  break
                }
              }
              const d1 = Math.hypot(pLast.x - pPrev.x, pLast.y - pPrev.y)
              if (d1 > 0.1) {
                const ux = (pLast.x - pPrev.x) / d1
                const uy = (pLast.y - pPrev.y) / d1
                const px = -uy
                const py = ux
                ctx.moveTo(pLast.x + px * g, pLast.y + py * g)
                ctx.lineTo(
                  pLast.x + px * (g + sideLen) + ux * outLen,
                  pLast.y + py * (g + sideLen) + uy * outLen
                )
                ctx.moveTo(pLast.x - px * g, pLast.y - py * g)
                ctx.lineTo(
                  pLast.x - px * (g + sideLen) + ux * outLen,
                  pLast.y - py * (g + sideLen) + uy * outLen
                )
              }
            }
            ctx.stroke()
          }
        }
      }

      // 2. 绘制未覆盖区域的基准线路
      if (seedLines.length) {
        const showUrban = z >= 7
        const seedBuckets = new Map()
        for (let i = 0; i < seedLines.length; i++) {
          const ln = seedLines[i]
          if (osmCovered.has(ln.region)) continue
          if (ln.maxLon < vMinLon || ln.minLon > vMaxLon || ln.maxLat < vMinLat || ln.minLat > vMaxLat) {
            continue
          }
          if ((ln.mode === 'SUBWAY' || ln.mode === 'LIGHT_RAIL') && !showUrban) continue
          if (!isRegionalModeVisible(ln.region, ln.mode)) continue

          const isTrunk = ln.mode === 'HSR' || ln.mode === 'RAIL'
          const weight = isTrunk ? (z >= 7 ? 3.0 : z <= 5 ? 1.4 : 2.1) : 1.9
          const dashed = ln.mode === 'RAIL' ? 1 : 0
          const key = `${ln.color}|${weight}|${dashed}`
          let list = seedBuckets.get(key)
          if (!list) {
            list = []
            seedBuckets.set(key, list)
          }
          list.push(ln.coords)
          collectLineCandidate(ln, ln.color)
        }

        ctx.globalAlpha = baseAlpha
        for (const [key, linesList] of seedBuckets.entries()) {
          const parts = key.split('|')
          ctx.strokeStyle = parts[0]
          ctx.lineWidth = Number(parts[1])
          ctx.setLineDash(parts[2] === '1' ? [6, 4] : [])
          ctx.beginPath()
          for (let i = 0; i < linesList.length; i++) {
            const coords = linesList[i]
            const p0 = map.latLngToContainerPoint([coords[0][1], coords[0][0]])
            ctx.moveTo(p0.x, p0.y)
            for (let j = 1; j < coords.length; j++) {
              const pj = map.latLngToContainerPoint([coords[j][1], coords[j][0]])
              ctx.lineTo(pj.x, pj.y)
            }
          }
          ctx.stroke()
        }
      }

      // 3. 城市层级换乘虚线
      if (z >= 9 && transferEdges.length) {
        ctx.globalAlpha = hasHighlight ? 0.35 : 0.85
        ctx.strokeStyle = '#facc15'
        ctx.lineWidth = 2
        ctx.setLineDash([4, 4])
        ctx.beginPath()
        for (let i = 0; i < transferEdges.length; i++) {
          const te = transferEdges[i]
          if (
            (te.fromLat < vMinLat || te.fromLat > vMaxLat || te.fromLon < vMinLon || te.fromLon > vMaxLon) &&
            (te.toLat < vMinLat || te.toLat > vMaxLat || te.toLon < vMinLon || te.toLon > vMaxLon)
          ) {
            continue
          }
          const p1 = map.latLngToContainerPoint([te.fromLat, te.fromLon])
          const p2 = map.latLngToContainerPoint([te.toLat, te.toLon])
          ctx.moveTo(p1.x, p1.y)
          ctx.lineTo(p2.x, p2.y)
        }
        ctx.stroke()
      }

      // 4. 按缩放分级 (LOD) + O(1) 像素网格避让绘制主要车站
      ctx.setLineDash([])
      ctx.globalAlpha = hasHighlight ? 0.45 : 0.95
      const lod = getZoomLodConfig(z)
      const hubEnabled = Boolean(globalLayers.hub)
      const stationBuckets = new Map()
      const visibleList = []
      const occupiedCells = lod.minGapPx > 0 ? new Set() : null
      const cellSize = lod.minGapPx || 1

      for (let i = 0; i < stations.length; i++) {
        const st = stations[i]
        if (st.lon < vMinLon || st.lon > vMaxLon || st.lat < vMinLat || st.lat > vMaxLat) {
          continue
        }
        if (!isRegionalModeVisible(st.regionType, st.transportMode)) continue

        const mode = st.transportMode
        const hubLvl = Number(st.hubLevel || 1)
        const isUrban = mode === 'SUBWAY' || mode === 'LIGHT_RAIL' || mode === 'FOREST_RAIL'
        if (isUrban) {
          if (!lod.allowUrban || hubLvl < (lod.urbanMinHub || 1)) continue
        } else if (hubLvl < lod.minHub) {
          continue
        }

        if (!hubEnabled && Number(st.isHub) === 1 && mode !== 'SUBWAY') continue

        const pt = map.latLngToContainerPoint([st.lat, st.lon])
        if (occupiedCells) {
          const gx = Math.floor(pt.x / cellSize)
          const gy = Math.floor(pt.y / cellSize)
          const cellKey = `${gx},${gy}`
          if (occupiedCells.has(cellKey)) continue
          occupiedCells.add(cellKey)
        }

        const isBigHub = hubLvl >= 5
        const r = z >= 11 ? (isBigHub ? 6 : 4) : z >= 8 ? (isBigHub ? 5.2 : 3.4) : isBigHub ? 4.4 : 3.2
        const subwayColor =
          !isBigHub && (mode === 'SUBWAY' || mode === 'LIGHT_RAIL')
            ? resolveSubwayLineColor(st.railSystem, st.regionType, st.lon, st.lat)
            : null
        const fill = isBigHub ? '#facc15' : subwayColor || MODE_COLORS[mode] || '#38bdf8'

        let b = stationBuckets.get(fill)
        if (!b) {
          b = []
          stationBuckets.set(fill, b)
        }
        b.push({ x: pt.x, y: pt.y, r })
        visibleList.push({ st, x: pt.x, y: pt.y, r })
      }

      this._visibleStations = visibleList
      this._visibleLabeledSegs = visibleLabeledSegs
      ctx.strokeStyle = '#0f172a'
      ctx.lineWidth = 1.2
      for (const [fill, pts] of stationBuckets.entries()) {
        ctx.fillStyle = fill
        ctx.beginPath()
        for (let i = 0; i < pts.length; i++) {
          const { x, y, r } = pts[i]
          ctx.moveTo(x + r, y)
          ctx.arc(x, y, r, 0, Math.PI * 2)
        }
        ctx.fill()
        ctx.stroke()
      }

      // 5. 为主要可见车站绘制地图直显站名（带屏幕矩形盒防重叠避让）
      const placedBoxes = []
      if (!hasHighlight && visibleList.length) {
        ctx.font = '600 11px "PingFang SC", "Microsoft YaHei", sans-serif'
        ctx.textBaseline = 'middle'
        ctx.textAlign = 'left'
        ctx.lineWidth = 3
        ctx.strokeStyle = 'rgba(15, 23, 42, 0.9)'
        ctx.fillStyle = '#f8fafc'

        let labelCount = 0
        for (let i = 0; i < visibleList.length && labelCount < lod.maxLabels; i++) {
          const { st, x, y, r } = visibleList[i]
          if (x < 370 && z <= 6) continue // 避让左侧工作台边缘
          const text = formatShortStationLabel(st.name)
          if (!text) continue
          const lx = x + r + 4
          const ly = y
          const w = text.length * 11 + 6
          const h = 15
          const box = [lx - 2, ly - h / 2, lx + w, ly + h / 2]

          let overlap = false
          for (let k = 0; k < placedBoxes.length; k++) {
            const pb = placedBoxes[k]
            if (box[0] < pb[2] && box[2] > pb[0] && box[1] < pb[3] && box[3] > pb[1]) {
              overlap = true
              break
            }
          }
          if (overlap) continue

          placedBoxes.push(box)
          ctx.strokeText(text, lx, ly)
          ctx.fillText(text, lx, ly)
          labelCount++
        }
      }

      // 6. 为可见线路绘制名称胶囊标签（按制式优先级 + 同名间距去重 + 与站名/其他线路防重叠）
      if (!hasHighlight && lineLabelsEnabled && lineCandidateMap.size) {
        const candidates = Array.from(lineCandidateMap.values()).sort((a, b) => {
          if (b.prio !== a.prio) return b.prio - a.prio
          return b.approxPx - a.approxPx
        })

        ctx.font = '600 10px "PingFang SC", "Microsoft YaHei", sans-serif'
        ctx.textBaseline = 'middle'
        ctx.textAlign = 'center'
        ctx.lineWidth = 1.2
        ctx.globalAlpha = 0.94

        const sameNamePlaced = new Map()
        const gapSq = lineCfg.sameNameGapPx * lineCfg.sameNameGapPx
        let placedLineCount = 0

        for (let i = 0; i < candidates.length && placedLineCount < lineCfg.maxLabels; i++) {
          const cand = candidates[i]
          const { seg, color, midLon, midLat } = cand
          const coords = seg.coords

          // 选取最靠近视口内线段中点的真实顶点，保证标签贴在线路上且位于视口内
          let bestIdx = coords.length >> 1
          let bestDist = Infinity
          for (let j = 0; j < coords.length; j++) {
            const lon = coords[j][0]
            const lat = coords[j][1]
            if (lon < svMinLon || lon > svMaxLon || lat < svMinLat || lat > svMaxLat) continue
            const d = (lon - midLon) * (lon - midLon) + (lat - midLat) * (lat - midLat)
            if (d < bestDist) {
              bestDist = d
              bestIdx = j
            }
          }
          const pt = map.latLngToContainerPoint([coords[bestIdx][1], coords[bestIdx][0]])
          const cx = pt.x
          const cy = pt.y
          if (cx < 44 || cx > size.x - 44 || cy < 28 || cy > size.y - 38) continue
          if (cx < 370 && z <= 6) continue

          const prevPts = sameNamePlaced.get(seg.label)
          if (prevPts) {
            let tooClose = false
            for (let k = 0; k < prevPts.length; k++) {
              const dx = prevPts[k][0] - cx
              const dy = prevPts[k][1] - cy
              if (dx * dx + dy * dy < gapSq) {
                tooClose = true
                break
              }
            }
            if (tooClose) continue
          }

          const displayText = seg.label.length > 16 ? `${seg.label.slice(0, 15)}…` : seg.label
          const textW = ctx.measureText(displayText).width
          const pillW = textW + 10
          const pillH = 16
          const box = [cx - pillW / 2 - 2, cy - pillH / 2 - 2, cx + pillW / 2 + 2, cy + pillH / 2 + 2]

          let overlap = false
          for (let k = 0; k < placedBoxes.length; k++) {
            const pb = placedBoxes[k]
            if (box[0] < pb[2] && box[2] > pb[0] && box[1] < pb[3] && box[3] > pb[1]) {
              overlap = true
              break
            }
          }
          if (overlap) continue

          placedBoxes.push(box)
          if (prevPts) {
            prevPts.push([cx, cy])
          } else {
            sameNamePlaced.set(seg.label, [[cx, cy]])
          }

          drawRoundedRect(ctx, cx - pillW / 2, cy - pillH / 2, pillW, pillH, 4)
          ctx.fillStyle = 'rgba(15, 23, 42, 0.86)'
          ctx.fill()
          ctx.strokeStyle = color
          ctx.stroke()
          ctx.fillStyle = '#f8fafc'
          ctx.fillText(displayText, cx, cy + 0.5)
          placedLineCount++
        }
      }

      ctx.globalAlpha = 1
    }
  })

  return new RailCanvasLayer()
}
