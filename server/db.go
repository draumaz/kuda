package main

import (
	"database/sql"
	"encoding/json"
	"errors"
	"fmt"
	"math"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"time"

	_ "modernc.org/sqlite"
)

type Store struct {
	db     *sql.DB
	dbPath string
}

func OpenStore(dbPath string) (*Store, error) {
	if dbPath != ":memory:" {
		if dir := filepath.Dir(dbPath); dir != "" && dir != "." {
			if err := os.MkdirAll(dir, 0o755); err != nil {
				return nil, fmt.Errorf("create db dir: %w", err)
			}
		}
	}

	db, err := sql.Open("sqlite", dbPath)
	if err != nil {
		return nil, fmt.Errorf("open sqlite: %w", err)
	}
	db.SetMaxOpenConns(1)

	schema := `
		PRAGMA journal_mode=WAL;
		PRAGMA busy_timeout=5000;
		PRAGMA synchronous=NORMAL;
		PRAGMA foreign_keys=ON;

		CREATE TABLE IF NOT EXISTS raw_points (
			id INTEGER PRIMARY KEY AUTOINCREMENT,
			device_id TEXT NOT NULL,
			recorded_at_ms INTEGER NOT NULL,
			lat REAL NOT NULL,
			lon REAL NOT NULL,
			accuracy_m REAL,
			altitude_m REAL,
			speed_mps REAL,
			bearing_deg REAL,
			activity_type TEXT NOT NULL DEFAULT 'UNKNOWN',
			activity_conf INTEGER,
			battery_pct INTEGER,
			provider TEXT NOT NULL DEFAULT '',
			source TEXT NOT NULL DEFAULT 'android',
			UNIQUE(device_id, recorded_at_ms)
		);
		CREATE INDEX IF NOT EXISTS idx_raw_points_time ON raw_points(recorded_at_ms);
		CREATE INDEX IF NOT EXISTS idx_raw_points_lat_lon ON raw_points(lat, lon);

		CREATE TABLE IF NOT EXISTS places (
			id INTEGER PRIMARY KEY AUTOINCREMENT,
			provider TEXT NOT NULL DEFAULT 'osm',
			external_id TEXT NOT NULL DEFAULT '',
			name TEXT NOT NULL,
			category TEXT NOT NULL DEFAULT 'place',
			address TEXT NOT NULL DEFAULT '',
			city TEXT NOT NULL DEFAULT '',
			country TEXT NOT NULL DEFAULT '',
			lat REAL NOT NULL,
			lon REAL NOT NULL,
			radius_m REAL NOT NULL DEFAULT 60,
			is_custom INTEGER NOT NULL DEFAULT 0,
			custom_label TEXT NOT NULL DEFAULT '',
			icon_hint TEXT NOT NULL DEFAULT '',
			updated_at_ms INTEGER NOT NULL
		);
		CREATE INDEX IF NOT EXISTS idx_places_lat_lon ON places(lat, lon);
		CREATE INDEX IF NOT EXISTS idx_places_custom ON places(is_custom);

		CREATE TABLE IF NOT EXISTS timeline_items (
			id INTEGER PRIMARY KEY AUTOINCREMENT,
			kind TEXT NOT NULL CHECK(kind IN ('visit', 'move')),
			start_ms INTEGER NOT NULL,
			end_ms INTEGER NOT NULL,
			day_key TEXT NOT NULL,
			lat REAL NOT NULL DEFAULT 0,
			lon REAL NOT NULL DEFAULT 0,
			place_id INTEGER REFERENCES places(id) ON DELETE SET NULL,
			place_name TEXT NOT NULL DEFAULT '',
			place_category TEXT NOT NULL DEFAULT '',
			place_address TEXT NOT NULL DEFAULT '',
			place_confidence REAL NOT NULL DEFAULT 0,
			user_confirmed INTEGER NOT NULL DEFAULT 0,
			activity_mode TEXT NOT NULL DEFAULT '',
			distance_m REAL NOT NULL DEFAULT 0,
			polyline_json TEXT NOT NULL DEFAULT '[]',
			snapped_polyline_json TEXT NOT NULL DEFAULT '[]',
			point_count INTEGER NOT NULL DEFAULT 0,
			enrich_attempted_ms INTEGER NOT NULL DEFAULT 0
		);
		CREATE INDEX IF NOT EXISTS idx_timeline_time ON timeline_items(start_ms, end_ms);
		CREATE INDEX IF NOT EXISTS idx_timeline_end ON timeline_items(end_ms, start_ms);
		CREATE INDEX IF NOT EXISTS idx_timeline_day ON timeline_items(day_key, start_ms);
		CREATE INDEX IF NOT EXISTS idx_timeline_place ON timeline_items(place_id);

		CREATE TABLE IF NOT EXISTS place_candidates (
			id INTEGER PRIMARY KEY AUTOINCREMENT,
			timeline_item_id INTEGER NOT NULL REFERENCES timeline_items(id) ON DELETE CASCADE,
			place_id INTEGER REFERENCES places(id) ON DELETE SET NULL,
			name TEXT NOT NULL,
			category TEXT NOT NULL DEFAULT 'place',
			address TEXT NOT NULL DEFAULT '',
			city TEXT NOT NULL DEFAULT '',
			country TEXT NOT NULL DEFAULT '',
			lat REAL NOT NULL,
			lon REAL NOT NULL,
			distance_m REAL NOT NULL DEFAULT 0,
			score REAL NOT NULL DEFAULT 0,
			provider TEXT NOT NULL DEFAULT 'osm'
		);
		CREATE INDEX IF NOT EXISTS idx_candidates_item ON place_candidates(timeline_item_id);

		CREATE TABLE IF NOT EXISTS settings (
			key TEXT PRIMARY KEY,
			value TEXT NOT NULL
		);

		CREATE TABLE IF NOT EXISTS devices (
			device_id TEXT PRIMARY KEY,
			name TEXT NOT NULL DEFAULT '',
			last_seen_ms INTEGER NOT NULL DEFAULT 0,
			last_battery_pct INTEGER
		);

		CREATE TABLE IF NOT EXISTS import_jobs (
			id INTEGER PRIMARY KEY AUTOINCREMENT,
			format TEXT NOT NULL,
			points_inserted INTEGER NOT NULL DEFAULT 0,
			visits_seeded INTEGER NOT NULL DEFAULT 0,
			created_at_ms INTEGER NOT NULL
		);
	`
	if _, err := db.Exec(schema); err != nil {
		_ = db.Close()
		return nil, fmt.Errorf("init schema: %w", err)
	}

	return &Store{db: db, dbPath: dbPath}, nil
}

