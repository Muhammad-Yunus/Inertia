import type {Anchor, BuildingBundle, Floor, NavNode, Point2D, WallPolygon} from '../types/ips';

export function getFloorCadSize(floor?: Floor): {widthPx: number; heightPx: number} {
  return {
    widthPx: floor && floor.cadWidthPx > 0 ? floor.cadWidthPx : 760,
    heightPx: floor && floor.cadHeightPx > 0 ? floor.cadHeightPx : 440,
  };
}

export function pxToWorld(px: Point2D, floor: Floor): Point2D {
  const scale = floor.helmertScale > 0 && Number.isFinite(floor.helmertScale) ? floor.helmertScale : 0.1;
  const rad = ((floor.helmertRotationDeg || 0) * Math.PI) / 180;
  const cosR = Math.cos(rad);
  const sinR = Math.sin(rad);
  const x = scale * (px.x * cosR - px.y * sinR) + (floor.helmertTx || 0);
  const y = scale * (px.x * sinR + px.y * cosR) + (floor.helmertTy || 0);
  return {
    x: Math.round(x * 100) / 100,
    y: Math.round(y * 100) / 100,
  };
}

export function worldToPx(world: Point2D, floor: Floor): Point2D {
  const scale = floor.helmertScale > 0 && Number.isFinite(floor.helmertScale) ? floor.helmertScale : 0.1;
  const rad = ((floor.helmertRotationDeg || 0) * Math.PI) / 180;
  const cosR = Math.cos(rad);
  const sinR = Math.sin(rad);
  const dx = (world.x - (floor.helmertTx || 0)) / scale;
  const dy = (world.y - (floor.helmertTy || 0)) / scale;
  return {
    x: dx * cosR + dy * sinR,
    y: -dx * sinR + dy * cosR,
  };
}

export function getFloorCadCornersWorld(floor: Floor): [Point2D, Point2D, Point2D, Point2D] {
  const {widthPx, heightPx} = getFloorCadSize(floor);
  return [
    pxToWorld({x: 0, y: 0}, floor),
    pxToWorld({x: widthPx, y: 0}, floor),
    pxToWorld({x: widthPx, y: heightPx}, floor),
    pxToWorld({x: 0, y: heightPx}, floor),
  ];
}

export function getWorldBounds(
  floors: Floor[],
  walls: WallPolygon[],
  nodes: NavNode[],
  anchors: Anchor[],
): {minX: number; maxX: number; minY: number; maxY: number; centerX: number; centerY: number; spanX: number; spanY: number} {
  let minX = Number.POSITIVE_INFINITY;
  let maxX = Number.NEGATIVE_INFINITY;
  let minY = Number.POSITIVE_INFINITY;
  let maxY = Number.NEGATIVE_INFINITY;

  const expand = (x: number, y: number) => {
    if (!Number.isFinite(x) || !Number.isFinite(y)) return;
    if (x < minX) minX = x;
    if (x > maxX) maxX = x;
    if (y < minY) minY = y;
    if (y > maxY) maxY = y;
  };

  floors.forEach((f) => {
    getFloorCadCornersWorld(f).forEach((pt) => expand(pt.x, pt.y));
  });
  walls.forEach((w) => w.points.forEach((pt) => expand(pt.x, pt.y)));
  nodes.forEach((n) => expand(n.xM, n.yM));
  anchors.forEach((a) => expand(a.xM, a.yM));

  if (!Number.isFinite(minX) || !Number.isFinite(maxX)) {
    minX = 0;
    maxX = 76;
    minY = 0;
    maxY = 44;
  }

  const spanX = Math.max(8, maxX - minX);
  const spanY = Math.max(8, maxY - minY);
  return {
    minX,
    maxX,
    minY,
    maxY,
    centerX: (minX + maxX) / 2,
    centerY: (minY + maxY) / 2,
    spanX,
    spanY,
  };
}

export function getBundleBounds(bundle: BuildingBundle) {
  return getWorldBounds(bundle.floors, bundle.walls, bundle.nodes, bundle.anchors);
}
