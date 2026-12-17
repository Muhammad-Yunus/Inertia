package cad

import (
	"bytes"
	"image"
	"image/color"
	"image/png"
	"math"
	"strings"
	"testing"
)

func TestProcessAndExtractSVG(t *testing.T) {
	svg := `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 1000 600" width="1000" height="600">
		<rect x="0" y="0" width="1000" height="600" fill="#fff"/>
		<rect x="40" y="40" width="920" height="10" fill="#222"/>
		<line x1="40" y1="50" x2="40" y2="520" stroke="#222" stroke-width="8"/>
	</svg>`
	proc, err := ProcessCADAsset(".svg", []byte(svg))
	if err != nil {
		t.Fatalf("ProcessCADAsset failed: %v", err)
	}
	if proc.WidthPx != 1000 || proc.HeightPx != 600 {
		t.Fatalf("unexpected dimensions %dx%d", proc.WidthPx, proc.HeightPx)
	}
	walls, err := ExtractWallsFromAsset(proc.RenderMime, proc.RenderBytes, proc.WidthPx, proc.HeightPx, FloorHelmert{Scale: 0.1}, 0.4)
	if err != nil {
		t.Fatalf("ExtractWallsFromAsset failed: %v", err)
	}
	if len(walls) < 2 {
		t.Fatalf("expected >= 2 extracted walls, got %d", len(walls))
	}
}

func TestProcessAndExtractASCII_DXF(t *testing.T) {
	dxf := strings.Join([]string{
		"0", "SECTION",
		"2", "ENTITIES",
		"0", "LINE",
		"8", "WALLS",
		"10", "0.0", "20", "0.0", "11", "40.0", "21", "0.0",
		"0", "LINE",
		"8", "WALLS",
		"10", "40.0", "20", "0.0", "11", "40.0", "21", "25.0",
		"0", "LWPOLYLINE",
		"70", "1",
		"10", "10.0", "20", "8.0",
		"10", "20.0", "20", "8.0",
		"10", "20.0", "20", "16.0",
		"10", "10.0", "20", "16.0",
		"0", "ENDSEC",
		"0", "EOF",
	}, "\n")
	proc, err := ProcessCADAsset(".dxf", []byte(dxf))
	if err != nil {
		t.Fatalf("DXF process failed: %v", err)
	}
	if proc.RenderMime != "image/svg+xml" || !strings.Contains(string(proc.RenderBytes), "<line") {
		t.Fatalf("expected SVG conversion output from DXF")
	}
	walls, err := ExtractWallsFromAsset(proc.RenderMime, proc.RenderBytes, proc.WidthPx, proc.HeightPx, FloorHelmert{Scale: 0.1}, 0.35)
	if err != nil {
		t.Fatalf("DXF wall extraction failed: %v", err)
	}
	if len(walls) < 5 {
		t.Fatalf("expected >= 5 wall segments from DXF, got %d", len(walls))
	}
}

func TestExtractSVGViewBoxTransformAndInlineStyle(t *testing.T) {
	svg := `<svg xmlns="http://www.w3.org/2000/svg" viewBox="100 50 400 200" width="800" height="400">
		<g transform="translate(20 10)">
			<line x1="100" y1="60" x2="400" y2="60" style="stroke:#111;stroke-width:4;fill:none"/>
			<line x1="100" y1="90" x2="300" y2="90" style="stroke:#111;stroke-width:2;stroke-dasharray:4 4"/>
		</g>
	</svg>`
	proc, err := ProcessCADAsset(".svg", []byte(svg))
	if err != nil {
		t.Fatalf("ProcessCADAsset failed: %v", err)
	}
	walls, err := ExtractWallsFromAsset(proc.RenderMime, proc.RenderBytes, proc.WidthPx, proc.HeightPx, FloorHelmert{Scale: 0.1}, 0.4)
	if err != nil {
		t.Fatalf("ExtractWallsFromAsset failed: %v", err)
	}
	if len(walls) != 1 {
		t.Fatalf("expected 1 solid wall (and dashed line skipped), got %d", len(walls))
	}
	// After viewBox (100,50,400,200) -> cadW=400, cadH=200 + translate(20,10):
	// x1 = ((100+20)-100)*(400/400) = 20px -> 2.0m
	if walls[0].Points[0].X < 1.5 || walls[0].Points[0].X > 2.5 {
		t.Fatalf("expected translated/scaled wall start X near 2.0m, got %+v", walls[0].Points)
	}
}

func TestExtractWallsFromRasterHorizontalAndVertical(t *testing.T) {
	img := image.NewRGBA(image.Rect(0, 0, 320, 200))
	white := color.RGBA{R: 255, G: 255, B: 255, A: 255}
	dark := color.RGBA{R: 20, G: 20, B: 20, A: 255}
	for y := 0; y < 200; y++ {
		for x := 0; x < 320; x++ {
			img.Set(x, y, white)
		}
	}
	// Draw horizontal wall (top) and vertical wall (left)
	for y := 30; y < 38; y++ {
		for x := 30; x < 280; x++ {
			img.Set(x, y, dark)
		}
	}
	for y := 30; y < 170; y++ {
		for x := 30; x < 38; x++ {
			img.Set(x, y, dark)
		}
	}
	var buf bytes.Buffer
	if err := png.Encode(&buf, img); err != nil {
		t.Fatalf("encode png: %v", err)
	}
	walls, err := ExtractWallsFromAsset("image/png", buf.Bytes(), 320, 200, FloorHelmert{Scale: 0.1}, 0.4)
	if err != nil {
		t.Fatalf("ExtractWallsFromAsset raster failed: %v", err)
	}
	hasHorizontal := false
	hasVertical := false
	for _, w := range walls {
		minX, maxX := w.Points[0].X, w.Points[0].X
		minY, maxY := w.Points[0].Y, w.Points[0].Y
		for _, pt := range w.Points[1:] {
			minX = math.Min(minX, pt.X)
			maxX = math.Max(maxX, pt.X)
			minY = math.Min(minY, pt.Y)
			maxY = math.Max(maxY, pt.Y)
		}
		if (maxX - minX) > (maxY-minY)*3 {
			hasHorizontal = true
		}
		if (maxY - minY) > (maxX-minX)*3 {
			hasVertical = true
		}
	}
	if !hasHorizontal || !hasVertical {
		t.Fatalf("expected both horizontal (%v) and vertical (%v) raster walls, got %d total", hasHorizontal, hasVertical, len(walls))
	}
}