func (s *Store) Close() error {
	return s.db.Close()
}

func (s *Store) SeedDefaultsFromEnv(cfg EnvConfig) error {
	defaults := map[string]string{
		"google_places_api_key": cfg.GooglePlacesAPIKey,
		"osrm_url":              cfg.OSRMURL,
		"units":                 "imperial",
		"fog_radius_m":          "120",
		"min_visit_minutes":     "4",
		"auto_enrich_places":    "true",
	}
	for k, v := range defaults {
		if _, err := s.db.Exec(`INSERT OR IGNORE INTO settings(key, value) VALUES (?, ?)`, k, v); err != nil {
			return err
		}
	}
	return nil
}

func (s *Store) GetSettings() (SettingsPayload, error) {
	out := SettingsPayload{
		Units:            "imperial",
		FogRadiusM:       120,
		MinVisitMinutes:  4,
		AutoEnrichPlaces: true,
	}
	rows, err := s.db.Query(`SELECT key, value FROM settings`)
	if err != nil {
		return out, err
	}
	defer rows.Close()
	for rows.Next() {
		var k, v string
		if err := rows.Scan(&k, &v); err != nil {
			return out, err
		}
		switch k {
		case "google_places_api_key":
			out.GooglePlacesAPIKey = v
			out.GooglePlacesKeySet = strings.TrimSpace(v) != ""
		case "osrm_url":
			out.OSRMURL = v
		case "units":
			if v == "metric" || v == "imperial" {
				out.Units = v
			}
		case "fog_radius_m":
			if n, err := strconv.Atoi(v); err == nil && n >= 20 && n <= 2000 {
				out.FogRadiusM = n
			}
		case "min_visit_minutes":
			if n, err := strconv.Atoi(v); err == nil && n >= 1 && n <= 60 {
				out.MinVisitMinutes = n
			}
		case "auto_enrich_places":
			out.AutoEnrichPlaces = v != "false" && v != "0"
		}
	}
	return out, rows.Err()
}

func (s *Store) PatchSettings(p SettingsPatch) (SettingsPayload, error) {
	set := func(k, v string) error {
		_, err := s.db.Exec(`
			INSERT INTO settings(key, value) VALUES (?, ?)
			ON CONFLICT(key) DO UPDATE SET value = excluded.value
		`, k, v)
		return err
	}
	if p.GooglePlacesAPIKey != nil {
		if err := set("google_places_api_key", strings.TrimSpace(*p.GooglePlacesAPIKey)); err != nil {
			return SettingsPayload{}, err
		}
	}
	if p.OSRMURL != nil {
		if err := set("osrm_url", strings.TrimRight(strings.TrimSpace(*p.OSRMURL), "/")); err != nil {
			return SettingsPayload{}, err
		}
	}
	if p.Units != nil && (*p.Units == "metric" || *p.Units == "imperial") {
		if err := set("units", *p.Units); err != nil {
			return SettingsPayload{}, err
		}
	}
	if p.FogRadiusM != nil {
		v := *p.FogRadiusM
		if v < 20 {
			v = 20
		} else if v > 2000 {
			v = 2000
		}
		if err := set("fog_radius_m", strconv.Itoa(v)); err != nil {
			return SettingsPayload{}, err
		}
	}
	if p.MinVisitMinutes != nil {
		v := *p.MinVisitMinutes
		if v < 1 {
			v = 1
		} else if v > 60 {
			v = 60
		}
		if err := set("min_visit_minutes", strconv.Itoa(v)); err != nil {
			return SettingsPayload{}, err
		}
	}
	if p.AutoEnrichPlaces != nil {
		if err := set("auto_enrich_places", strconv.FormatBool(*p.AutoEnrichPlaces)); err != nil {
			return SettingsPayload{}, err
		}
	}
	return s.GetSettings()
}

func (s *Store) InsertPointsBatch(defaultDeviceID, deviceName string, batteryPct *int, points []RawPoint) (accepted, deduped int, affectedDays []string, minMs, maxMs int64, err error) {
	if len(points) == 0 {
		return 0, 0, []string{}, 0, 0, nil
	}
	defaultDeviceID = strings.TrimSpace(defaultDeviceID)
	if defaultDeviceID == "" {
		defaultDeviceID = "default"
	}

	tx, err := s.db.Begin()
	if err != nil {
		return 0, 0, nil, 0, 0, err
	}
	defer func() {
		if err != nil {
			_ = tx.Rollback()
		}
	}()

	stmt, err := tx.Prepare(`
		INSERT OR IGNORE INTO raw_points (
			device_id, recorded_at_ms, lat, lon, accuracy_m, altitude_m,
			speed_mps, bearing_deg, activity_type, activity_conf, battery_pct, provider, source
		) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
	`)
	if err != nil {
		return 0, 0, nil, 0, 0, err
	}
	defer stmt.Close()

	daySet := make(map[string]struct{})
	var lastBattery *int = batteryPct
	if defaultDeviceID != "" {
		nowMs := time.Now().UnixMilli()
		if _, err = tx.Exec(`
			INSERT INTO devices(device_id, name, last_seen_ms, last_battery_pct)
			VALUES (?, ?, ?, ?)
			ON CONFLICT(device_id) DO UPDATE SET
				name = CASE WHEN excluded.name != '' THEN excluded.name ELSE devices.name END,
				last_seen_ms = excluded.last_seen_ms,
				last_battery_pct = COALESCE(excluded.last_battery_pct, devices.last_battery_pct)
		`, defaultDeviceID, strings.TrimSpace(deviceName), nowMs, lastBattery); err != nil {
			return 0, 0, nil, 0, 0, err
		}
	}

	for _, p := range points {
		if !validLatLon(p.Lat, p.Lon) || p.RecordedAtMs <= 0 {
			deduped++
			continue
		}
		devID := strings.TrimSpace(p.DeviceID)
		if devID == "" {
			devID = defaultDeviceID
		}
		act := normalizeActivityType(p.ActivityType)
		src := strings.TrimSpace(p.Source)
		if src == "" {
			src = "android"
		}
		res, execErr := stmt.Exec(
			devID, p.RecordedAtMs, p.Lat, p.Lon,
			nullableFloat(p.AccuracyM), nullableFloat(p.AltitudeM),
			nullableFloat(p.SpeedMps), nullableFloat(p.BearingDeg),
			act, nullableInt(p.ActivityConf), nullableInt(p.BatteryPct),
			strings.TrimSpace(p.Provider), src,
		)
		if execErr != nil {
			err = execErr
			return 0, 0, nil, 0, 0, err
		}
		aff, _ := res.RowsAffected()
		if aff > 0 {
			accepted++
			if minMs == 0 || p.RecordedAtMs < minMs {
				minMs = p.RecordedAtMs
			}
			if p.RecordedAtMs > maxMs {
				maxMs = p.RecordedAtMs
			}
			dk := time.UnixMilli(p.RecordedAtMs).UTC().Format("2006-01-02")
			daySet[dk] = struct{}{}
			if p.BatteryPct != nil {
				v := *p.BatteryPct
				lastBattery = &v
			}
		} else {
			deduped++
		}
	}

	if lastBattery != nil && defaultDeviceID != "" {
		_, _ = tx.Exec(`UPDATE devices SET last_battery_pct = ? WHERE device_id = ?`, *lastBattery, defaultDeviceID)
	}

	if err = tx.Commit(); err != nil {
		return 0, 0, nil, 0, 0, err
	}

	affectedDays = make([]string, 0, len(daySet))
	for d := range daySet {
		affectedDays = append(affectedDays, d)
	}
	sort.Strings(affectedDays)
	return accepted, deduped, affectedDays, minMs, maxMs, nil
}

