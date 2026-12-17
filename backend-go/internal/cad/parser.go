package cad

import (
	"bytes"
	"encoding/xml"
	"fmt"
	"image"
	_ "image/jpeg"
	_ "image/png"
	"io"
	"math"
	"regexp"
	"strconv"
	"strings"

	"inertia-ips/backend/internal/models"
)

type ProcessedAsset struct {
	RenderBytes []byte
	RenderMime  string
	RenderExt   string
	WidthPx     int
	HeightPx    int
}

type FloorHelmert struct {
	Scale       float64
	RotationDeg float64
	Tx          float64
	Ty          float64
}

type ExtractedWall struct {
	Label  string
	Points []models.Point2D
}

type dxfSegment struct {
	x1, y1, x2, y2 float64
}

type dxfCircle struct {
	cx, cy, r float64
}

// ProcessCADAsset inspects uploaded CAD assets (.svg, .png, .jpg/.jpeg, .dxf),
// extracts real pixel dimensions, and converts ASCII DXF entities into an SVG
// floor plan so both 2D browser rendering and 3D floor-slab texturing work seamlessly.
func ProcessCADAsset(ext string, raw []byte) (*ProcessedAsset, error) {
	switch ext {
	case ".png", ".jpg", ".jpeg":
		cfg, _, err := image.DecodeConfig(bytes.NewReader(raw))
		if err != nil || cfg.Width <= 0 || cfg.Height <= 0 {
			return nil, fmt.Errorf("unable to decode raster floor plan dimensions")
		}
		mime := "image/png"
		if ext == ".jpg" || ext == ".jpeg" {
			mime = "image/jpeg"
		}
		return &ProcessedAsset{
			RenderBytes: raw,
			RenderMime:  mime,
			RenderExt:   ext,
			WidthPx:     clampDim(cfg.Width),
			HeightPx:    clampDim(cfg.Height),
		}, nil

	case ".svg":
		w, h := parseSVGDimensions(raw)
		return &ProcessedAsset{
			RenderBytes: raw,
			RenderMime:  "image/svg+xml",
			RenderExt:   ".svg",
			WidthPx:     w,
			HeightPx:    h,
		}, nil

	case ".dxf":
		svgBytes, w, h, err := convertDXFToSVG(raw)
		if err != nil {
			return nil, err
		}
		return &ProcessedAsset{
			RenderBytes: svgBytes,
			RenderMime:  "image/svg+xml",
			RenderExt:   ".svg",
			WidthPx:     w,
			HeightPx:    h,
		}, nil

	default:
		return nil, fmt.Errorf("unsupported CAD extension: %s", ext)
	}
}

func clampDim(v int) int {
	if v < 100 {
		return 100
	}
	if v > 12000 {
		return 12000
	}
	return v
}

var numUnitRe = regexp.MustCompile(`^\s*([+-]?\d+(?:\.\d+)?)`)

func isFinite(v float64) bool {
	return !math.IsNaN(v) && !math.IsInf(v, 0)
}

func parseDimensionNumber(raw string) float64 {
	m := numUnitRe.FindStringSubmatch(raw)
	if len(m) < 2 {
		return 0
	}
	v, err := strconv.ParseFloat(m[1], 64)
	if err != nil || !isFinite(v) {
		return 0
	}
	return v
}

func parseSVGDimensions(raw []byte) (int, int) {
	dec := xml.NewDecoder(bytes.NewReader(raw))
	dec.Entity = xml.HTMLEntity
	for {
		tok, err := dec.Token()
		if err != nil {
			break
		}
		se, ok := tok.(xml.StartElement)
		if !ok {
			continue
		}
		if strings.EqualFold(se.Name.Local, "svg") {
			var vbW, vbH, attrW, attrH float64
			for _, attr := range se.Attr {
				switch strings.ToLower(attr.Name.Local) {
				case "viewbox":
					fields := strings.Fields(strings.ReplaceAll(attr.Value, ",", " "))
					if len(fields) == 4 {
						vbW = parseDimensionNumber(fields[2])
						vbH = parseDimensionNumber(fields[3])
					}
				case "width":
					if !strings.Contains(attr.Value, "%") {
						attrW = parseDimensionNumber(attr.Value)
					}
				case "height":
					if !strings.Contains(attr.Value, "%") {
						attrH = parseDimensionNumber(attr.Value)
					}
				}
			}
			w := vbW
			h := vbH
			if w <= 0 || h <= 0 {
				w = attrW
				h = attrH
			}
			if w > 0 && h > 0 {
				return clampDim(int(math.Round(w))), clampDim(int(math.Round(h)))
			}
			break
		}
	}
	return 760, 440
}

