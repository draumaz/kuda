package main

import (
	"encoding/json"
	"math"
	"sort"
	"time"
)

const (
	windowPadMs        = int64(6 * time.Hour / time.Millisecond)
	mergeVisitDistM    = 75.0
	mergeVisitGapMs    = int64(4 * time.Minute / time.Millisecond)
	maxAccuracyOutlier = 150.0
	maxSpeedMps        = 350.0
	dpToleranceM       = 5.0
)

type lockedInterval struct {
	startMs int64
	endMs   int64
}

// RecomputeRange segments raw points in [minMs, maxMs] (padded by ±6h so cross-midnight
// visits stay intact) into timeline visits and movement legs, preserving user_confirmed items.
// Returns the IDs of newly created visits that still need place enrichment.
func (s *Store) RecomputeRange(minMs, maxMs int64) ([]int64, error) {
	if minMs <= 0 || maxMs <= 0 || maxMs < minMs {
		return nil, nil
	}
	settings, err := s.GetSettings()
	if err != nil {
		return nil, err
	}
	minVisitMs := int64(settings.MinVisitMinutes) * 60_000
	if minVisitMs < 60_000 {
		minVisitMs = 4 * 60_000
	}

	rangeStart := minMs - windowPadMs
	rangeEnd := maxMs + windowPadMs

	points, err := s.PointsInRange(rangeStart, rangeEnd)
	if err != nil {
		return nil, err
	}
	if len(points) == 0 {
		return nil, nil
	}

	// Preserve user-confirmed timeline items overlapping the window.
	locked := make([]lockedInterval, 0)
	lRows, err := s.db.Query(`
		SELECT start_ms, end_ms FROM timeline_items
		WHERE user_confirmed = 1 AND end_ms >= ? AND start_ms <= ?
		ORDER BY start_ms ASC
	`, rangeStart, rangeEnd)
	if err != nil {
		return nil, err
	}
	for lRows.Next() {
		var li lockedInterval
		if err := lRows.Scan(&li.startMs, &li.endMs); err == nil {
			locked = append(locked, li)
		}
	}
	lRows.Close()

	// Remove unconfirmed items overlapping the recompute window.
	if _, err := s.db.Exec(`
		DELETE FROM timeline_items
		WHERE user_confirmed = 0 AND end_ms >= ? AND start_ms <= ?
	`, rangeStart, rangeEnd); err != nil {
		return nil, err
	}

	// Partition points around locked user-confirmed intervals so edits remain untouched.
	chunks := splitAroundLocked(filterNoisePoints(points), locked)
	newVisitIDs := make([]int64, 0)

	for _, chunk := range chunks {
		if len(chunk) == 0 {
			continue
		}
		segments := segmentChunk(chunk, minVisitMs)
		for _, seg := range segments {
			var placeID *int64
			var placeName, placeCat, placeAddr string
			var placeConf float64
			if seg.kind == "visit" {
				// Immediate instant match against custom places and local cache.
				if matched, isCustom, mErr := s.FindMatchingPlace(seg.lat, seg.lon, 40.0); mErr == nil && matched != nil {
					pid := matched.ID
					placeID = &pid
					placeName = matched.Name
					placeCat = matched.Category
					placeAddr = matched.Address
					if isCustom {
						placeConf = 1.0
					} else {
						placeConf = 0.85
					}
				}
			}
			polyJSON := "[]"
			if len(seg.polyline) > 0 {
				if b, jErr := json.Marshal(seg.polyline); jErr == nil {
					polyJSON = string(b)
				}
			}
			dayKey := time.UnixMilli(seg.startMs).UTC().Format("2006-01-02")
			res, insErr := s.db.Exec(`
				INSERT INTO timeline_items (
					kind, start_ms, end_ms, day_key, lat, lon,
					place_id, place_name, place_category, place_address, place_confidence,
					user_confirmed, activity_mode, distance_m, polyline_json, snapped_polyline_json, point_count
				) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?, ?, '[]', ?)
			`, seg.kind, seg.startMs, seg.endMs, dayKey, seg.lat, seg.lon,
				nullableInt64(placeID), placeName, placeCat, placeAddr, placeConf,
				seg.activityMode, seg.distanceM, polyJSON, seg.pointCount)
			if insErr != nil {
				continue
			}
			if seg.kind == "visit" && placeID == nil {
				if id, idErr := res.LastInsertId(); idErr == nil {
					newVisitIDs = append(newVisitIDs, id)
				}
			}
		}
	}

	return newVisitIDs, nil
}

type draftSegment struct {
	kind         string
	startMs      int64
	endMs        int64
	lat          float64
	lon          float64
	activityMode string
	distanceM    float64
	polyline     [][]float64
	pointCount   int
}