func (s *Store) PointsInRange(startMs, endMs int64) ([]RawPoint, error) {
	rows, err := s.db.Query(`
		SELECT id, device_id, recorded_at_ms, lat, lon, accuracy_m, altitude_m,
		       speed_mps, bearing_deg, activity_type, activity_conf, battery_pct, provider, source
		FROM raw_points
		WHERE recorded_at_ms >= ? AND recorded_at_ms <= ?
		ORDER BY recorded_at_ms ASC, id ASC
	`, startMs, endMs)
	if err != nil {
		return nil, err
	}
	defer rows.Close()

	out := make([]RawPoint, 0)
	for rows.Next() {
		var p RawPoint
		var acc, alt, spd, brg sql.NullFloat64
		var actConf, batt sql.NullInt64
		if err := rows.Scan(
			&p.ID, &p.DeviceID, &p.RecordedAtMs, &p.Lat, &p.Lon,
			&acc, &alt, &spd, &brg,
			&p.ActivityType, &actConf, &batt, &p.Provider, &p.Source,
		); err != nil {
			return nil, err
		}
		if acc.Valid {
			v := acc.Float64
			p.AccuracyM = &v
		}
		if alt.Valid {
			v := alt.Float64
			p.AltitudeM = &v
		}
		if spd.Valid {
			v := spd.Float64
			p.SpeedMps = &v
		}
		if brg.Valid {
			v := brg.Float64
			p.BearingDeg = &v
		}
		if actConf.Valid {
			v := int(actConf.Int64)
			p.ActivityConf = &v
		}
		if batt.Valid {
			v := int(batt.Int64)
			p.BatteryPct = &v
		}
		out = append(out, p)
	}
	return out, rows.Err()
}

func (s *Store) GetDayTimeline(dateStr string, tzOffsetMinutes int) (*DayTimelineResponse, error) {
	loc := time.FixedZone("client", tzOffsetMinutes*60)
	nowLocal := time.Now().In(loc)
	dayStart := time.Date(nowLocal.Year(), nowLocal.Month(), nowLocal.Day(), 0, 0, 0, 0, loc)
	if strings.TrimSpace(dateStr) != "" {
		parsed, err := time.ParseInLocation("2006-01-02", strings.TrimSpace(dateStr), loc)
		if err != nil {
			return nil, fmt.Errorf("invalid date %q (expected YYYY-MM-DD)", dateStr)
		}
		dayStart = parsed
	}
	dayEnd := dayStart.AddDate(0, 0, 1)
	startMs := dayStart.UnixMilli()
	endMs := dayEnd.UnixMilli() - 1
	dateKey := dayStart.Format("2006-01-02")

	var rawCount int
	if err := s.db.QueryRow(`SELECT COUNT(*) FROM raw_points WHERE recorded_at_ms >= ? AND recorded_at_ms <= ?`, startMs, endMs).Scan(&rawCount); err != nil {
		return nil, err
	}

	rows, err := s.db.Query(`
		SELECT id, kind, start_ms, end_ms, day_key, lat, lon, place_id,
		       place_name, place_category, place_address, place_confidence,
		       user_confirmed, activity_mode, distance_m, polyline_json, snapped_polyline_json, point_count
		FROM timeline_items
		WHERE end_ms >= ? AND start_ms <= ?
		ORDER BY start_ms ASC, id ASC
	`, startMs, endMs)
	if err != nil {
		return nil, err
	}
	defer rows.Close()

	items := make([]TimelineItem, 0)
	summary := DaySummary{
		DistanceByMode: make(map[string]float64),
		DurationByMode: make(map[string]int64),
	}
	visitIDs := make([]int64, 0)

	for rows.Next() {
		var it TimelineItem
		var placeID sql.NullInt64
		var confirmedInt int
		var polyJSON, snappedJSON string
		if err := rows.Scan(
			&it.ID, &it.Kind, &it.StartMs, &it.EndMs, &it.DayKey,
			&it.Lat, &it.Lon, &placeID,
			&it.PlaceName, &it.PlaceCategory, &it.PlaceAddress, &it.PlaceConfidence,
			&confirmedInt, &it.ActivityMode, &it.DistanceM,
			&polyJSON, &snappedJSON, &it.PointCount,
		); err != nil {
			return nil, err
		}
		if placeID.Valid {
			v := placeID.Int64
			it.PlaceID = &v
		}
		it.UserConfirmed = confirmedInt != 0
		if polyJSON != "" && polyJSON != "[]" {
			_ = json.Unmarshal([]byte(polyJSON), &it.Polyline)
		}
		if snappedJSON != "" && snappedJSON != "[]" {
			_ = json.Unmarshal([]byte(snappedJSON), &it.SnappedPolyline)
		}
		if it.Kind == "visit" {
			summary.VisitCount++
			visitIDs = append(visitIDs, it.ID)
		} else {
			dur := it.EndMs - it.StartMs
			if dur < 0 {
				dur = 0
			}
			summary.TotalDistanceM += it.DistanceM
			summary.MovingDurationMs += dur
			mode := it.ActivityMode
			if mode == "" {
				mode = "unknown"
			}
			summary.DistanceByMode[mode] += it.DistanceM
			summary.DurationByMode[mode] += dur
		}
		summary.PointCount += it.PointCount
		items = append(items, it)
	}
	if err := rows.Err(); err != nil {
		return nil, err
	}

	if len(visitIDs) > 0 {
		candMap, err := s.loadCandidatesForItems(visitIDs)
		if err == nil {
			for i := range items {
				if cands, ok := candMap[items[i].ID]; ok {
					items[i].Candidates = cands
				}
			}
		}
	}

	var origin *StartingPlace
	if len(items) > 0 && items[0].Kind == "move" {
		origin, err = s.startingPlace(items[0], dayStart.AddDate(0, 0, -1).UnixMilli())
		if err != nil {
			return nil, err
		}
	}
	return &DayTimelineResponse{
		StartingPlace: origin,
		Date:          dateKey,
		Items:         items,
		Summary:       summary,
		RawPointCount: rawCount,
	}, nil
}