func parseDXFEntities(raw []byte) ([]dxfSegment, []dxfCircle, error) {
	// Reject binary DXF ("AutoCAD Binary DXF") explicitly with clear error
	if bytes.HasPrefix(raw, []byte("AutoCAD Binary DXF")) {
		return nil, nil, fmt.Errorf("binary DXF is not supported; export CAD as ASCII DXF or SVG")
	}

	lines := strings.Split(strings.ReplaceAll(string(raw), "\r\n", "\n"), "\n")
	type pair struct {
		code int
		val  string
	}
	pairs := make([]pair, 0, len(lines)/2)
	for i := 0; i+1 < len(lines); i += 2 {
		c, err := strconv.Atoi(strings.TrimSpace(lines[i]))
		if err != nil {
			continue
		}
		pairs = append(pairs, pair{code: c, val: strings.TrimSpace(lines[i+1])})
	}

	var segments []dxfSegment
	var circles []dxfCircle

	inEntities := false
	curSectionWaitName := false
	curEntity := ""

	// Entity accumulators
	var x1, y1, x2, y2 float64
	var hasX1, hasY1, hasX2, hasY2 bool
	var cx, cy, r float64
	var polyPts [][2]float64
	var polyClosed bool
	var curVx, curVy float64
	var hasVx, hasVy bool
	var inLegacyPoly bool
	var legacyPts [][2]float64
	var legacyClosed bool

	flushEntity := func() {
		switch curEntity {
		case "LINE":
			if hasX1 && hasY1 && hasX2 && hasY2 && math.Hypot(x2-x1, y2-y1) > 1e-4 {
				segments = append(segments, dxfSegment{x1, y1, x2, y2})
			}
		case "LWPOLYLINE":
			if hasVx && hasVy {
				polyPts = append(polyPts, [2]float64{curVx, curVy})
			}
			for i := 0; i+1 < len(polyPts); i++ {
				a, b := polyPts[i], polyPts[i+1]
				if math.Hypot(b[0]-a[0], b[1]-a[1]) > 1e-4 {
					segments = append(segments, dxfSegment{a[0], a[1], b[0], b[1]})
				}
			}
			if polyClosed && len(polyPts) >= 3 {
				a, b := polyPts[len(polyPts)-1], polyPts[0]
				if math.Hypot(b[0]-a[0], b[1]-a[1]) > 1e-4 {
					segments = append(segments, dxfSegment{a[0], a[1], b[0], b[1]})
				}
			}
		case "CIRCLE":
			if hasX1 && hasY1 && r > 1e-4 {
				circles = append(circles, dxfCircle{cx: cx, cy: cy, r: r})
			}
		case "VERTEX":
			if inLegacyPoly && hasVx && hasVy {
				legacyPts = append(legacyPts, [2]float64{curVx, curVy})
			}
		case "SEQEND":
			if inLegacyPoly {
				for i := 0; i+1 < len(legacyPts); i++ {
					a, b := legacyPts[i], legacyPts[i+1]
					if math.Hypot(b[0]-a[0], b[1]-a[1]) > 1e-4 {
						segments = append(segments, dxfSegment{a[0], a[1], b[0], b[1]})
					}
				}
				if legacyClosed && len(legacyPts) >= 3 {
					a, b := legacyPts[len(legacyPts)-1], legacyPts[0]
					if math.Hypot(b[0]-a[0], b[1]-a[1]) > 1e-4 {
						segments = append(segments, dxfSegment{a[0], a[1], b[0], b[1]})
					}
				}
				inLegacyPoly = false
				legacyPts = nil
				legacyClosed = false
			}
		}

		hasX1, hasY1, hasX2, hasY2 = false, false, false, false
		hasVx, hasVy = false, false
		polyPts = nil
		polyClosed = false
		r = 0
	}

	for _, p := range pairs {
		if p.code == 0 {
			flushEntity()
			if p.val == "SECTION" {
				curSectionWaitName = true
				curEntity = ""
				continue
			}
			if p.val == "ENDSEC" {
				inEntities = false
				curEntity = ""
				continue
			}
			if inEntities {
				curEntity = strings.ToUpper(p.val)
				if curEntity == "POLYLINE" {
					inLegacyPoly = true
					legacyPts = nil
					legacyClosed = false
				}
			}
			continue
		}

		if curSectionWaitName && p.code == 2 {
			inEntities = strings.EqualFold(p.val, "ENTITIES")
			curSectionWaitName = false
			continue
		}

		if !inEntities {
			continue
		}

		switch curEntity {
		case "LINE":
			if f, err := strconv.ParseFloat(p.val, 64); err == nil && isFinite(f) {
				switch p.code {
				case 10:
					x1, hasX1 = f, true
				case 20:
					y1, hasY1 = f, true
				case 11:
					x2, hasX2 = f, true
				case 21:
					y2, hasY2 = f, true
				}
			}
		case "LWPOLYLINE":
			switch p.code {
			case 70:
				if flags, err := strconv.Atoi(p.val); err == nil {
					polyClosed = (flags & 1) == 1
				}
			case 10:
				if hasVx && hasVy {
					polyPts = append(polyPts, [2]float64{curVx, curVy})
					hasVy = false
				}
				if f, err := strconv.ParseFloat(p.val, 64); err == nil && isFinite(f) {
					curVx, hasVx = f, true
				}
			case 20:
				if f, err := strconv.ParseFloat(p.val, 64); err == nil && isFinite(f) {
					curVy, hasVy = f, true
				}
			}
		case "POLYLINE":
			if p.code == 70 {
				if flags, err := strconv.Atoi(p.val); err == nil {
					legacyClosed = (flags & 1) == 1
				}
			}
		case "VERTEX":
			if f, err := strconv.ParseFloat(p.val, 64); err == nil && isFinite(f) {
				if p.code == 10 {
					curVx, hasVx = f, true
				} else if p.code == 20 {
					curVy, hasVy = f, true
				}
			}
		case "CIRCLE":
			if f, err := strconv.ParseFloat(p.val, 64); err == nil && isFinite(f) {
				switch p.code {
				case 10:
					cx, hasX1 = f, true
				case 20:
					cy, hasY1 = f, true
				case 40:
					r = math.Abs(f)
				}
			}
		}
	}
	flushEntity()

	if len(segments) == 0 && len(circles) == 0 {
		return nil, nil, fmt.Errorf("no LINE, LWPOLYLINE, POLYLINE, or CIRCLE entities found in ASCII DXF")
	}
	return segments, circles, nil
}