func splitAroundLocked(points []RawPoint, locked []lockedInterval) [][]RawPoint {
	if len(locked) == 0 {
		return [][]RawPoint{points}
	}
	out := make([][]RawPoint, 0)
	cur := make([]RawPoint, 0)
	li := 0
	for _, p := range points {
		for li < len(locked) && p.RecordedAtMs > locked[li].endMs {
			li++
		}
		if li < len(locked) && p.RecordedAtMs >= locked[li].startMs && p.RecordedAtMs <= locked[li].endMs {
			if len(cur) > 0 {
				out = append(out, cur)
				cur = make([]RawPoint, 0)
			}
			continue
		}
		cur = append(cur, p)
	}
	if len(cur) > 0 {
		out = append(out, cur)
	}
	return out
}

func filterNoisePoints(raw []RawPoint) []RawPoint {
	if len(raw) <= 2 {
		return raw
	}
	// Step 1: Drop gross accuracy outliers when a much tighter fix exists within 5 minutes.
	accFiltered := make([]RawPoint, 0, len(raw))
	for i, p := range raw {
		if p.AccuracyM != nil && *p.AccuracyM > maxAccuracyOutlier {
			hasBetterNeighbor := false
			for j := i - 1; j >= 0 && p.RecordedAtMs-raw[j].RecordedAtMs <= 5*60_000; j-- {
				if raw[j].AccuracyM == nil || *raw[j].AccuracyM <= 80 {
					hasBetterNeighbor = true
					break
				}
			}
			if !hasBetterNeighbor {
				for j := i + 1; j < len(raw) && raw[j].RecordedAtMs-p.RecordedAtMs <= 5*60_000; j++ {
					if raw[j].AccuracyM == nil || *raw[j].AccuracyM <= 80 {
						hasBetterNeighbor = true
						break
					}
				}
			}
			if hasBetterNeighbor {
				continue
			}
		}
		accFiltered = append(accFiltered, p)
	}

	// Step 2: Drop impossible teleport spikes (> 350 m/s unless plausible long-distance flight).
	out := make([]RawPoint, 0, len(accFiltered))
	for _, p := range accFiltered {
		if len(out) > 0 {
			prev := out[len(out)-1]
			dtSec := float64(p.RecordedAtMs-prev.RecordedAtMs) / 1000.0
			if dtSec > 0 {
				dist := haversineMeters(prev.Lat, prev.Lon, p.Lat, p.Lon)
				if dist/dtSec > maxSpeedMps && dist < 100_000 {
					continue
				}
			}
		}
		out = append(out, p)
	}
	return out
}

func segmentChunk(points []RawPoint, minVisitMs int64) []draftSegment {
	type cluster struct {
		pts       []RawPoint
		lat       float64
		lon       float64
		isVisit   bool
	}

	visits := make([]cluster, 0)
	n := len(points)
	i := 0
	for i < n {
		j := i + 1
		// Grow cluster while within adaptive radius from running weighted centroid.
		for j < n {
			cLat, cLon := weightedCentroid(points[i:j])
			rad := adaptiveClusterRadius(points[i:j])
			if haversineMeters(cLat, cLon, points[j].Lat, points[j].Lon) <= rad {
				j++
				continue
			}
			break
		}
		durMs := points[j-1].RecordedAtMs - points[i].RecordedAtMs
		stillMajority := isMostlyStill(points[i:j])
		threshold := minVisitMs
		if stillMajority && threshold > 2*60_000 {
			threshold = 2 * 60_000
		}
		if j-i >= 2 && durMs >= threshold {
			cLat, cLon := weightedCentroid(points[i:j])
			visits = append(visits, cluster{
				pts:     points[i:j],
				lat:     cLat,
				lon:     cLon,
				isVisit: true,
			})
			i = j
		} else {
			i++
		}
	}

	// Merge adjacent visits separated by brief indoor drift or < 75m.
	merged := make([]cluster, 0, len(visits))
	for _, v := range visits {
		if len(merged) > 0 {
			prev := &merged[len(merged)-1]
			gap := v.pts[0].RecordedAtMs - prev.pts[len(prev.pts)-1].RecordedAtMs
			dist := haversineMeters(prev.lat, prev.lon, v.lat, v.lon)
			if dist < mergeVisitDistM && gap < mergeVisitGapMs {
				prev.pts = append(prev.pts, v.pts...)
				prev.lat, prev.lon = weightedCentroid(prev.pts)
				continue
			}
		}
		merged = append(merged, v)
	}

	// Interleave moves between visits (plus leading/trailing moves).
	segments := make([]draftSegment, 0, len(merged)*2+1)
	if len(merged) == 0 {
		if len(points) >= 2 {
			if mv := buildMoveSegment(points, nil, nil); mv != nil {
				segments = append(segments, *mv)
			}
		}
		return segments
	}

	// Leading move before first visit.
	firstStart := merged[0].pts[0].RecordedAtMs
	leading := sliceBefore(points, firstStart)
	if len(leading) >= 2 {
		if mv := buildMoveSegment(leading, nil, &merged[0].pts[0]); mv != nil {
			segments = append(segments, *mv)
		}
	}

	for idx, v := range merged {
		segments = append(segments, draftSegment{
			kind:       "visit",
			startMs:    v.pts[0].RecordedAtMs,
			endMs:      v.pts[len(v.pts)-1].RecordedAtMs,
			lat:        v.lat,
			lon:        v.lon,
			pointCount: len(v.pts),
		})
		if idx+1 < len(merged) {
			next := merged[idx+1]
			between := sliceBetween(points, v.pts[len(v.pts)-1].RecordedAtMs, next.pts[0].RecordedAtMs)
			if mv := buildMoveSegment(between, &v.pts[len(v.pts)-1], &next.pts[0]); mv != nil {
				segments = append(segments, *mv)
			}
		}
	}

	// Trailing move after last visit.
	lastEnd := merged[len(merged)-1].pts[len(merged[len(merged)-1].pts)-1].RecordedAtMs
	trailing := sliceAfter(points, lastEnd)
	if len(trailing) >= 2 {
		if mv := buildMoveSegment(trailing, &merged[len(merged)-1].pts[len(merged[len(merged)-1].pts)-1], nil); mv != nil {
			segments = append(segments, *mv)
		}
	}
	return segments
}