func (s *Store) startingPlace(move TimelineItem, yesterdayMs int64) (*StartingPlace, error) {
	// Look before the actual departure, even if the trip straddles midnight.
	// A later trip away from a visit invalidates it as an overnight location.
	var previous StartingPlace
	var kind string
	err := s.db.QueryRow(`
		SELECT kind, place_name, place_address, place_category, lat, lon
		FROM timeline_items
		WHERE end_ms >= ? AND end_ms <= ? AND id != ?
		ORDER BY end_ms DESC, start_ms DESC, id DESC LIMIT 1
	`, yesterdayMs, move.StartMs, move.ID).Scan(&kind, &previous.Name, &previous.Address,
		&previous.Category, &previous.Lat, &previous.Lon)
	if err != nil && !errors.Is(err, sql.ErrNoRows) {
		return nil, err
	}
	// A movement's lat/lon is its midpoint. Only the path identifies its start.
	var origin *StartingPlace
	for _, line := range [][][]float64{move.Polyline, move.SnappedPolyline} {
		if len(line) > 0 && len(line[0]) >= 2 && validLatLon(line[0][1], line[0][0]) {
			origin = &StartingPlace{Lat: line[0][1], Lon: line[0][0]}
			break
		}
	}
	if move.PlaceName != "" {
		if move.PlaceID != nil {
			if saved, err := s.GetPlace(*move.PlaceID); err == nil && saved != nil {
				origin = &StartingPlace{Lat: saved.Lat, Lon: saved.Lon}
			}
		}
		if origin == nil {
			// The name is still on the move. Do not invent coordinates.
			return nil, nil
		}
		origin.Name, origin.Address, origin.Category = move.PlaceName, move.PlaceAddress, move.PlaceCategory
		return origin, nil
	}
	if origin != nil {
		matched, err := s.nearestKnownStart(origin.Lat, origin.Lon)
		if err != nil {
			return nil, err
		}
		if matched != nil {
			return matched, nil
		}
	}
	if kind == "visit" {
		previous.PreviousDay = true
		return &previous, nil
	}
	if origin != nil {
		if place, _, err := s.FindMatchingPlace(origin.Lat, origin.Lon, 40); err == nil && place != nil {
			origin.Name, origin.Address, origin.Category = place.Name, place.Address, place.Category
		}
	}
	return origin, nil
}

// A first GPS fix may already be down the street. Consider saved places
// and real visits, excluding unrelated suggestions in the POI cache.
func (s *Store) nearestKnownStart(lat, lon float64) (*StartingPlace, error) {
	const radius = 250.0
	delta := radius / 110000.0
	rows, err := s.db.Query(`
		SELECT name, address, category, lat, lon FROM places
		WHERE is_custom = 1 AND lat BETWEEN ?1 AND ?2
		UNION ALL
		SELECT place_name, place_address, place_category, lat, lon FROM timeline_items
		WHERE kind = 'visit' AND (user_confirmed = 1 OR place_id IS NOT NULL) AND place_name != '' AND lat BETWEEN ?1 AND ?2
	`, lat-delta, lat+delta)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var best *StartingPlace
	bestDistance := radius
	for rows.Next() {
		var candidate StartingPlace
		if err := rows.Scan(&candidate.Name, &candidate.Address, &candidate.Category, &candidate.Lat, &candidate.Lon); err != nil {
			return nil, err
		}
		d := haversineMeters(lat, lon, candidate.Lat, candidate.Lon)
		if d <= radius && (best == nil || d < bestDistance) {
			best, bestDistance = &candidate, d
		}
	}
	return best, rows.Err()
}

func (s *Store) loadCandidatesForItems(itemIDs []int64) (map[int64][]PlaceCandidate, error) {
	out := make(map[int64][]PlaceCandidate, len(itemIDs))
	placeholders := make([]string, len(itemIDs))
	args := make([]any, len(itemIDs))
	for i, id := range itemIDs {
		placeholders[i] = "?"
		args[i] = id
	}
	q := fmt.Sprintf(`
		SELECT id, timeline_item_id, place_id, name, category, address, city, country, lat, lon, distance_m, score, provider
		FROM place_candidates
		WHERE timeline_item_id IN (%s)
		ORDER BY score DESC, distance_m ASC
	`, strings.Join(placeholders, ","))
	rows, err := s.db.Query(q, args...)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	for rows.Next() {
		var c PlaceCandidate
		var itemID int64
		var pid sql.NullInt64
		if err := rows.Scan(&c.ID, &itemID, &pid, &c.Name, &c.Category, &c.Address, &c.City, &c.Country, &c.Lat, &c.Lon, &c.DistanceM, &c.Score, &c.Provider); err != nil {
			return nil, err
		}
		if pid.Valid {
			v := pid.Int64
			c.PlaceID = &v
		}
		out[itemID] = append(out[itemID], c)
	}
	return out, rows.Err()
}