func convertDXFToSVG(raw []byte) ([]byte, int, int, error) {
	segments, circles, err := parseDXFEntities(raw)
	if err != nil {
		return nil, 0, 0, err
	}

	minX, minY := math.Inf(1), math.Inf(1)
	maxX, maxY := math.Inf(-1), math.Inf(-1)
	expand := func(x, y float64) {
		if x < minX {
			minX = x
		}
		if x > maxX {
			maxX = x
		}
		if y < minY {
			minY = y
		}
		if y > maxY {
			maxY = y
		}
	}
	for _, s := range segments {
		expand(s.x1, s.y1)
		expand(s.x2, s.y2)
	}
	for _, c := range circles {
		expand(c.cx-c.r, c.cy-c.r)
		expand(c.cx+c.r, c.cy+c.r)
	}

	spanX := maxX - minX
	spanY := maxY - minY
	if spanX < 1e-3 {
		spanX = 10
	}
	if spanY < 1e-3 {
		spanY = 10
	}

	const targetW = 960.0
	const padPx = 48.0
	innerW := targetW - 2*padPx
	scale := innerW / spanX
	innerH := spanY * scale
	heightPx := int(math.Round(innerH + 2*padPx))
	if heightPx < 240 {
		heightPx = 240
	}
	if heightPx > 1600 {
		heightPx = 1600
		scale = (float64(heightPx) - 2*padPx) / spanY
	}
	widthPx := int(math.Round(spanX*scale + 2*padPx))
	if widthPx < 320 {
		widthPx = 320
	}

	toSvgX := func(x float64) float64 {
		return padPx + (x-minX)*scale
	}
	// Flip Y axis: DXF is +Y up, SVG/screen is +Y down
	toSvgY := func(y float64) float64 {
		return float64(heightPx) - padPx - (y-minY)*scale
	}

	var sb strings.Builder
	fmt.Fprintf(&sb, `<?xml version="1.0" encoding="UTF-8"?>`+"\n")
	fmt.Fprintf(&sb, `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 %d %d" width="%d" height="%d">`+"\n", widthPx, heightPx, widthPx, heightPx)
	fmt.Fprintf(&sb, `  <rect x="0" y="0" width="%d" height="%d" fill="#FAFBFC"/>`+"\n", widthPx, heightPx)
	for _, s := range segments {
		fmt.Fprintf(&sb, `  <line x1="%.2f" y1="%.2f" x2="%.2f" y2="%.2f" stroke="#2E3642" stroke-width="2.4" stroke-linecap="square"/>`+"\n",
			toSvgX(s.x1), toSvgY(s.y1), toSvgX(s.x2), toSvgY(s.y2))
	}
	for _, c := range circles {
		fmt.Fprintf(&sb, `  <circle cx="%.2f" cy="%.2f" r="%.2f" fill="none" stroke="#4D5766" stroke-width="1.6"/>`+"\n",
			toSvgX(c.cx), toSvgY(c.cy), c.r*scale)
	}
	sb.WriteString("</svg>\n")
	return []byte(sb.String()), widthPx, heightPx, nil
}