func sliceBefore(points []RawPoint, beforeMs int64) []RawPoint {
	out := make([]RawPoint, 0)
	for _, p := range points {
		if p.RecordedAtMs < beforeMs {
			out = append(out, p)
		} else {
			break
		}
	}
	return out
}

func sliceAfter(points []RawPoint, afterMs int64) []RawPoint {
	out := make([]RawPoint, 0)
	for _, p := range points {
		if p.RecordedAtMs > afterMs {
			out = append(out, p)
		}
	}
	return out
}

func sliceBetween(points []RawPoint, startMs, endMs int64) []RawPoint {
	out := make([]RawPoint, 0)
	for _, p := range points {
		if p.RecordedAtMs > startMs && p.RecordedAtMs < endMs {
			out = append(out, p)
		}
	}
	return out
}

func buildMoveSegment(inner []RawPoint, anchorStart, anchorEnd *RawPoint) *draftSegment {
	pts := make([]RawPoint, 0, len(inner)+2)
	if anchorStart != nil {
		pts = append(pts, *anchorStart)
	}
	pts = append(pts, inner...)
	if anchorEnd != nil {
		pts = append(pts, *anchorEnd)
	}
	if len(pts) < 2 {
		return nil
	}
	dist := 0.0
	for i := 1; i < len(pts); i++ {
		dist += haversineMeters(pts[i-1].Lat, pts[i-1].Lon, pts[i].Lat, pts[i].Lon)
	}
	if dist < 25.0 {
		return nil
	}
	mode := classifyMode(pts, dist)
	coords := make([][]float64, len(pts))
	for i, p := range pts {
		coords[i] = []float64{p.Lon, p.Lat}
	}
	simplified := douglasPeucker(coords, dpToleranceM)
	return &draftSegment{
		kind:         "move",
		startMs:      pts[0].RecordedAtMs,
		endMs:        pts[len(pts)-1].RecordedAtMs,
		lat:          pts[len(pts)/2].Lat,
		lon:          pts[len(pts)/2].Lon,
		activityMode: mode,
		distanceM:    dist,
		polyline:     simplified,
		pointCount:   len(inner),
	}
}

func weightedCentroid(pts []RawPoint) (lat, lon float64) {
	if len(pts) == 0 {
		return 0, 0
	}
	sumW := 0.0
	sumLat := 0.0
	sumLon := 0.0
	for _, p := range pts {
		acc := 25.0
		if p.AccuracyM != nil && *p.AccuracyM > 0 {
			acc = *p.AccuracyM
		}
		if acc < 5.0 {
			acc = 5.0
		}
		w := 1.0 / (acc * acc)
		sumW += w
		sumLat += p.Lat * w
		sumLon += p.Lon * w
	}
	return sumLat / sumW, sumLon / sumW
}