func (s *Store) GetCalendarMonth(monthStr string, tzOffsetMinutes int) (*CalendarResponse, error) {
	loc := time.FixedZone("client", tzOffsetMinutes*60)
	nowLocal := time.Now().In(loc)
	monthStart := time.Date(nowLocal.Year(), nowLocal.Month(), 1, 0, 0, 0, 0, loc)
	if strings.TrimSpace(monthStr) != "" {
		parsed, err := time.ParseInLocation("2006-01", strings.TrimSpace(monthStr), loc)
		if err != nil {
			return nil, fmt.Errorf("invalid month %q (expected YYYY-MM)", monthStr)
		}
		monthStart = parsed
	}
	monthEnd := monthStart.AddDate(0, 1, 0)
	startMs := monthStart.UnixMilli()
	endMs := monthEnd.UnixMilli() - 1
	days := make(map[string]CalendarDayStat)

	pRows, err := s.db.Query(`SELECT recorded_at_ms FROM raw_points WHERE recorded_at_ms >= ? AND recorded_at_ms <= ?`, startMs, endMs)
	if err != nil {
		return nil, err
	}
	for pRows.Next() {
		var ts int64
		if err := pRows.Scan(&ts); err == nil {
			dk := time.UnixMilli(ts).In(loc).Format("2006-01-02")
			st := days[dk]
			st.PointCount++
			days[dk] = st
		}
	}
	pRows.Close()

	tRows, err := s.db.Query(`SELECT kind, start_ms, distance_m FROM timeline_items WHERE start_ms >= ? AND start_ms <= ?`, startMs, endMs)
	if err != nil {
		return nil, err
	}
	for tRows.Next() {
		var kind string
		var ts int64
		var dist float64
		if err := tRows.Scan(&kind, &ts, &dist); err == nil {
			dk := time.UnixMilli(ts).In(loc).Format("2006-01-02")
			st := days[dk]
			if kind == "visit" {
				st.VisitCount++
			} else {
				st.DistanceM += dist
			}
			days[dk] = st
		}
	}
	tRows.Close()

	return &CalendarResponse{Month: monthStart.Format("2006-01"), Days: days}, nil
}

func (s *Store) GetTimelineItem(id int64) (*TimelineItem, error) {
	var it TimelineItem
	var placeID sql.NullInt64
	var confirmedInt int
	var polyJSON, snappedJSON string
	err := s.db.QueryRow(`
		SELECT id, kind, start_ms, end_ms, day_key, lat, lon, place_id,
		       place_name, place_category, place_address, place_confidence,
		       user_confirmed, activity_mode, distance_m, polyline_json, snapped_polyline_json, point_count
		FROM timeline_items WHERE id = ?
	`, id).Scan(
		&it.ID, &it.Kind, &it.StartMs, &it.EndMs, &it.DayKey,
		&it.Lat, &it.Lon, &placeID,
		&it.PlaceName, &it.PlaceCategory, &it.PlaceAddress, &it.PlaceConfidence,
		&confirmedInt, &it.ActivityMode, &it.DistanceM,
		&polyJSON, &snappedJSON, &it.PointCount,
	)
	if err != nil {
		return nil, err
	}
	if placeID.Valid {
		v := placeID.Int64
		it.PlaceID = &v
	}
	it.UserConfirmed = confirmedInt != 0
	if polyJSON != "" && polyJSON != "[]" {
		_ = json.Unmarshal([]byte(polyJSON), &it.Polyline)
	}
	if snappedJSON != "" && snappedJSON != "[]" {
		_ = json.Unmarshal([]byte(snappedJSON), &it.SnappedPolyline)
	}
	if it.Kind == "visit" {
		if cands, err := s.loadCandidatesForItems([]int64{it.ID}); err == nil {
			it.Candidates = cands[it.ID]
		}
	}
	return &it, nil
}

func (s *Store) UpdateTimelineItem(id int64, patch TimelineItemPatch) (*TimelineItem, error) {
	it, err := s.GetTimelineItem(id)
	if err != nil {
		return nil, err
	}
	origPlaceID := it.PlaceID
	if patch.StartMs != nil {
		it.StartMs = *patch.StartMs
	}
	if patch.EndMs != nil {
		it.EndMs = *patch.EndMs
	}
	if it.EndMs < it.StartMs {
		return nil, errors.New("end_ms cannot precede start_ms")
	}
	it.DayKey = time.UnixMilli(it.StartMs).UTC().Format("2006-01-02")

	if patch.ActivityMode != nil {
		it.ActivityMode = strings.ToLower(strings.TrimSpace(*patch.ActivityMode))
	}
	if patch.PlaceID != nil {
		p, pErr := s.GetPlace(*patch.PlaceID)
		if pErr == nil {
			pid := p.ID
			it.PlaceID = &pid
			it.PlaceName = p.Name
			it.PlaceCategory = p.Category
			it.PlaceAddress = p.Address
			it.PlaceConfidence = 1.0
		}
	}
	if patch.PlaceName != nil {
		if it.Kind == "move" && patch.PlaceID == nil {
			it.PlaceID = nil
		}
		it.PlaceName = strings.TrimSpace(*patch.PlaceName)
		it.PlaceConfidence = 1.0
	}
	if patch.PlaceCategory != nil {
		it.PlaceCategory = strings.TrimSpace(*patch.PlaceCategory)
	}
	if patch.PlaceAddress != nil {
		it.PlaceAddress = strings.TrimSpace(*patch.PlaceAddress)
	}
	if patch.UserConfirmed != nil {
		it.UserConfirmed = *patch.UserConfirmed
	} else {
		it.UserConfirmed = true
	}

	radius := 80.0
	if patch.RadiusM != nil && *patch.RadiusM >= 15 && *patch.RadiusM <= 1000 {
		radius = *patch.RadiusM
	}
	if patch.SaveAsCustom != nil && *patch.SaveAsCustom && it.Kind == "visit" && it.PlaceName != "" {
		customLabel := ""
		if patch.CustomLabel != nil {
			customLabel = strings.ToLower(strings.TrimSpace(*patch.CustomLabel))
		}
		saved, sErr := s.UpsertCustomPlace(Place{
			Name:        it.PlaceName,
			Category:    nonEmpty(it.PlaceCategory, "place"),
			Address:     it.PlaceAddress,
			Lat:         it.Lat,
			Lon:         it.Lon,
			RadiusM:     radius,
			IsCustom:    true,
			CustomLabel: customLabel,
			IconHint:    customLabel,
		})
		if sErr == nil {
			pid := saved.ID
			it.PlaceID = &pid
		}
	}

	confInt := 0
	if it.UserConfirmed {
		confInt = 1
	}
	_, err = s.db.Exec(`
		UPDATE timeline_items
		SET start_ms = ?, end_ms = ?, day_key = ?, place_id = ?, place_name = ?,
		    place_category = ?, place_address = ?, place_confidence = ?,
		    user_confirmed = ?, activity_mode = ?
		WHERE id = ?
	`, it.StartMs, it.EndMs, it.DayKey, nullableInt64(it.PlaceID), it.PlaceName,
		it.PlaceCategory, it.PlaceAddress, it.PlaceConfidence, confInt, it.ActivityMode, id)
	if err != nil {
		return nil, err
	}
	retroCount := 0
	if patch.ApplyRetroactive != nil && *patch.ApplyRetroactive && it.Kind == "visit" && it.PlaceName != "" {
		if n, rErr := s.applyRenameRetroactively(id, origPlaceID, it.Lat, it.Lon, radius, it.PlaceID, it.PlaceName, it.PlaceCategory, it.PlaceAddress); rErr == nil {
			retroCount = n
		}
	}
	updated, err := s.GetTimelineItem(id)
	if err != nil {
		return nil, err
	}
	updated.RetroactiveUpdated = retroCount
	return updated, nil
}

