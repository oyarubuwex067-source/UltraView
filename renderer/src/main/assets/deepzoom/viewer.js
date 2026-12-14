(() => {
  'use strict';

  const message = document.getElementById('message');
  const cropLayer = document.getElementById('crop-layer');
  const cropBox = document.getElementById('crop-box');
  const cropSize = document.getElementById('crop-size');
  const holder = document.getElementById('viewer');
  let viewer, image, crop, drag;
  const startingAt = performance.now();
  let metadataMs = null, firstTileMs = null, failedTileLoads = 0;
  const info = { state: 'loading', width: 0, height: 0, firstTile: false, error: null };
  const clamp = (x, low, high) => Math.max(low, Math.min(high, x));
  const point = (x, y) => new OpenSeadragon.Point(x, y);
  const dpr = () => window.devicePixelRatio || 1;
  const normalizeRotation = degrees => ((degrees % 360) + 360) % 360;
  const isQuarterTurn = n => Number.isFinite(n) && n % 90 === 0;

  function getBounds(points) {
    return {
      left: Math.min(...points.map(p => p.x)),
      top: Math.min(...points.map(p => p.y)),
      right: Math.max(...points.map(p => p.x)),
      bottom: Math.max(...points.map(p => p.y))
    };
  }

  function rectangleCorners(left, top, right, bottom) {
    return [
      point(left, top), point(right, top), point(left, bottom), point(right, bottom)
    ];
  }

  function sourceCropCorners() {
    return rectangleCorners(crop.left, crop.top, crop.right, crop.bottom)
      .map(p => image.imageToViewerElementCoordinates(p));
  }

  // x/y are source pixel coordinates at the viewport center, zoom is physical
  // display pixels per source pixel, rotation is clockwise degrees [0, 360).
  function viewState() {
    if (!image) return null;
    const v = viewer.viewport;
    const center = image.viewportToImageCoordinates(v.getCenter(true), true);
    return { x: center.x, y: center.y, zoom: image.viewportToImageZoom(v.getZoom(true)) * dpr(),
      rotation: normalizeRotation(v.getRotation(true)) };
  }

  function restoreViewState(state) {
    if (!image || !state || !Number.isFinite(state.x) || !Number.isFinite(state.y) ||
        !Number.isFinite(state.zoom) || state.zoom <= 0 || !isQuarterTurn(state.rotation)) return false;
    stopDrag();
    const v = viewer.viewport;
    v.setRotation(normalizeRotation(state.rotation), true);
    syncZoomLimits();
    const worldCenter = image.imageToViewportCoordinates(
      point(clamp(state.x, 0, info.width), clamp(state.y, 0, info.height)), true);
    const zoom = clamp(image.imageToViewportZoom(state.zoom / dpr()), v.getMinZoom(), v.getMaxZoom());
    v.zoomTo(zoom, null, true);
    v.panTo(worldCenter, true);
    v.applyConstraints(true);
    viewer.forceRedraw();
    paintCrop();
    return true;
  }

  function rotate(degreesDelta) {
    const state = viewState();
    if (!state || !isQuarterTurn(degreesDelta)) return false;
    state.rotation = normalizeRotation(state.rotation + degreesDelta);
    return restoreViewState(state) ? state.rotation : false;
  }

  function diagnostics() {
    const cache = viewer && viewer.tileCache;
    const drawer = viewer && viewer.drawer;
    return { renderer: drawer?.getType() ?? null, dpr: dpr(), metadataMs, firstTileMs,
      failedTileLoads,
      cachedTileCount: typeof cache?.numTilesLoaded === 'function' ? cache.numTilesLoaded() : null,
      visibleTileCount: image ? image.getTilesToDraw().length : null };
  }

  function fail(detail) {
    info.state = 'error';
    info.error = detail;
    message.textContent = detail;
    message.hidden = false;
  }

  function cropPixels() {
    if (!crop) return null;
    const x = clamp(Math.floor(crop.left), 0, info.width - 1);
    const y = clamp(Math.floor(crop.top), 0, info.height - 1);
    const r = clamp(Math.ceil(crop.right), x + 1, info.width);
    const b = clamp(Math.ceil(crop.bottom), y + 1, info.height);
    return { x, y, width: r - x, height: b - y };
  }

  function stopDrag() {
    if (drag && cropLayer.hasPointerCapture(drag.pointerId)) {
      cropLayer.releasePointerCapture(drag.pointerId);
    }
    drag = null;
  }

  function endCrop() {
    stopDrag();
    crop = null;
    cropLayer.hidden = true;
    if (viewer) viewer.setMouseNavEnabled(true);
  }

  function paintCrop() {
    if (!crop || !image) return;
    const { left, top, right, bottom } = getBounds(sourceCropCorners());
    Object.assign(cropBox.style, {
      left: left + 'px', top: top + 'px',
      width: (right - left) + 'px',
      height: (bottom - top) + 'px'
    });
    const px = cropPixels();
    cropSize.textContent = px.width.toLocaleString() + ' × ' + px.height.toLocaleString();
  }

  function syncZoomLimits() {
    if (!image) return;
    const nativeZoom = image.imageToViewportZoom(1 / dpr());
    viewer.viewport.minZoomLevel = Math.min(nativeZoom, viewer.viewport.getHomeZoom() * 0.88);
  }

  function beginCrop() {
    if (!image) return false;
    if (crop) return true;
    const e = holder.getBoundingClientRect();
    const visible = getBounds(rectangleCorners(0, 0, e.width, e.height)
      .map(p => image.viewerElementToImageCoordinates(p)));
    const l = clamp(visible.left, 0, info.width - 1);
    const t = clamp(visible.top, 0, info.height - 1);
    const r = clamp(visible.right, l + 1, info.width);
    const d = clamp(visible.bottom, t + 1, info.height);
    const ix = Math.max(0, (r - l - 1) * 0.1);
    const iy = Math.max(0, (d - t - 1) * 0.1);
    crop = { left: l + ix, top: t + iy, right: r - ix, bottom: d - iy };
    cropLayer.hidden = false;
    viewer.setMouseNavEnabled(false);
    paintCrop();
    return true;
  }

  function locatePointer(e) {
    const b = holder.getBoundingClientRect();
    const x = e.clientX - b.left, y = e.clientY - b.top;
    const p = image.viewerElementToImageCoordinates(point(x, y));
    return { x, y, ix: clamp(p.x, 0, info.width), iy: clamp(p.y, 0, info.height) };
  }

  function modeAt(p, radius) {
    const sourceHandles = ['nw', 'ne', 'sw', 'se'];
    const corners = sourceCropCorners();
    let closest = null, distance = radius;
    for (const [index, { x, y }] of corners.entries()) {
      const mode = sourceHandles[index];
      const d = Math.hypot(p.x - x, p.y - y);
      if (d <= distance) { distance = d; closest = mode; }
    }
    if (closest) return closest;
    return p.ix >= crop.left && p.ix <= crop.right &&
      p.iy >= crop.top && p.iy <= crop.bottom ? 'move' : 'new';
  }

  cropLayer.addEventListener('pointerdown', (e) => {
    if (!crop || drag || e.button !== 0) return;
    const p = locatePointer(e);
    drag = { mode: modeAt(p, e.pointerType === 'touch' ? 28 : 19),
      origin: p, box: { ...crop }, pointerId: e.pointerId };
    cropLayer.setPointerCapture(e.pointerId);
    e.preventDefault();
  });

  cropLayer.addEventListener('pointermove', (e) => {
    if (!drag || drag.pointerId !== e.pointerId) return;
    const p = locatePointer(e);
    const { mode, origin, box } = drag;
    if (mode === 'move') {
      const dx = clamp(p.ix - origin.ix, -box.left, info.width - box.right);
      const dy = clamp(p.iy - origin.iy, -box.top, info.height - box.bottom);
      crop = { left: box.left + dx, top: box.top + dy, right: box.right + dx, bottom: box.bottom + dy };
    } else if (mode === 'new') {
      const x = clamp(Math.min(p.ix, origin.ix), 0, info.width - 1);
      const y = clamp(Math.min(p.iy, origin.iy), 0, info.height - 1);
      crop = { left: x, top: y, right: Math.max(x + 1, p.ix, origin.ix), bottom: Math.max(y + 1, p.iy, origin.iy) };
    } else {
      crop = { ...box };
      if (mode.includes('w')) crop.left = clamp(p.ix, 0, box.right - 1);
      else crop.right = clamp(p.ix, box.left + 1, info.width);
      if (mode.includes('n')) crop.top = clamp(p.iy, 0, box.bottom - 1);
      else crop.bottom = clamp(p.iy, box.top + 1, info.height);
    }
    paintCrop();
    e.preventDefault();
  });

  ['pointerup', 'pointercancel', 'lostpointercapture'].forEach((name) => {
    cropLayer.addEventListener(name, (e) => {
      if (drag && drag.pointerId === e.pointerId) drag = null;
    });
  });

  window.UltraView = Object.freeze({
    fit() {
      if (!image) return false;
      viewer.viewport.goHome(true);
      paintCrop();
      return true;
    },
    actualSize() {
      if (!image) return false;
      syncZoomLimits();
      const i = image.imageToViewportZoom(1 / dpr());
      viewer.viewport.zoomTo(i, null, true);
      viewer.viewport.applyConstraints(true);
      paintCrop();
      return true;
    },
    rotate,
    viewState,
    restoreViewState,
    diagnostics,
    beginCrop,
    cancelCrop() { endCrop(); return true; },
    commitCrop() { const result = cropPixels(); endCrop(); return result; },
    trimCache() {
      if (!image) return false;
      image.reset();
      viewer.forceRedraw();
      return true;
    },
    status() { return { ...info, cropping: !!crop }; }
  });

  const params = new URLSearchParams(location.search);
  if (params.get('controls') === '1') {
    document.getElementById('controls').hidden = false;
    document.getElementById('fit').addEventListener('click', () => window.UltraView.fit());
    document.getElementById('actual-size').addEventListener('click', () => window.UltraView.actualSize());
  }
  const input = params.get('dzi');
  if (!input || !input.startsWith('/') || input.startsWith('//')) {
    fail('没有可显示的 Deep Zoom 图像。');
    return;
  }
  let target;
  try { target = new URL(input, location.origin); } catch (_) {
    fail('图像地址无效。');
    return;
  }
  if (target.origin !== location.origin || target.hash || !target.pathname.endsWith('.dzi')) {
    fail('仅允许打开当前页面内的 Deep Zoom 图像。');
    return;
  }

  // OpenSeadragon 6.1.1 snaps PNG rectangles before rotating the canvas.
  // For a quarter turn the final translation is (cx +/- cy, cy -/+ cx).
  // Mixed odd/even backing sizes make both translations half-integral,
  // so clearing and drawing adjacent tiles can expose the background.
  // Match the pivot parity on this drawer only, on every frame (including
  // transient fullscreen sizes). Keep the canvas and zoom at native scale.
  function alignQuarterTurns(drawer) {
    if (drawer.getType() !== 'canvas' || typeof drawer._getCanvasCenter !== 'function') return;
    const getCenter = drawer._getCanvasCenter;
    drawer._getCanvasCenter = function () {
      const center = getCenter.call(this);
      const angle = this.viewport.getRotation(true);
      if (Math.abs(angle % 180) !== 90) return center;
      const shift = center.x - center.y;
      return point(center.x, center.x - Math.round(shift));
    };
  }

  function restoreInitialView() {
    if (location.origin !== 'https://appassets.androidplatform.net') return;
    const raw = params.get('view');
    if (!raw || raw.length > 512) return;
    let saved;
    try { saved = JSON.parse(raw); } catch (_) { return; }
    restoreViewState(saved);
  }

  async function earlySource() {
    const rawMin = params.get('minlevel');
    if (location.origin !== 'https://appassets.androidplatform.net' ||
        rawMin === null || !/^[0-8]$/.test(rawMin)) return target.href;
    // The Android handler can synthesize this small same-origin descriptor
    // and generate contiguous levels on demand, without generating L0–L7.
    const response = await fetch(target.href, { mode: 'same-origin', redirect: 'error' });
    if (!response.ok) throw new Error('Invalid early descriptor');
    const xml = new DOMParser().parseFromString(await response.text(), 'application/xml');
    const spec = xml.documentElement;
    if (xml.doctype || spec.localName !== 'Image' ||
        !/^https?:\/\/schemas\.microsoft\.com\/deepzoom\/200[89]$/.test(spec.namespaceURI || '')) {
      throw new Error('Invalid early descriptor');
    }
    const size = Array.from(spec.children).find(child => child.localName === 'Size');
    function integer(el, name) {
      const value = el?.getAttribute(name);
      if (!/^[0-9]+$/.test(value || '')) throw new Error('Missing DZI field');
      const number = Number(value);
      if (!Number.isSafeInteger(number)) throw new Error('Invalid DZI field');
      return number;
    }
    const width = integer(size, 'Width'), height = integer(size, 'Height');
    const tileSize = integer(spec, 'TileSize'), tileOverlap = integer(spec, 'Overlap');
    const fileFormat = spec.getAttribute('Format');
    if (!width || !height || !tileSize || tileOverlap >= tileSize ||
        !['png', 'jpg', 'jpeg'].includes(fileFormat)) throw new Error('Invalid DZI geometry');
    const maxLevel = Math.ceil(Math.log2(Math.max(width, height)));
    const minLevel = Math.min(Number(rawMin), maxLevel);
    const tilesUrl = new URL(target.pathname.replace(/\.dzi$/, '_files/'), target.origin).href;
    return new OpenSeadragon.DziTileSource({ width, height, tileSize, tileOverlap, minLevel, maxLevel,
      tilesUrl, fileFormat, queryParams: target.search });
  }

  try {
    const memory = Number(navigator.deviceMemory);
    const lowMemory = Number.isFinite(memory) && memory <= 4;
    // Keep the in-flight limit at four. Feed it without waiting for a frame per tile.
    // TIFF region reads share a single decoder, so avoid piling up work there.
    const region = params.has('minlevel');
    const tileBudget = lowMemory ? 48 : memory >= 8 ? 96 : 72;
    viewer = OpenSeadragon({
      element: holder,
      drawer: 'canvas',
      // PNG gutters are valid neighboring pixels, not extra layers. Snap
      // both the clear and draw extents to device pixels during all frames.
      // Otherwise Canvas clearing/drawing rectangles at fractional edges can
      // expose the background even where two valid guttered tiles overlap.
      subPixelRoundingForTransparency: OpenSeadragon.SUBPIXEL_ROUNDING_OCCURRENCES.ALWAYS,
      showNavigationControl: false,
      showNavigator: false,
      showSequenceControl: false,
      showHomeControl: false,
      showFullPageControl: false,
      showReferenceStrip: false,
      gestureSettingsMouse: { clickToZoom: false, dblClickToZoom: true, scrollToZoom: true },
      gestureSettingsTouch: { clickToZoom: false, dblClickToZoom: true, pinchToZoom: true },
      minZoomImageRatio: 0.88,
      maxZoomPixelRatio: 8,
      visibilityRatio: 0.6,
      constrainDuringPan: true,
      immediateRender: false,
      maxImageCacheCount: tileBudget,
      maxTilesPerFrame: region ? 1 : lowMemory ? 2 : 4,
      imageLoaderLimit: 4,
      timeout: 20000,
      animationTime: 0.22,
      // Finer tile replaces its fallback, rather than alpha-compositing
      // two levels of the same partially transparent source.
      blendTime: 0
    });
    alignQuarterTurns(viewer.drawer);
    viewer.addHandler('open', () => {
      image = viewer.world.getItemAt(0);
      if (!image) { fail('图像描述为空。'); return; }
      const size = image.getContentSize();
      info.width = size.x;
      info.height = size.y;
      info.state = 'ready';
      metadataMs = performance.now() - startingAt;
      syncZoomLimits();
      restoreInitialView();
    });
    viewer.addHandler('open-failed', () => fail('无法读取 Deep Zoom 图像描述。'));
    viewer.addHandler('tile-drawn', () => {
      if (!info.firstTile) {
        info.firstTile = true;
        firstTileMs = performance.now() - startingAt;
        message.hidden = true;
      }
    });
    viewer.addHandler('tile-load-failed', () => {
      failedTileLoads++;
      if (info.firstTile || info.state === 'error') return;
      message.textContent = '正在读取图像块…';
    });
    ['animation', 'resize', 'viewport-change', 'update-viewport'].forEach((event) =>
      viewer.addHandler(event, paintCrop)
    );
    earlySource().then(source => viewer.open(source))
      .catch(() => fail('无法读取 Deep Zoom 图像描述。'));
  } catch (_) {
    fail('无法启动图像浏览器。');
  }
})();
