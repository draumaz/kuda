package main

import (
	"math"
)

func (s *Store) QueryHeatmap(fromMs, toMs int64, hasBbox bool, bbox [4]float64, zoom float64) (*HeatmapResponse, error) {
	degStep, cellSizeM := zoomGridSize(zoom)

	args := make([]any, 0, 8)
	where := "WHERE 1=1"
	if fromMs > 0 {
		where += " AND recorded_at_ms >= ?"
		args = append(args, fromMs)
	}
	if toMs > 0 {
		where += " AND recorded_at_ms <= ?"
		args = append(args, toMs)
	}
	if hasBbox {
		minLon, minLat, maxLon, maxLat := bbox[0], bbox[1], bbox[2], bbox[3]
		where += " AND lat BETWEEN ? AND ? AND lon BETWEEN ? AND ?"
		args = append(args, minLat, maxLat, minLon, maxLon)
	}

	query := `
		SELECT AVG(lat), AVG(lon), COUNT(*) AS w
		FROM raw_points
		` + where + `
		GROUP BY CAST(ROUND(lat / ?) AS INTEGER), CAST(ROUND(lon / ?) AS INTEGER)
		ORDER BY w DESC
		LIMIT 25000
	`
	args = append(args, degStep, degStep)

	rows, err := s.db.Query(query, args...)
	if err != nil {
		return nil, err
	}
	defer rows.Close()

	cells := make([]HeatmapCell, 0)
	for rows.Next() {
		var c HeatmapCell
		if err := rows.Scan(&c.Lat, &c.Lon, &c.Weight); err != nil {
			return nil, err
		}
		cells = append(cells, c)
	}
	if err := rows.Err(); err != nil {
		return nil, err
	}

	// Global exploration stats (~100m grid cells, 0.001 deg).
	var totalPoints int64
	var exploredCells int64
	statArgs := make([]any, 0, 2)
	statWhere := "WHERE 1=1"
	if fromMs > 0 {
		statWhere += " AND recorded_at_ms >= ?"
		statArgs = append(statArgs, fromMs)
	}
	if toMs > 0 {
		statWhere += " AND recorded_at_ms <= ?"
		statArgs = append(statArgs, toMs)
	}
	_ = s.db.QueryRow(`SELECT COUNT(*) FROM raw_points `+statWhere, statArgs...).Scan(&totalPoints)
	_ = s.db.QueryRow(`SELECT COUNT(*) FROM (SELECT 1 FROM raw_points `+statWhere+` GROUP BY CAST(ROUND(lat / 0.001) AS INTEGER), CAST(ROUND(lon / 0.001) AS INTEGER))`, statArgs...).Scan(&exploredCells)

	return &HeatmapResponse{
		Cells:         cells,
		TotalPoints:   totalPoints,
		ExploredCells: exploredCells,
		CellSizeM:     cellSizeM,
		RecentBounds:  s.queryRecentBounds(fromMs, toMs),
	}, nil
}

func (s *Store) queryRecentBounds(fromMs, toMs int64) *BoundsBox {
	type coord struct {
		lat float64
		lon float64
	}

	readCoords := func(query string, args ...any) []coord {
		rows, err := s.db.Query(query, args...)
		if err != nil {
			return nil
		}
		defer rows.Close()
		var out []coord
		for rows.Next() {
			var c coord
			if err := rows.Scan(&c.lat, &c.lon); err != nil {
				return nil
			}
			out = append(out, c)
		}
		return out
	}

	visitArgs := make([]any, 0, 2)
	visitWhere := "WHERE kind = 'visit'"
	if fromMs > 0 {
		visitWhere += " AND end_ms >= ?"
		visitArgs = append(visitArgs, fromMs)
	}
	if toMs > 0 {
		visitWhere += " AND start_ms <= ?"
		visitArgs = append(visitArgs, toMs)
	}
	pts := readCoords(`SELECT lat, lon FROM timeline_items `+visitWhere+` ORDER BY end_ms DESC LIMIT 20`, visitArgs...)

	if len(pts) == 0 {
		rawArgs := make([]any, 0, 2)
		rawWhere := "WHERE 1=1"
		if fromMs > 0 {
			rawWhere += " AND recorded_at_ms >= ?"
			rawArgs = append(rawArgs, fromMs)
		}
		if toMs > 0 {
			rawWhere += " AND recorded_at_ms <= ?"
			rawArgs = append(rawArgs, toMs)
		}
		pts = readCoords(`SELECT lat, lon FROM raw_points `+rawWhere+` ORDER BY recorded_at_ms DESC LIMIT 200`, rawArgs...)
	}
	if len(pts) == 0 {
		return nil
	}

	anchor := pts[0]
	minLat, maxLat := anchor.lat, anchor.lat
	minLon, maxLon := anchor.lon, anchor.lon
	sumLat, sumLon := 0.0, 0.0
	kept := 0
	for _, p := range pts {
		if haversineMeters(anchor.lat, anchor.lon, p.lat, p.lon) > 50_000 {
			continue
		}
		if p.lat < minLat {
			minLat = p.lat
		}
		if p.lat > maxLat {
			maxLat = p.lat
		}
		if p.lon < minLon {
			minLon = p.lon
		}
		if p.lon > maxLon {
			maxLon = p.lon
		}
		sumLat += p.lat
		sumLon += p.lon
		kept++
	}
	if kept == 0 {
		return nil
	}
	return &BoundsBox{
		MinLat:    minLat,
		MinLon:    minLon,
		MaxLat:    maxLat,
		MaxLon:    maxLon,
		CenterLat: sumLat / float64(kept),
		CenterLon: sumLon / float64(kept),
	}
}

func zoomGridSize(zoom float64) (degStep float64, cellSizeM float64) {
	switch {
	case zoom <= 5:
		return 0.1, 11100
	case zoom <= 7:
		return 0.04, 4440
	case zoom <= 9:
		return 0.015, 1665
	case zoom <= 11:
		return 0.005, 555
	case zoom <= 13:
		return 0.0015, 166
	case zoom <= 15:
		return 0.0005, 55
	default:
		step := 0.00018
		return step, math.Round(step * 111320)
	}
}