func adaptiveClusterRadius(pts []RawPoint) float64 {
	accs := make([]float64, 0, len(pts))
	for _, p := range pts {
		if p.AccuracyM != nil && *p.AccuracyM > 0 {
			accs = append(accs, *p.AccuracyM)
		}
	}
	if len(accs) == 0 {
		return 75.0
	}
	sort.Float64s(accs)
	med := accs[len(accs)/2]
	r := med * 1.5
	if r < 55.0 {
		return 55.0
	}
	if r > 120.0 {
		return 120.0
	}
	return r
}

func isMostlyStill(pts []RawPoint) bool {
	still := 0
	total := 0
	for _, p := range pts {
		if p.ActivityType != "" && p.ActivityType != "UNKNOWN" {
			total++
			if p.ActivityType == "STILL" && (p.ActivityConf == nil || *p.ActivityConf >= 70) {
				still++
			}
		}
	}
	return total > 0 && float64(still)/float64(total) >= 0.6
}

func classifyMode(pts []RawPoint, totalDistM float64) string {
	// Majority non-STILL hardware activity recognition wins when present.
	votes := make(map[string]int)
	totalVotes := 0
	for _, p := range pts {
		switch p.ActivityType {
		case "WALKING", "RUNNING":
			votes["walking"]++
			totalVotes++
		case "ON_BICYCLE":
			votes["cycling"]++
			totalVotes++
		case "IN_VEHICLE":
			votes["driving"]++
			totalVotes++
		case "IN_TRANSIT":
			votes["transit"]++
			totalVotes++
		case "FLYING":
			votes["flying"]++
			totalVotes++
		}
	}
	if totalVotes > 0 {
		bestMode := ""
		bestCount := 0
		for m, c := range votes {
			if c > bestCount {
				bestCount = c
				bestMode = m
			}
		}
		if float64(bestCount)/float64(totalVotes) >= 0.45 {
			return bestMode
		}
	}

	// Speed profile fallback (90th percentile segment speed).
	speeds := make([]float64, 0, len(pts))
	for i := 1; i < len(pts); i++ {
		dt := float64(pts[i].RecordedAtMs-pts[i-1].RecordedAtMs) / 1000.0
		if dt > 0 {
			d := haversineMeters(pts[i-1].Lat, pts[i-1].Lon, pts[i].Lat, pts[i].Lon)
			speeds = append(speeds, d/dt)
		}
	}
	if len(speeds) == 0 {
		dur := float64(pts[len(pts)-1].RecordedAtMs-pts[0].RecordedAtMs) / 1000.0
		if dur > 0 {
			speeds = append(speeds, totalDistM/dur)
		}
	}
	if len(speeds) == 0 {
		return "walking"
	}
	sort.Float64s(speeds)
	p90 := speeds[int(float64(len(speeds)-1)*0.9)]
	switch {
	case p90 > 70.0 && totalDistM > 50_000:
		return "flying"
	case p90 >= 7.5:
		return "driving"
	case p90 >= 2.3:
		return "cycling"
	default:
		return "walking"
	}
}

func douglasPeucker(coords [][]float64, epsilonM float64) [][]float64 {
	if len(coords) <= 2 {
		return coords
	}
	maxDist := 0.0
	index := 0
	start := coords[0]
	end := coords[len(coords)-1]
	for i := 1; i < len(coords)-1; i++ {
		d := perpendicularDistMeters(coords[i], start, end)
		if d > maxDist {
			index = i
			maxDist = d
		}
	}
	if maxDist > epsilonM {
		left := douglasPeucker(coords[:index+1], epsilonM)
		right := douglasPeucker(coords[index:], epsilonM)
		out := make([][]float64, 0, len(left)+len(right)-1)
		out = append(out, left[:len(left)-1]...)
		out = append(out, right...)
		return out
	}
	return [][]float64{start, end}
}

func perpendicularDistMeters(p, a, b []float64) float64 {
	// Equirectangular projection around segment midpoint (accurate for local traces).
	latRef := (a[1] + b[1]) * 0.5 * math.Pi / 180.0
	scaleX := 111320.0 * math.Cos(latRef)
	scaleY := 110540.0
	px, py := (p[0]-a[0])*scaleX, (p[1]-a[1])*scaleY
	bx, by := (b[0]-a[0])*scaleX, (b[1]-a[1])*scaleY
	segLen2 := bx*bx + by*by
	if segLen2 == 0 {
		return math.Hypot(px, py)
	}
	t := (px*bx + py*by) / segLen2
	if t < 0 {
		t = 0
	} else if t > 1 {
		t = 1
	}
	return math.Hypot(px-t*bx, py-t*by)
}