// PxToWorld applies the floor's 2-point Helmert similarity transform.
func (h FloorHelmert) PxToWorld(px, py float64) models.Point2D {
	scale := h.Scale
	if scale <= 0 || math.IsNaN(scale) || math.IsInf(scale, 0) {
		scale = 0.1
	}
	rad := h.RotationDeg * math.Pi / 180.0
	cosR := math.Cos(rad)
	sinR := math.Sin(rad)
	x := scale*(px*cosR-py*sinR) + h.Tx
	y := scale*(px*sinR+py*cosR) + h.Ty
	return models.Point2D{
		X: math.Round(x*100) / 100,
		Y: math.Round(y*100) / 100,
	}
}

// ExtractWallsFromAsset extracts architectural wall polygons from SVG (including converted DXF)
// or raster PNG/JPEG blueprints and projects them into world meter coordinates via Helmert.
func ExtractWallsFromAsset(mime string, data []byte, cadWidthPx, cadHeightPx int, h FloorHelmert, wallThicknessM float64) ([]ExtractedWall, error) {
	if wallThicknessM <= 0 || math.IsNaN(wallThicknessM) {
		wallThicknessM = 0.35
	}
	scale := h.Scale
	if scale <= 0 {
		scale = 0.1
	}
	halfThickPx := math.Max(1.5, (wallThicknessM*0.5)/scale)

	if strings.Contains(mime, "svg") {
		return extractWallsFromSVG(data, cadWidthPx, cadHeightPx, h, halfThickPx)
	}
	if strings.Contains(mime, "png") || strings.Contains(mime, "jpeg") {
		return extractWallsFromRaster(data, cadWidthPx, cadHeightPx, h)
	}
	if strings.Contains(mime, "dxf") {
		svgData, w, hPx, err := convertDXFToSVG(data)
		if err != nil {
			return nil, err
		}
		return extractWallsFromSVG(svgData, w, hPx, h, halfThickPx)
	}
	return nil, fmt.Errorf("unsupported CAD asset type for wall extraction: %s", mime)
}

