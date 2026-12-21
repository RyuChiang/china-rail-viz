/**
 * 根据出发点与可达站点集合，生成贴合铁路走廊走向的平滑等时圈多边形（[lat, lon][]）
 * 算法：以出发站为原点划分 36 个极坐标扇区，取各扇区最远点（空扇区按邻近插值并适度内收），
 * 再执行 2 轮 Chaikin 曲线平滑，避免纯凸包过度膨胀，同时自然呈现高铁放射走廊轮廓。
 */
export function buildIsochronePolygon(origin, points, padDeg = 0.14) {
  if (!origin || !points || points.length === 0) return []

  const oLat = origin.lat
  const oLon = origin.lon
  const cosLat = Math.max(0.35, Math.cos((oLat * Math.PI) / 180))

  // 若点数极少，生成一个小椭圆缓冲圈
  if (points.length < 3) {
    let maxR = padDeg
    for (const p of points) {
      const dx = (p.lon - oLon) * cosLat
      const dy = p.lat - oLat
      maxR = Math.max(maxR, Math.hypot(dx, dy) + padDeg * 0.8)
    }
    const ring = []
    for (let i = 0; i < 24; i++) {
      const ang = (i / 24) * Math.PI * 2
      ring.push([oLat + Math.sin(ang) * maxR, oLon + (Math.cos(ang) * maxR) / cosLat])
    }
    return ring
  }

  const SECTORS = 36
  const maxDist = new Array(SECTORS).fill(0)
  const hasPoint = new Array(SECTORS).fill(false)

  for (const p of points) {
    const dx = (p.lon - oLon) * cosLat
    const dy = p.lat - oLat
    const r = Math.hypot(dx, dy)
    if (r < 1e-4) continue
    let ang = Math.atan2(dy, dx)
    if (ang < 0) ang += Math.PI * 2
    const idx = Math.floor((ang / (Math.PI * 2)) * SECTORS) % SECTORS
    if (r > maxDist[idx]) {
      maxDist[idx] = r
      hasPoint[idx] = true
    }
  }

  // 对空扇区：找左右最近有值扇区做加权插值并适度内收，形成自然的放射状包络
  const filled = new Array(SECTORS).fill(0)
  for (let i = 0; i < SECTORS; i++) {
    if (hasPoint[i]) {
      filled[i] = maxDist[i] + padDeg
      continue
    }
    let leftDist = 0
    let leftSteps = SECTORS
    for (let s = 1; s < SECTORS; s++) {
      const j = (i - s + SECTORS) % SECTORS
      if (hasPoint[j]) {
        leftDist = maxDist[j]
        leftSteps = s
        break
      }
    }
    let rightDist = 0
    let rightSteps = SECTORS
    for (let s = 1; s < SECTORS; s++) {
      const j = (i + s) % SECTORS
      if (hasPoint[j]) {
        rightDist = maxDist[j]
        rightSteps = s
        break
      }
    }
    const gap = leftSteps + rightSteps
    if (gap === 0 || leftSteps === SECTORS) {
      filled[i] = padDeg
    } else {
      const interp = (leftDist * rightSteps + rightDist * leftSteps) / gap
      // 扇区缺口越大，向内收缩越明显，避免把无铁路的空白区包进来
      const shrink = Math.max(0.28, 1 - Math.min(leftSteps, rightSteps) * 0.14)
      filled[i] = Math.max(padDeg * 0.9, interp * shrink + padDeg * 0.5)
    }
  }

  let ring = []
  for (let i = 0; i < SECTORS; i++) {
    const ang = ((i + 0.5) / SECTORS) * Math.PI * 2
    const r = filled[i]
    ring.push([oLat + Math.sin(ang) * r, oLon + (Math.cos(ang) * r) / cosLat])
  }

  // 2 轮 Chaikin 平滑
  for (let iter = 0; iter < 2; iter++) {
    const next = []
    const n = ring.length
    for (let i = 0; i < n; i++) {
      const p0 = ring[i]
      const p1 = ring[(i + 1) % n]
      next.push([p0[0] * 0.75 + p1[0] * 0.25, p0[1] * 0.75 + p1[1] * 0.25])
      next.push([p0[0] * 0.25 + p1[0] * 0.75, p0[1] * 0.25 + p1[1] * 0.75])
    }
    ring = next
  }

  return ring
}

/**
 * 在多边形上找最北（纬度最高）的点用于放置圈层标签
 */
export function getNorthAnchor(ring) {
  if (!ring || !ring.length) return null
  let best = ring[0]
  for (const pt of ring) {
    if (pt[0] > best[0]) best = pt
  }
  return best
}