func (s *Store) DeleteTimelineItem(id int64) error {
	res, err := s.db.Exec(`DELETE FROM timeline_items WHERE id = ?`, id)
	if err != nil {
		return err
	}
	n, _ := res.RowsAffected()
	if n == 0 {
		return sql.ErrNoRows
	}
	return nil
}

func (s *Store) GetPlace(id int64) (*Place, error) {
	var p Place
	var customInt int
	err := s.db.QueryRow(`
		SELECT id, provider, external_id, name, category, address, city, country,
		       lat, lon, radius_m, is_custom, custom_label, icon_hint, updated_at_ms
		FROM places WHERE id = ?
	`, id).Scan(
		&p.ID, &p.Provider, &p.ExternalID, &p.Name, &p.Category,
		&p.Address, &p.City, &p.Country, &p.Lat, &p.Lon, &p.RadiusM,
		&customInt, &p.CustomLabel, &p.IconHint, &p.UpdatedAtMs,
	)
	if err != nil {
		return nil, err
	}
	p.IsCustom = customInt != 0
	return &p, nil
}

func (s *Store) UpsertPlace(p Place) (*Place, error) {
	nowMs := time.Now().UnixMilli()
	p.Name = strings.TrimSpace(p.Name)
	if p.Name == "" {
		return nil, errors.New("place name is required")
	}
	if !validLatLon(p.Lat, p.Lon) {
		return nil, errors.New("invalid coordinates")
	}
	if p.RadiusM <= 0 {
		p.RadiusM = 60
	}
	if p.Provider == "" {
		p.Provider = "osm"
	}
	if p.Category == "" {
		p.Category = "place"
	}
	if p.ExternalID != "" {
		var existingID int64
		err := s.db.QueryRow(`SELECT id FROM places WHERE provider = ? AND external_id = ? LIMIT 1`, p.Provider, p.ExternalID).Scan(&existingID)
		if err == nil {
			_, _ = s.db.Exec(`
				UPDATE places SET name = ?, category = ?, address = CASE WHEN ? != '' THEN ? ELSE address END,
				                  city = CASE WHEN ? != '' THEN ? ELSE city END,
				                  country = CASE WHEN ? != '' THEN ? ELSE country END,
				                  updated_at_ms = ?
				WHERE id = ?
			`, p.Name, p.Category, p.Address, p.Address, p.City, p.City, p.Country, p.Country, nowMs, existingID)
			return s.GetPlace(existingID)
		}
	}
	customInt := 0
	if p.IsCustom {
		customInt = 1
	}
	res, err := s.db.Exec(`
		INSERT INTO places (provider, external_id, name, category, address, city, country, lat, lon, radius_m, is_custom, custom_label, icon_hint, updated_at_ms)
		VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
	`, p.Provider, p.ExternalID, p.Name, p.Category, p.Address, p.City, p.Country, p.Lat, p.Lon, p.RadiusM, customInt, p.CustomLabel, p.IconHint, nowMs)
	if err != nil {
		return nil, err
	}
	id, _ := res.LastInsertId()
	return s.GetPlace(id)
}

func (s *Store) UpsertCustomPlace(p Place) (*Place, error) {
	p.IsCustom = true
	p.Provider = "custom"
	if p.RadiusM <= 0 {
		p.RadiusM = 80
	}
	p.CustomLabel = strings.ToLower(strings.TrimSpace(p.CustomLabel))
	if p.ID > 0 {
		_, err := s.db.Exec(`
			UPDATE places SET name = ?, category = ?, address = ?, city = ?, country = ?,
			                  lat = ?, lon = ?, radius_m = ?, is_custom = 1, custom_label = ?,
			                  icon_hint = ?, updated_at_ms = ?
			WHERE id = ?
		`, strings.TrimSpace(p.Name), nonEmpty(p.Category, "place"), p.Address, p.City, p.Country,
			p.Lat, p.Lon, p.RadiusM, p.CustomLabel, p.IconHint, time.Now().UnixMilli(), p.ID)
		if err != nil {
			return nil, err
		}
		return s.GetPlace(p.ID)
	}
	// Replace previous home/work singleton if custom_label is home or work.
	if p.CustomLabel == "home" || p.CustomLabel == "work" {
		var existingID int64
		if err := s.db.QueryRow(`SELECT id FROM places WHERE is_custom = 1 AND custom_label = ? LIMIT 1`, p.CustomLabel).Scan(&existingID); err == nil {
			p.ID = existingID
			return s.UpsertCustomPlace(p)
		}
	}
	// Dedupe unlabeled custom places within 60m so re-renaming updates in-place.
	if p.CustomLabel == "" {
		latDelta := 60.0 / 111320.0
		lonDelta := 60.0 / (111320.0 * math.Max(0.1, math.Cos(p.Lat*math.Pi/180.0)))
		rows, qErr := s.db.Query(`
			SELECT id, lat, lon FROM places
			WHERE is_custom = 1 AND lat BETWEEN ? AND ? AND lon BETWEEN ? AND ?
		`, p.Lat-latDelta, p.Lat+latDelta, p.Lon-lonDelta, p.Lon+lonDelta)
		if qErr == nil {
			var matchID int64
			bestDist := 60.0
			for rows.Next() {
				var id int64
				var lat, lon float64
				if rows.Scan(&id, &lat, &lon) == nil {
					if d := haversineMeters(p.Lat, p.Lon, lat, lon); d <= bestDist {
						bestDist = d
						matchID = id
					}
				}
			}
			rows.Close()
			if matchID > 0 {
				p.ID = matchID
				return s.UpsertCustomPlace(p)
			}
		}
	}
	return s.UpsertPlace(p)
}