var translateRe = regexp.MustCompile(`translate\(\s*([+-]?\d*\.?\d+(?:[eE][-+]?\d+)?)\s*(?:[,\s]\s*([+-]?\d*\.?\d+(?:[eE][-+]?\d+)?))?\s*\)`)

func parseTranslate(attr string) (float64, float64) {
	m := translateRe.FindStringSubmatch(attr)
	if len(m) < 2 {
		return 0, 0
	}
	tx, _ := strconv.ParseFloat(m[1], 64)
	ty := 0.0
	if len(m) >= 3 && m[2] != "" {
		ty, _ = strconv.ParseFloat(m[2], 64)
	}
	if !isFinite(tx) {
		tx = 0
	}
	if !isFinite(ty) {
		ty = 0
	}
	return tx, ty
}

func parseStyleProp(style, prop string) string {
	for _, decl := range strings.Split(style, ";") {
		parts := strings.SplitN(decl, ":", 2)
		if len(parts) == 2 && strings.EqualFold(strings.TrimSpace(parts[0]), prop) {
			return strings.TrimSpace(parts[1])
		}
	}
	return ""
}

func extractWallsFromSVG(raw []byte, cadW, cadH int, h FloorHelmert, defaultHalfThickPx float64) ([]ExtractedWall, error) {
	if cadW <= 0 {
		cadW = 760
	}
	if cadH <= 0 {
		cadH = 440
	}

	vbMinX, vbMinY := 0.0, 0.0
	vbW, vbH := float64(cadW), float64(cadH)

	dec := xml.NewDecoder(bytes.NewReader(raw))
	dec.Entity = xml.HTMLEntity

	var walls []ExtractedWall
	inDefs := 0
	wallIdx := 0
	type txFrame struct {
		tag string
		dx  float64
		dy  float64
	}
	txStack := []txFrame{}
	curOffset := func() (float64, float64) {
		var ox, oy float64
		for _, f := range txStack {
			ox += f.dx
			oy += f.dy
		}
		return ox, oy
	}
	toCanvasPx := func(ux, uy float64) (float64, float64) {
		scaleX := float64(cadW) / math.Max(1.0, vbW)
		scaleY := float64(cadH) / math.Max(1.0, vbH)
		return (ux - vbMinX) * scaleX, (uy - vbMinY) * scaleY
	}

	addSegmentWall := func(x1, y1, x2, y2, halfT float64) {
		cx1, cy1 := toCanvasPx(x1, y1)
		cx2, cy2 := toCanvasPx(x2, y2)
		dx := cx2 - cx1
		dy := cy2 - cy1
		length := math.Hypot(dx, dy)
		if length < 6.0 {
			return
		}
		nx := (-dy / length) * halfT
		ny := (dx / length) * halfT
		pts := []models.Point2D{
			h.PxToWorld(cx1+nx, cy1+ny),
			h.PxToWorld(cx2+nx, cy2+ny),
			h.PxToWorld(cx2-nx, cy2-ny),
			h.PxToWorld(cx1-nx, cy1-ny),
		}
		wallIdx++
		walls = append(walls, ExtractedWall{
			Label:  fmt.Sprintf("CAD-Wall-%02d", wallIdx),
			Points: pts,
		})
	}

	addBoxWall := func(x, y, w, bh float64) {
		cx1, cy1 := toCanvasPx(x, y)
		cx2, cy2 := toCanvasPx(x+w, y+bh)
		wallIdx++
		walls = append(walls, ExtractedWall{
			Label: fmt.Sprintf("CAD-Wall-%02d", wallIdx),
			Points: []models.Point2D{
				h.PxToWorld(cx1, cy1),
				h.PxToWorld(cx2, cy1),
				h.PxToWorld(cx2, cy2),
				h.PxToWorld(cx1, cy2),
			},
		})
	}

	for len(walls) < 120 {
		tok, err := dec.Token()
		if err == io.EOF {
			break
		}
		if err != nil {
			break
		}
		switch el := tok.(type) {
		case xml.StartElement:
			tag := strings.ToLower(el.Name.Local)
			attrs := make(map[string]string, len(el.Attr))
			for _, a := range el.Attr {
				attrs[strings.ToLower(a.Name.Local)] = a.Value
			}
			tdx, tdy := parseTranslate(attrs["transform"])
			txStack = append(txStack, txFrame{tag: tag, dx: tdx, dy: tdy})

			if tag == "svg" {
				fields := strings.Fields(strings.ReplaceAll(attrs["viewbox"], ",", " "))
				if len(fields) == 4 {
					parsedW := parseDimensionNumber(fields[2])
					parsedH := parseDimensionNumber(fields[3])
					if parsedW > 0 && parsedH > 0 {
						vbMinX = parseDimensionNumber(fields[0])
						vbMinY = parseDimensionNumber(fields[1])
						vbW = parsedW
						vbH = parsedH
					}
				}
				continue
			}

			if tag == "defs" || tag == "pattern" {
				inDefs++
				continue
			}
			if inDefs > 0 {
				continue
			}

			ox, oy := curOffset()
			swAttr := attrs["stroke-width"]
			if swAttr == "" && attrs["style"] != "" {
				swAttr = parseStyleProp(attrs["style"], "stroke-width")
			}
			dashAttr := attrs["stroke-dasharray"]
			if dashAttr == "" && attrs["style"] != "" {
				dashAttr = parseStyleProp(attrs["style"], "stroke-dasharray")
			}
			sw := parseDimensionNumber(swAttr)
			isDashed := dashAttr != "" && !strings.EqualFold(dashAttr, "none")
			scaleAvg := (float64(cadW)/math.Max(1.0, vbW) + float64(cadH)/math.Max(1.0, vbH)) * 0.5
			halfT := defaultHalfThickPx
			if sw > 0 {
				halfT = math.Max(defaultHalfThickPx, sw*scaleAvg*0.5)
			}

			vbArea := math.Max(1.0, vbW*vbH)

			switch tag {
			case "rect":
				x := parseDimensionNumber(attrs["x"]) + ox
				y := parseDimensionNumber(attrs["y"]) + oy
				w := parseDimensionNumber(attrs["width"])
				bh := parseDimensionNumber(attrs["height"])
				if w <= 1 || bh <= 1 {
					continue
				}
				area := w * bh
				// Skip outer full-canvas background rects
				if area > vbArea*0.80 {
					continue
				}
				// Thin structural rect -> solid wall block directly
				if math.Min(w*float64(cadW)/math.Max(1.0, vbW), bh*float64(cadH)/math.Max(1.0, vbH)) <= 24 {
					addBoxWall(x, y, w, bh)
				} else if sw >= 1.0 && !isDashed {
					// Architectural room boundary -> outline 4 wall segments
					addSegmentWall(x, y, x+w, y, halfT)
					addSegmentWall(x+w, y, x+w, y+bh, halfT)
					addSegmentWall(x+w, y+bh, x, y+bh, halfT)
					addSegmentWall(x, y+bh, x, y, halfT)
				}
			case "line":
				if isDashed {
					continue
				}
				x1 := parseDimensionNumber(attrs["x1"]) + ox
				y1 := parseDimensionNumber(attrs["y1"]) + oy
				x2 := parseDimensionNumber(attrs["x2"]) + ox
				y2 := parseDimensionNumber(attrs["y2"]) + oy
				addSegmentWall(x1, y1, x2, y2, halfT)
			case "polyline", "polygon":
				if isDashed {
					continue
				}
				pts := parsePointsAttr(attrs["points"])
				for i := 0; i+1 < len(pts) && len(walls) < 120; i++ {
					addSegmentWall(pts[i][0]+ox, pts[i][1]+oy, pts[i+1][0]+ox, pts[i+1][1]+oy, halfT)
				}
				if tag == "polygon" && len(pts) >= 3 && len(walls) < 120 {
					addSegmentWall(pts[len(pts)-1][0]+ox, pts[len(pts)-1][1]+oy, pts[0][0]+ox, pts[0][1]+oy, halfT)
				}
			case "path":
				if isDashed || strings.Contains(attrs["d"], "A") || strings.Contains(attrs["d"], "a") {
					// Skip dashed guide lines and door swing arcs
					continue
				}
				segs := parseSimpleSVGPathSegments(attrs["d"])
				for _, seg := range segs {
					if len(walls) >= 120 {
						break
					}
					addSegmentWall(seg[0]+ox, seg[1]+oy, seg[2]+ox, seg[3]+oy, halfT)
				}
			}
		case xml.EndElement:
			tag := strings.ToLower(el.Name.Local)
			if len(txStack) > 0 {
				txStack = txStack[:len(txStack)-1]
			}
			if (tag == "defs" || tag == "pattern") && inDefs > 0 {
				inDefs--
			}
		}
	}

	if len(walls) == 0 {
		return nil, fmt.Errorf("no structural wall lines or rectangles detected in SVG")
	}
	return walls, nil
}

