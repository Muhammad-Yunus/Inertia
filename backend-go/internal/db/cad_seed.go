package db

import "fmt"

// GenerateFloorCADSVG produces a crisp architectural CAD floor plan SVG (760x440 -> 76m x 44m at 10px/m)
// stored in RustFS / local object bucket for each floor (GF, 1F, 2F).
func GenerateFloorCADSVG(levelCode, floorTitle string) []byte {
	accentRoomLabel := "Server Room"
	topRightLabel := "Workshop B4"
	bottomMidLabel := "Meeting Room"
	bottomRightLabel := "Office B2"
	midLeftLabel := "Lab B1"

	switch levelCode {
	case "GF":
		accentRoomLabel = "Security Desk"
		midLeftLabel = "Lobby North"
		topRightLabel = "Shipping Bay"
		bottomMidLabel = "Main Atrium"
		bottomRightLabel = "Cafeteria"
	case "1F":
		accentRoomLabel = "NOC Ops"
		midLeftLabel = "Hardware Lab"
		topRightLabel = "CAD Studio"
		bottomMidLabel = "Conf Room 1A"
		bottomRightLabel = "Engineering"
	}

	svg := fmt.Sprintf(`<?xml version="1.0" encoding="UTF-8"?>
<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 760 440" width="760" height="440">
  <defs>
    <pattern id="cadGrid" width="20" height="20" patternUnits="userSpaceOnUse">
      <path d="M 20 0 L 0 0 0 20" fill="none" stroke="#EAECEF" stroke-width="0.6"/>
    </pattern>
    <pattern id="stairHatch" width="6" height="6" patternUnits="userSpaceOnUse">
      <line x1="0" y1="0" x2="0" y2="6" stroke="#9AA3AE" stroke-width="1"/>
    </pattern>
  </defs>
  <rect x="0" y="0" width="760" height="440" fill="#FAFBFC"/>
  <rect x="60" y="40" width="640" height="360" fill="url(#cadGrid)" stroke="#8F98A3" stroke-width="3"/>
  <rect x="64" y="44" width="632" height="352" fill="none" stroke="#B7BFC9" stroke-width="1.5"/>

  <rect x="64" y="44" width="90" height="72" fill="#F1F3F6" stroke="#9BA4B0" stroke-width="1.2"/>
  <rect x="154" y="44" width="106" height="72" fill="#ECEFF4" stroke="#9BA4B0" stroke-width="1.2"/>
  <rect x="260" y="44" width="80" height="72" fill="#F1F3F6" stroke="#9BA4B0" stroke-width="1.2"/>
  <rect x="340" y="44" width="88" height="72" fill="#F8F9FB" stroke="#C5CCD4" stroke-width="1" stroke-dasharray="4 3"/>
  <rect x="428" y="44" width="120" height="72" fill="#ECEFF4" stroke="#9BA4B0" stroke-width="1.2"/>
  <rect x="548" y="44" width="74" height="72" fill="#F1F3F6" stroke="#9BA4B0" stroke-width="1.2"/>
  <rect x="622" y="44" width="74" height="72" fill="#F1F3F6" stroke="#9BA4B0" stroke-width="1.2"/>

  <rect x="64" y="116" width="72" height="70" fill="#F3F5F8" stroke="#9BA4B0" stroke-width="1.2"/>
  <rect x="64" y="186" width="72" height="68" fill="url(#stairHatch)" stroke="#8A94A0" stroke-width="1.3"/>
  <rect x="64" y="254" width="72" height="70" fill="#F3F5F8" stroke="#9BA4B0" stroke-width="1.2"/>

  <rect x="624" y="116" width="72" height="70" fill="#F3F5F8" stroke="#9BA4B0" stroke-width="1.2"/>
  <rect x="624" y="186" width="72" height="68" fill="url(#stairHatch)" stroke="#8A94A0" stroke-width="1.3"/>
  <rect x="624" y="254" width="72" height="70" fill="#F3F5F8" stroke="#9BA4B0" stroke-width="1.2"/>

  <rect x="198" y="156" width="152" height="128" fill="#E6EAF0" stroke="#8C96A3" stroke-width="1.5"/>
  <rect x="266" y="164" width="44" height="52" fill="#FFFFFF" stroke="#8C96A3" stroke-width="1.2"/>
  <line x1="266" y1="164" x2="310" y2="216" stroke="#B7BFC9" stroke-width="1"/>
  <line x1="310" y1="164" x2="266" y2="216" stroke="#B7BFC9" stroke-width="1"/>
  <rect x="266" y="224" width="44" height="52" fill="#FFFFFF" stroke="#8C96A3" stroke-width="1.2"/>
  <line x1="266" y1="224" x2="310" y2="276" stroke="#B7BFC9" stroke-width="1"/>
  <line x1="310" y1="224" x2="266" y2="276" stroke="#B7BFC9" stroke-width="1"/>

  <rect x="418" y="156" width="152" height="128" fill="#E6EAF0" stroke="#8C96A3" stroke-width="1.5"/>
  <rect x="426" y="164" width="44" height="52" fill="#FFFFFF" stroke="#8C96A3" stroke-width="1.2"/>
  <rect x="426" y="224" width="44" height="52" fill="#FFFFFF" stroke="#8C96A3" stroke-width="1.2"/>
  <rect x="476" y="164" width="86" height="112" fill="#EFF2F6" stroke="#A8B0BA" stroke-width="1"/>

  <rect x="64" y="324" width="90" height="72" fill="#F1F3F6" stroke="#9BA4B0" stroke-width="1.2"/>
  <rect x="154" y="324" width="90" height="72" fill="#F1F3F6" stroke="#9BA4B0" stroke-width="1.2"/>
  <rect x="244" y="324" width="96" height="72" fill="#F1F3F6" stroke="#9BA4B0" stroke-width="1.2"/>
  <rect x="340" y="324" width="88" height="72" fill="#F8F9FB" stroke="#C5CCD4" stroke-width="1" stroke-dasharray="4 3"/>
  <rect x="428" y="324" width="90" height="72" fill="#ECEFF4" stroke="#9BA4B0" stroke-width="1.2"/>
  <rect x="518" y="324" width="90" height="72" fill="#ECEFF4" stroke="#9BA4B0" stroke-width="1.2"/>
  <rect x="608" y="324" width="88" height="72" fill="#F1F3F6" stroke="#9BA4B0" stroke-width="1.2"/>

  <path d="M 206 116 A 14 14 0 0 1 220 130" fill="none" stroke="#8C96A3" stroke-width="1"/>
  <path d="M 294 116 A 14 14 0 0 1 308 130" fill="none" stroke="#8C96A3" stroke-width="1"/>
  <path d="M 480 116 A 14 14 0 0 1 494 130" fill="none" stroke="#8C96A3" stroke-width="1"/>
  <path d="M 468 324 A 14 14 0 0 0 482 310" fill="none" stroke="#8C96A3" stroke-width="1"/>
  <path d="M 558 324 A 14 14 0 0 0 572 310" fill="none" stroke="#8C96A3" stroke-width="1"/>

  <g font-family="Segoe UI, Arial, sans-serif" font-size="11" fill="#3C424B" text-anchor="middle" font-weight="600">
    <text x="207" y="84">%s</text>
    <text x="300" y="84">%s</text>
    <text x="488" y="84">%s</text>
    <text x="288" y="206" font-size="10">Elevator</text>
    <text x="473" y="364">%s</text>
    <text x="563" y="364">%s</text>
  </g>
  <text x="72" y="422" font-family="Segoe UI, Arial, sans-serif" font-size="10" fill="#68727E">CAD VECTOR LAYER • %s • 76.0m × 44.0m (10 px/m)</text>
</svg>`, accentRoomLabel, midLeftLabel, topRightLabel, bottomMidLabel, bottomRightLabel, floorTitle)

	return []byte(svg)
}