func (s *Store) applyRenameRetroactively(excludeID int64, origPlaceID *int64, lat, lon, radiusM float64, newPlaceID *int64, name, category, address string) (int, error) {
	latDelta := radiusM / 111320.0
	lonDelta := radiusM / (111320.0 * math.Max(0.1, math.Cos(lat*math.Pi/180.0)))
	var rows *sql.Rows
	var err error
	if origPlaceID != nil {
		rows, err = s.db.Query(`
			SELECT id, lat, lon, place_id FROM timeline_items
			WHERE kind = 'visit' AND id != ?
			  AND (place_id = ? OR (lat BETWEEN ? AND ? AND lon BETWEEN ? AND ?))
		`, excludeID, *origPlaceID, lat-latDelta, lat+latDelta, lon-lonDelta, lon+lonDelta)
	} else {
		rows, err = s.db.Query(`
			SELECT id, lat, lon, place_id FROM timeline_items
			WHERE kind = 'visit' AND id != ?
			  AND lat BETWEEN ? AND ? AND lon BETWEEN ? AND ?
		`, excludeID, lat-latDelta, lat+latDelta, lon-lonDelta, lon+lonDelta)
	}
	if err != nil {
		return 0, err
	}
	ids := make([]int64, 0)
	for rows.Next() {
		var id int64
		var rLat, rLon float64
		var rPid sql.NullInt64
		if scanErr := rows.Scan(&id, &rLat, &rLon, &rPid); scanErr == nil {
			samePlace := origPlaceID != nil && rPid.Valid && rPid.Int64 == *origPlaceID
			if samePlace || haversineMeters(lat, lon, rLat, rLon) <= radiusM {
				ids = append(ids, id)
			}
		}
	}
	rows.Close()
	updated := 0
	for _, id := range ids {
		res, uErr := s.db.Exec(`
			UPDATE timeline_items
			SET place_id = COALESCE(?, place_id),
			    place_name = ?,
			    place_category = CASE WHEN ? != '' THEN ? ELSE place_category END,
			    place_address = CASE WHEN ? != '' THEN ? ELSE place_address END,
			    place_confidence = 1.0,
			    user_confirmed = 1
			WHERE id = ?
		`, nullableInt64(newPlaceID), name, category, category, address, address, id)
		if uErr == nil {
			if aff, _ := res.RowsAffected(); aff > 0 {
				updated++
			}
		}
	}
	return updated, nil
}

func (s *Store) DeletePlace(id int64) error {
	res, err := s.db.Exec(`DELETE FROM places WHERE id = ?`, id)
	if err != nil {
		return err
	}
	n, _ := res.RowsAffected()
	if n == 0 {
		return sql.ErrNoRows
	}
	return nil
}

func (s *Store) ListPlaces(customOnly bool, query string, limit int) ([]Place, error) {
	if limit <= 0 || limit > 500 {
		limit = 200
	}
	args := make([]any, 0)
	conds := []string{"1=1"}
	if customOnly {
		conds = append(conds, "p.is_custom = 1")
	}
	if q := strings.TrimSpace(query); q != "" {
		like := "%" + q + "%"
		conds = append(conds, "(p.name LIKE ? OR p.address LIKE ? OR p.city LIKE ? OR p.category LIKE ?)")
		args = append(args, like, like, like, like)
	}
	args = append(args, limit)

	sqlQuery := fmt.Sprintf(`
		SELECT p.id, p.provider, p.external_id, p.name, p.category, p.address, p.city, p.country,
		       p.lat, p.lon, p.radius_m, p.is_custom, p.custom_label, p.icon_hint, p.updated_at_ms,
		       COUNT(ti.id) AS visit_count,
		       COALESCE(SUM(CASE WHEN ti.end_ms > ti.start_ms THEN ti.end_ms - ti.start_ms ELSE 0 END), 0) AS total_dwell_ms,
		       COALESCE(MAX(ti.start_ms), 0) AS last_visit_ms
		FROM places p
		LEFT JOIN timeline_items ti ON ti.place_id = p.id AND ti.kind = 'visit'
		WHERE %s
		GROUP BY p.id
		ORDER BY p.is_custom DESC, visit_count DESC, last_visit_ms DESC, p.name ASC
		LIMIT ?
	`, strings.Join(conds, " AND "))

	rows, err := s.db.Query(sqlQuery, args...)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := make([]Place, 0)
	for rows.Next() {
		var p Place
		var customInt int
		if err := rows.Scan(
			&p.ID, &p.Provider, &p.ExternalID, &p.Name, &p.Category,
			&p.Address, &p.City, &p.Country, &p.Lat, &p.Lon, &p.RadiusM,
			&customInt, &p.CustomLabel, &p.IconHint, &p.UpdatedAtMs,
			&p.VisitCount, &p.TotalDwellMs, &p.LastVisitMs,
		); err != nil {
			return nil, err
		}
		p.IsCustom = customInt != 0
		out = append(out, p)
	}
	return out, rows.Err()
}

func (s *Store) FindMatchingPlace(lat, lon float64, maxCacheDistM float64) (*Place, bool, error) {
	// 1. Check custom places first (using bounding box prefilter).
	searchDelta := 1000.0 / 111320.0
	lonDelta := 1000.0 / (111320.0 * math.Max(0.1, math.Cos(lat*math.Pi/180.0)))
	rows, err := s.db.Query(`
		SELECT id, provider, external_id, name, category, address, city, country,
		       lat, lon, radius_m, is_custom, custom_label, icon_hint, updated_at_ms
		FROM places
		WHERE is_custom = 1 AND lat BETWEEN ? AND ? AND lon BETWEEN ? AND ?
	`, lat-searchDelta, lat+searchDelta, lon-lonDelta, lon+lonDelta)
	if err == nil {
		var best *Place
		bestDist := math.MaxFloat64
		for rows.Next() {
			var p Place
			var ci int
			if scanErr := rows.Scan(
				&p.ID, &p.Provider, &p.ExternalID, &p.Name, &p.Category,
				&p.Address, &p.City, &p.Country, &p.Lat, &p.Lon, &p.RadiusM,
				&ci, &p.CustomLabel, &p.IconHint, &p.UpdatedAtMs,
			); scanErr == nil {
				p.IsCustom = true
				d := haversineMeters(lat, lon, p.Lat, p.Lon)
				if d <= p.RadiusM && d < bestDist {
					cp := p
					best = &cp
					bestDist = d
				}
			}
		}
		rows.Close()
		if best != nil {
			return best, true, nil
		}
	}

	// 2. Check cached places within maxCacheDistM.
	cLatDelta := maxCacheDistM / 111320.0
	cLonDelta := maxCacheDistM / (111320.0 * math.Max(0.1, math.Cos(lat*math.Pi/180.0)))
	rows, err = s.db.Query(`
		SELECT id, provider, external_id, name, category, address, city, country,
		       lat, lon, radius_m, is_custom, custom_label, icon_hint, updated_at_ms
		FROM places
		WHERE is_custom = 0 AND lat BETWEEN ? AND ? AND lon BETWEEN ? AND ?
	`, lat-cLatDelta, lat+cLatDelta, lon-cLonDelta, lon+cLonDelta)
	if err != nil {
		return nil, false, err
	}
	defer rows.Close()
	var best *Place
	bestDist := maxCacheDistM
	for rows.Next() {
		var p Place
		var ci int
		if err := rows.Scan(
			&p.ID, &p.Provider, &p.ExternalID, &p.Name, &p.Category,
			&p.Address, &p.City, &p.Country, &p.Lat, &p.Lon, &p.RadiusM,
			&ci, &p.CustomLabel, &p.IconHint, &p.UpdatedAtMs,
		); err != nil {
			continue
		}
		d := haversineMeters(lat, lon, p.Lat, p.Lon)
		if d <= bestDist {
			cp := p
			best = &cp
			bestDist = d
		}
	}
	if best != nil {
		return best, false, nil
	}
	return nil, false, nil
}