func parsePointsAttr(raw string) [][2]float64 {
	norm := strings.ReplaceAll(raw, ",", " ")
	fields := strings.Fields(norm)
	out := make([][2]float64, 0, len(fields)/2)
	for i := 0; i+1 < len(fields); i += 2 {
		x, err1 := strconv.ParseFloat(fields[i], 64)
		y, err2 := strconv.ParseFloat(fields[i+1], 64)
		if err1 == nil && err2 == nil && isFinite(x) && isFinite(y) {
			out = append(out, [2]float64{x, y})
		}
	}
	return out
}

var pathTokenRe = regexp.MustCompile(`[MLHVZmlhvz]|[-+]?\d*\.?\d+(?:[eE][-+]?\d+)?`)

func parseSimpleSVGPathSegments(d string) [][4]float64 {
	toks := pathTokenRe.FindAllString(d, -1)
	var segs [][4]float64
	var cmd byte
	cx, cy := 0.0, 0.0
	sx, sy := 0.0, 0.0
	i := 0
	nextFloat := func() (float64, bool) {
		if i >= len(toks) {
			return 0, false
		}
		v, err := strconv.ParseFloat(toks[i], 64)
		if err != nil {
			return 0, false
		}
		i++
		return v, true
	}
	for i < len(toks) {
		t := toks[i]
		if len(t) == 1 && strings.ContainsAny(t, "MLHVZmlhvz") {
			cmd = t[0]
			i++
			if cmd == 'Z' || cmd == 'z' {
				segs = append(segs, [4]float64{cx, cy, sx, sy})
				cx, cy = sx, sy
			}
			continue
		}
		switch cmd {
		case 'M', 'm':
			x, ok1 := nextFloat()
			y, ok2 := nextFloat()
			if !ok1 || !ok2 {
				return segs
			}
			if cmd == 'm' {
				x += cx
				y += cy
				cmd = 'l'
			} else {
				cmd = 'L'
			}
			cx, cy = x, y
			sx, sy = x, y
		case 'L', 'l':
			x, ok1 := nextFloat()
			y, ok2 := nextFloat()
			if !ok1 || !ok2 {
				return segs
			}
			if cmd == 'l' {
				x += cx
				y += cy
			}
			segs = append(segs, [4]float64{cx, cy, x, y})
			cx, cy = x, y
		case 'H', 'h':
			x, ok := nextFloat()
			if !ok {
				return segs
			}
			if cmd == 'h' {
				x += cx
			}
			segs = append(segs, [4]float64{cx, cy, x, cy})
			cx = x
		case 'V', 'v':
			y, ok := nextFloat()
			if !ok {
				return segs
			}
			if cmd == 'v' {
				y += cy
			}
			segs = append(segs, [4]float64{cx, cy, cx, y})
			cy = y
		default:
			i++
		}
	}
	return segs
}

func extractWallsFromRaster(raw []byte, cadW, cadH int, h FloorHelmert) ([]ExtractedWall, error) {
	img, _, err := image.Decode(bytes.NewReader(raw))
	if err != nil {
		return nil, fmt.Errorf("failed decoding raster CAD image: %w", err)
	}
	b := img.Bounds()
	imgW, imgH := b.Dx(), b.Dy()
	if imgW < 10 || imgH < 10 {
		return nil, fmt.Errorf("raster image too small for wall extraction")
	}
	if cadW <= 0 {
		cadW = imgW
	}
	if cadH <= 0 {
		cadH = imgH
	}

	const gridW = 160
	gridH := int(math.Round(float64(gridW) * float64(imgH) / float64(imgW)))
	if gridH < 40 {
		gridH = 40
	}
	if gridH > 160 {
		gridH = 160
	}

	dark := make([][]bool, gridH)
	for gy := 0; gy < gridH; gy++ {
		dark[gy] = make([]bool, gridW)
		py0 := b.Min.Y + (gy*imgH)/gridH
		py1 := b.Min.Y + ((gy+1)*imgH)/gridH
		for gx := 0; gx < gridW; gx++ {
			px0 := b.Min.X + (gx*imgW)/gridW
			px1 := b.Min.X + ((gx+1)*imgW)/gridW
			darkHits, total := 0, 0
			for py := py0; py < py1; py += maxInt(1, (py1-py0)/3) {
				for px := px0; px < px1; px += maxInt(1, (px1-px0)/3) {
					r16, g16, b16, a16 := img.At(px, py).RGBA()
					total++
					if a16 > 0x6000 {
						lum := (0.299*float64(r16) + 0.587*float64(g16) + 0.114*float64(b16)) / 257.0
						if lum < 145 {
							darkHits++
						}
					}
				}
			}
			if total > 0 && float64(darkHits)/float64(total) >= 0.35 {
				dark[gy][gx] = true
			}
		}
	}

	cellW := float64(cadW) / float64(gridW)
	cellH := float64(cadH) / float64(gridH)
	var walls []ExtractedWall
	wallIdx := 0

	// Horizontal wall runs
	for gy := 0; gy < gridH && len(walls) < 80; gy++ {
		gx := 0
		for gx < gridW {
			if !dark[gy][gx] {
				gx++
				continue
			}
			start := gx
			for gx < gridW && dark[gy][gx] {
				gx++
			}
			runLen := gx - start
			if runLen >= 4 {
				x0 := float64(start) * cellW
				x1 := float64(gx) * cellW
				y0 := float64(gy) * cellH
				y1 := float64(gy+1) * cellH
				wallIdx++
				walls = append(walls, ExtractedWall{
					Label: fmt.Sprintf("Raster-Wall-%02d", wallIdx),
					Points: []models.Point2D{
						h.PxToWorld(x0, y0),
						h.PxToWorld(x1, y0),
						h.PxToWorld(x1, y1),
						h.PxToWorld(x0, y1),
					},
				})
			}
		}
	}

	// Vertical wall runs
	for gx := 0; gx < gridW && len(walls) < 120; gx++ {
		gy := 0
		for gy < gridH {
			if !dark[gy][gx] {
				gy++
				continue
			}
			start := gy
			for gy < gridH && dark[gy][gx] {
				gy++
			}
			runLen := gy - start
			if runLen >= 4 {
				x0 := float64(gx) * cellW
				x1 := float64(gx+1) * cellW
				y0 := float64(start) * cellH
				y1 := float64(gy) * cellH
				wallIdx++
				walls = append(walls, ExtractedWall{
					Label: fmt.Sprintf("Raster-Wall-%02d", wallIdx),
					Points: []models.Point2D{
						h.PxToWorld(x0, y0),
						h.PxToWorld(x1, y0),
						h.PxToWorld(x1, y1),
						h.PxToWorld(x0, y1),
					},
				})
			}
		}
	}

	if len(walls) == 0 {
		return nil, fmt.Errorf("no high-contrast wall lines found in raster blueprint")
	}
	return walls, nil
}

func maxInt(a, b int) int {
	if a > b {
		return a
	}
	return b
}