func (s *Store) PingStats() (points, visits, places int64, err error) {
	_ = s.db.QueryRow(`SELECT COUNT(*) FROM raw_points`).Scan(&points)
	_ = s.db.QueryRow(`SELECT COUNT(*) FROM timeline_items WHERE kind = 'visit'`).Scan(&visits)
	_ = s.db.QueryRow(`SELECT COUNT(*) FROM places`).Scan(&places)
	return points, visits, places, nil
}

func (s *Store) AdminOverview(uptimeSeconds int64) (*AdminOverviewResponse, error) {
	var dbSize int64
	if s.dbPath != "" && s.dbPath != ":memory:" {
		if st, err := os.Stat(s.dbPath); err == nil {
			dbSize = st.Size()
		}
	}
	ov := &AdminOverviewResponse{
		ServerVersion: ServerVersion,
		UptimeSeconds: uptimeSeconds,
		DbPath:        s.dbPath,
		DbSizeBytes:   dbSize,
		Devices:       make([]DeviceStat, 0),
	}
	_ = s.db.QueryRow(`SELECT COUNT(*), COALESCE(MIN(recorded_at_ms), 0), COALESCE(MAX(recorded_at_ms), 0) FROM raw_points`).Scan(&ov.TotalPoints, &ov.OldestPointMs, &ov.NewestPointMs)
	_ = s.db.QueryRow(`SELECT COUNT(*) FROM timeline_items WHERE kind = 'visit'`).Scan(&ov.TotalVisits)
	_ = s.db.QueryRow(`SELECT COUNT(*) FROM timeline_items WHERE kind = 'move'`).Scan(&ov.TotalMoves)
	_ = s.db.QueryRow(`SELECT COUNT(*) FROM places`).Scan(&ov.TotalPlaces)
	_ = s.db.QueryRow(`SELECT COUNT(*) FROM places WHERE is_custom = 1`).Scan(&ov.CustomPlaces)
	_ = s.db.QueryRow(`SELECT COUNT(*) FROM timeline_items WHERE kind = 'visit' AND place_id IS NULL AND user_confirmed = 0`).Scan(&ov.PendingPlaces)

	rows, err := s.db.Query(`
		SELECT d.device_id, d.name, d.last_seen_ms, d.last_battery_pct, COUNT(r.id)
		FROM devices d
		LEFT JOIN raw_points r ON r.device_id = d.device_id
		GROUP BY d.device_id
		ORDER BY d.last_seen_ms DESC
	`)
	if err == nil {
		defer rows.Close()
		for rows.Next() {
			var ds DeviceStat
			var batt sql.NullInt64
			if err := rows.Scan(&ds.DeviceID, &ds.Name, &ds.LastSeenMs, &batt, &ds.PointCount); err == nil {
				if batt.Valid {
					v := int(batt.Int64)
					ds.LastBatteryPct = &v
				}
				ov.Devices = append(ov.Devices, ds)
			}
		}
	}
	return ov, nil
}

func (s *Store) Vacuum() (beforeBytes, afterBytes int64, err error) {
	if s.dbPath != "" && s.dbPath != ":memory:" {
		if st, statErr := os.Stat(s.dbPath); statErr == nil {
			beforeBytes = st.Size()
		}
	}
	if _, err = s.db.Exec(`PRAGMA wal_checkpoint(TRUNCATE); VACUUM;`); err != nil {
		return beforeBytes, beforeBytes, err
	}
	if s.dbPath != "" && s.dbPath != ":memory:" {
		if st, statErr := os.Stat(s.dbPath); statErr == nil {
			afterBytes = st.Size()
		}
	}
	return beforeBytes, afterBytes, nil
}

func (s *Store) ExportPointsRange(fromMs, toMs int64) ([]RawPoint, error) {
	return s.PointsInRange(fromMs, toMs)
}

func validLatLon(lat, lon float64) bool {
	if math.IsNaN(lat) || math.IsNaN(lon) || math.IsInf(lat, 0) || math.IsInf(lon, 0) {
		return false
	}
	return lat >= -90 && lat <= 90 && lon >= -180 && lon <= 180
}

func normalizeActivityType(raw string) string {
	switch strings.ToUpper(strings.TrimSpace(raw)) {
	case "STILL", "WALKING", "RUNNING", "ON_BICYCLE", "CYCLING", "IN_VEHICLE", "DRIVING", "IN_TRANSIT", "FLYING":
		s := strings.ToUpper(strings.TrimSpace(raw))
		if s == "CYCLING" {
			return "ON_BICYCLE"
		}
		if s == "DRIVING" {
			return "IN_VEHICLE"
		}
		return s
	default:
		return "UNKNOWN"
	}
}

func nullableFloat(p *float64) any {
	if p == nil || math.IsNaN(*p) || math.IsInf(*p, 0) {
		return nil
	}
	return *p
}

func nullableInt(p *int) any {
	if p == nil {
		return nil
	}
	return *p
}

func nullableInt64(p *int64) any {
	if p == nil {
		return nil
	}
	return *p
}

func nonEmpty(v, fallback string) string {
	if strings.TrimSpace(v) != "" {
		return strings.TrimSpace(v)
	}
	return fallback
}

func haversineMeters(lat1, lon1, lat2, lon2 float64) float64 {
	const earthR = 6371000.0
	phi1 := lat1 * math.Pi / 180.0
	phi2 := lat2 * math.Pi / 180.0
	dPhi := (lat2 - lat1) * math.Pi / 180.0
	dLam := (lon2 - lon1) * math.Pi / 180.0
	a := math.Sin(dPhi/2)*math.Sin(dPhi/2) +
		math.Cos(phi1)*math.Cos(phi2)*math.Sin(dLam/2)*math.Sin(dLam/2)
	return 2 * earthR * math.Atan2(math.Sqrt(a), math.Sqrt(1-a))
}
