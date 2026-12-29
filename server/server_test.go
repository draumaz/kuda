package main

import (
	"bytes"
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strconv"
	"strings"
	"testing"
	"time"
)

func openTestStore(t *testing.T) *Store {
	t.Helper()
	st, err := OpenStore(":memory:")
	if err != nil {
		t.Fatalf("open store: %v", err)
	}
	t.Cleanup(func() { _ = st.Close() })
	_ = st.SeedDefaultsFromEnv(EnvConfig{})
	return st
}

func f64(v float64) *float64 { return &v }
func iptr(v int) *int        { return &v }

func TestBatchIngestAndDedupe(t *testing.T) {
	st := openTestStore(t)
	base := time.Date(2026, 12, 20, 10, 0, 0, 0, time.UTC).UnixMilli()
	pts := []RawPoint{
		{RecordedAtMs: base, Lat: 37.7749, Lon: -122.4194, AccuracyM: f64(12)},
		{RecordedAtMs: base + 60_000, Lat: 37.7750, Lon: -122.4193, AccuracyM: f64(10)},
	}
	acc, ded, days, _, _, err := st.InsertPointsBatch("pixel-9", "Pixel 9", iptr(84), pts)
	if err != nil {
		t.Fatalf("insert: %v", err)
	}
	if acc != 2 || ded != 0 || len(days) != 1 {
		t.Fatalf("unexpected result: acc=%d ded=%d days=%v", acc, ded, days)
	}
	acc2, ded2, _, _, _, err := st.InsertPointsBatch("pixel-9", "Pixel 9", iptr(83), pts)
	if err != nil {
		t.Fatalf("re-insert: %v", err)
	}
	if acc2 != 0 || ded2 != 2 {
		t.Fatalf("expected full dedupe, got acc=%d ded=%d", acc2, ded2)
	}
}

func TestSegmentationAndUserConfirmedPreservation(t *testing.T) {
	st := openTestStore(t)
	// Add custom Home place.
	home, err := st.UpsertCustomPlace(Place{
		Name: "Home", Category: "home", CustomLabel: "home",
		Lat: 37.7749, Lon: -122.4194, RadiusM: 80,
	})
	if err != nil {
		t.Fatalf("upsert home: %v", err)
	}
	base := time.Date(2026, 12, 20, 8, 0, 0, 0, time.UTC).UnixMilli()
	pts := []RawPoint{
		// Visit 1: Home (15 min)
		{RecordedAtMs: base, Lat: 37.77490, Lon: -122.41940, AccuracyM: f64(10), ActivityType: "STILL"},
		{RecordedAtMs: base + 5*60_000, Lat: 37.77495, Lon: -122.41938, AccuracyM: f64(12), ActivityType: "STILL"},
		{RecordedAtMs: base + 15*60_000, Lat: 37.77491, Lon: -122.41942, AccuracyM: f64(8), ActivityType: "STILL"},
		// Drive ~2.2km north
		{RecordedAtMs: base + 18*60_000, Lat: 37.7810, Lon: -122.4194, AccuracyM: f64(10), ActivityType: "IN_VEHICLE"},
		{RecordedAtMs: base + 21*60_000, Lat: 37.7880, Lon: -122.4194, AccuracyM: f64(10), ActivityType: "IN_VEHICLE"},
		{RecordedAtMs: base + 24*60_000, Lat: 37.7949, Lon: -122.4194, AccuracyM: f64(10), ActivityType: "IN_VEHICLE"},
		// Visit 2: Coffee shop (10 min)
		{RecordedAtMs: base + 25*60_000, Lat: 37.7950, Lon: -122.4194, AccuracyM: f64(9), ActivityType: "STILL"},
		{RecordedAtMs: base + 35*60_000, Lat: 37.79502, Lon: -122.41938, AccuracyM: f64(11), ActivityType: "STILL"},
	}
	_, _, _, minMs, maxMs, err := st.InsertPointsBatch("pixel", "Pixel", nil, pts)
	if err != nil {
		t.Fatalf("insert: %v", err)
	}
	if _, err := st.RecomputeRange(minMs, maxMs); err != nil {
		t.Fatalf("recompute: %v", err)
	}
	day, err := st.GetDayTimeline("2026-12-20", 0)
	if err != nil {
		t.Fatalf("day timeline: %v", err)
	}
	if len(day.Items) != 3 {
		t.Fatalf("expected 3 items (visit, move, visit), got %d: %+v", len(day.Items), day.Items)
	}
	if day.Items[0].PlaceName != home.Name {
		t.Fatalf("expected first visit to match Home, got %q", day.Items[0].PlaceName)
	}
	if day.Items[1].Kind != "move" || day.Items[1].ActivityMode != "driving" {
		t.Fatalf("expected driving move, got %+v", day.Items[1])
	}

	// Confirm & rename second visit, then recompute and assert it survives.
	name := "Blue Bottle Coffee"
	confirmed := true
	if _, err := st.UpdateTimelineItem(day.Items[2].ID, TimelineItemPatch{
		PlaceName:     &name,
		UserConfirmed: &confirmed,
	}); err != nil {
		t.Fatalf("update item: %v", err)
	}
	if _, err := st.RecomputeRange(minMs, maxMs); err != nil {
		t.Fatalf("recompute 2: %v", err)
	}
	day2, _ := st.GetDayTimeline("2026-12-20", 0)
	found := false
	for _, it := range day2.Items {
		if it.PlaceName == name && it.UserConfirmed {
			found = true
		}
	}
	if !found {
		t.Fatalf("expected user-confirmed visit to survive recompute: %+v", day2.Items)
	}
}

func TestPlaceEnricherWithMockOSM(t *testing.T) {
	st := openTestStore(t)
	overpassSrv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if strings.Contains(r.FormValue("data"), "around:250,") {
			_, _ = w.Write([]byte(`{"elements":[{"id":3,"lat":37.7961,"lon":-122.4194,"tags":{"name":"News","shop":"newsagent"}}]}`))
			return
		}
		_ = json.NewEncoder(w).Encode(map[string]any{
			"elements": []map[string]any{
				{
					"id": 1, "lat": 37.79501, "lon": -122.41939,
					"tags": map[string]string{"name": "Ritual Coffee", "amenity": "cafe", "addr:housenumber": "1026", "addr:street": "Valencia St", "addr:city": "San Francisco"},
				},
				{
					"id": 2, "lat": 37.79530, "lon": -122.41900,
					"tags": map[string]string{"name": "Corner News", "shop": "newsagent"},
				},
			},
		})
	}))
	defer overpassSrv.Close()

	nomSrv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		_ = json.NewEncoder(w).Encode(map[string]any{
			"name":         "",
			"display_name": "1026 Valencia St, San Francisco, CA",
			"address": map[string]string{
				"house_number": "1026", "road": "Valencia St", "city": "San Francisco", "state": "CA", "country": "US",
			},
		})
	}))
	defer nomSrv.Close()

	base := time.Date(2026, 12, 20, 12, 0, 0, 0, time.UTC).UnixMilli()
	_, _, _, minMs, maxMs, _ := st.InsertPointsBatch("p", "P", nil, []RawPoint{
		{RecordedAtMs: base, Lat: 37.7950, Lon: -122.4194, AccuracyM: f64(10), ActivityType: "STILL"},
		{RecordedAtMs: base + 30*60_000, Lat: 37.7950, Lon: -122.4194, AccuracyM: f64(10), ActivityType: "STILL"},
	})
	visitIDs, _ := st.RecomputeRange(minMs, maxMs)
	if len(visitIDs) != 1 {
		t.Fatalf("expected 1 visit, got %d", len(visitIDs))
	}
	enricher := NewPlaceEnricher(st)
	enricher.overpassURL = overpassSrv.URL
	enricher.nominatimURL = nomSrv.URL
	if err := enricher.EnrichVisit(context.Background(), visitIDs[0], false); err != nil {
		t.Fatalf("enrich: %v", err)
	}
	it, _ := st.GetTimelineItem(visitIDs[0])
	if it.PlaceName != "Ritual Coffee" || len(it.Candidates) != 2 {
		t.Fatalf("unexpected enriched visit: %+v", it)
	}

	// A wider search should rank exact and partial matches first without
	// silently saving a new place when the editor is dismissed.
	srv := &Server{store: st, enricher: enricher}
	req := httptest.NewRequest(http.MethodPost, "/", strings.NewReader(`{"place_name":"  nEwS "}`))
	req.SetPathValue("id", strconv.FormatInt(it.ID, 10))
	rec := httptest.NewRecorder()
	srv.handleRefreshPlace(rec, req)
	var preview TimelineItem
	if err := json.Unmarshal(rec.Body.Bytes(), &preview); err != nil || rec.Code != 200 {
		t.Fatalf("lookup failed: %d %s", rec.Code, rec.Body)
	}
	if len(preview.Candidates) != 3 || preview.Candidates[0].Name != "News" ||
		preview.Candidates[0].PlaceID == nil || preview.Candidates[1].Name != "Corner News" {
		t.Fatalf("unexpected suggestions: %+v", preview.Candidates)
	}
	saved, err := st.GetTimelineItem(it.ID)
	if err != nil || saved.PlaceName != it.PlaceName || saved.Candidates[0].Name != it.Candidates[0].Name {
		t.Fatalf("lookup modified the visit: %+v (%v)", saved, err)
	}
}

func TestGoogleTimelineImportsAndExports(t *testing.T) {
	// 1. Android on-device Timeline.json
	st1 := openTestStore(t)
	androidJSON := `{
		"semanticSegments": [
			{
				"startTime": "2026-11-01T10:00:00Z",
				"endTime": "2026-11-01T10:30:00Z",
				"timelinePath": [
					{"point": "37.7749°, -122.4194°", "time": "2026-11-01T10:00:00Z"},
					{"point": "37.7755°, -122.4180°", "time": "2026-11-01T10:15:00Z"}
				],
				"visit": {"topCandidate": {"placeLocation": {"latLng": "37.7749°, -122.4194°"}}}
			}
		]
	}`
	r1, err := st1.ImportGoogleTimeline(strings.NewReader(androidJSON))
	if err != nil || r1.Format != "android_timeline_json" || r1.PointsInserted < 2 {
		t.Fatalf("android import failed: %+v err=%v", r1, err)
	}

	// 2. Legacy Records.json
	st2 := openTestStore(t)
	recordsJSON := `{
		"locations": [
			{"latitudeE7": 377749000, "longitudeE7": -1224194000, "accuracy": 15, "timestamp": "2026-11-02T09:00:00Z"},
			{"latitudeE7": 377760000, "longitudeE7": -1224180000, "accuracy": 12, "timestampMs": "1793610300000"}
		]
	}`
	r2, err := st2.ImportGoogleTimeline(strings.NewReader(recordsJSON))
	if err != nil || r2.Format != "takeout_records_json" || r2.PointsInserted != 2 {
		t.Fatalf("records import failed: %+v err=%v", r2, err)
	}

	// 3. Legacy Semantic Location History
	st3 := openTestStore(t)
	semanticJSON := `{
		"timelineObjects": [
			{
				"placeVisit": {
					"location": {"latitudeE7": 377749000, "longitudeE7": -1224194000, "name": "Tartine Bakery", "address": "600 Guerrero St"},
					"duration": {"startTimestamp": "2026-11-03T11:00:00Z", "endTimestamp": "2026-11-03T11:45:00Z"}
				}
			}
		]
	}`
	r3, err := st3.ImportGoogleTimeline(strings.NewReader(semanticJSON))
	if err != nil || r3.Format != "takeout_semantic_history" || r3.PlacesSeeded != 1 {
		t.Fatalf("semantic import failed: %+v err=%v", r3, err)
	}

	// Export checks
	pts, _ := st2.ExportPointsRange(0, time.Now().Add(48*time.Hour).UnixMilli())
	gpx, err := BuildGPX(pts)
	if err != nil || !bytes.Contains(gpx, []byte("<trkpt")) {
		t.Fatalf("gpx export failed: %v", err)
	}
	geo, err := BuildGeoJSON(pts)
	if err != nil || !bytes.Contains(geo, []byte("FeatureCollection")) {
		t.Fatalf("geojson export failed: %v", err)
	}
}

func TestHeatmapAndHTTPAuth(t *testing.T) {
	st := openTestStore(t)
	base := time.Date(2026, 12, 20, 10, 0, 0, 0, time.UTC).UnixMilli()
	_, _, _, _, _, _ = st.InsertPointsBatch("p", "P", nil, []RawPoint{
		{RecordedAtMs: base, Lat: 37.77490, Lon: -122.41940},
		{RecordedAtMs: base + 1000, Lat: 37.77491, Lon: -122.41941},
		{RecordedAtMs: base + 2000, Lat: 37.80000, Lon: -122.43000},
	})
	hm, err := st.QueryHeatmap(0, 0, false, [4]float64{}, 14)
	if err != nil || len(hm.Cells) != 2 || hm.TotalPoints != 3 {
		t.Fatalf("unexpected heatmap: %+v err=%v", hm, err)
	}
	hmBox, err := st.QueryHeatmap(base, base+2500, true, [4]float64{-122.425, 37.770, -122.415, 37.780}, 14)
	if err != nil || len(hmBox.Cells) != 1 || hmBox.Cells[0].Weight != 2 {
		t.Fatalf("unexpected bbox heatmap: %+v err=%v", hmBox, err)
	}

	srv := NewServer(st, nil, "secret-token")
	req := httptest.NewRequest(http.MethodGet, "/v1/ping", nil)
	rec := httptest.NewRecorder()
	srv.ServeHTTP(rec, req)
	if rec.Code != http.StatusUnauthorized {
		t.Fatalf("expected 401, got %d", rec.Code)
	}

	req2 := httptest.NewRequest(http.MethodGet, "/v1/ping", nil)
	req2.Header.Set("Authorization", "Bearer secret-token")
	rec2 := httptest.NewRecorder()
	srv.ServeHTTP(rec2, req2)
	if rec2.Code != http.StatusOK {
		t.Fatalf("expected 200, got %d", rec2.Code)
	}
}

func TestStickyAndRetroactivePlaceRename(t *testing.T) {
	st := openTestStore(t)
	day1 := time.Date(2026, 12, 18, 9, 0, 0, 0, time.UTC).UnixMilli()
	day2 := time.Date(2026, 12, 19, 9, 0, 0, 0, time.UTC).UnixMilli()
	day3 := time.Date(2026, 12, 20, 9, 0, 0, 0, time.UTC).UnixMilli()

	// Seed two distinct visits at the same spot on day1 and day2 (separated by a brief trip away).
	_, _, _, minMs, maxMs, err := st.InsertPointsBatch("p", "P", nil, []RawPoint{
		{RecordedAtMs: day1, Lat: 37.7750, Lon: -122.4190, AccuracyM: f64(8), ActivityType: "STILL"},
		{RecordedAtMs: day1 + 20*60_000, Lat: 37.77501, Lon: -122.41901, AccuracyM: f64(8), ActivityType: "STILL"},
		// Trip away between day1 and day2
		{RecordedAtMs: day1 + 60*60_000, Lat: 37.7850, Lon: -122.4090, AccuracyM: f64(8), ActivityType: "IN_VEHICLE"},
		{RecordedAtMs: day1 + 70*60_000, Lat: 37.7850, Lon: -122.4090, AccuracyM: f64(8), ActivityType: "STILL"},
		{RecordedAtMs: day2, Lat: 37.7750, Lon: -122.4190, AccuracyM: f64(8), ActivityType: "STILL"},
		{RecordedAtMs: day2 + 20*60_000, Lat: 37.77501, Lon: -122.41901, AccuracyM: f64(8), ActivityType: "STILL"},
	})
	if err != nil {
		t.Fatalf("insert: %v", err)
	}
	if _, err := st.RecomputeRange(minMs, maxMs); err != nil {
		t.Fatalf("recompute: %v", err)
	}
	d1, _ := st.GetDayTimeline("2026-12-18", 0)
	d2, _ := st.GetDayTimeline("2026-12-19", 0)
	var v1, v2 *TimelineItem
	for i := range d1.Items {
		if d1.Items[i].Kind == "visit" && d1.Items[i].StartMs == day1 {
			v1 = &d1.Items[i]
		}
	}
	for i := range d2.Items {
		if d2.Items[i].Kind == "visit" && d2.Items[i].StartMs == day2 {
			v2 = &d2.Items[i]
		}
	}
	if v1 == nil || v2 == nil || v1.ID == v2.ID {
		t.Fatalf("expected distinct visits v1=%v v2=%v", v1, v2)
	}

	bFalse := false
	bTrue := true
	n1 := "Temp Name"
	// 1. Single-visit rename leaves past visit untouched and creates no custom place.
	if _, err := st.UpdateTimelineItem(v2.ID, TimelineItemPatch{
		PlaceName:        &n1,
		SaveAsCustom:     &bFalse,
		ApplyRetroactive: &bFalse,
	}); err != nil {
		t.Fatalf("single rename: %v", err)
	}
	v1Check, _ := st.GetTimelineItem(v1.ID)
	if v1Check.PlaceName != "" {
		t.Fatalf("expected past visit unchanged, got %q", v1Check.PlaceName)
	}
	customs, _ := st.ListPlaces(true, "", 50)
	if len(customs) != 0 {
		t.Fatalf("expected 0 custom places, got %d", len(customs))
	}

	// 2. Sticky-only creates a custom place, leaves day1 untouched, and auto-names future day3.
	n2 := "Studio"
	if _, err := st.UpdateTimelineItem(v2.ID, TimelineItemPatch{
		PlaceName:        &n2,
		SaveAsCustom:     &bTrue,
		ApplyRetroactive: &bFalse,
	}); err != nil {
		t.Fatalf("sticky rename: %v", err)
	}
	v1Check2, _ := st.GetTimelineItem(v1.ID)
	if v1Check2.PlaceName != "" {
		t.Fatalf("expected past visit still unchanged after sticky-only, got %q", v1Check2.PlaceName)
	}
	_, _, _, fMin, fMax, _ := st.InsertPointsBatch("p", "P", nil, []RawPoint{
		{RecordedAtMs: day3 - 60*60_000, Lat: 37.7850, Lon: -122.4090, AccuracyM: f64(8), ActivityType: "IN_VEHICLE"},
		{RecordedAtMs: day3, Lat: 37.7750, Lon: -122.4190, AccuracyM: f64(8), ActivityType: "STILL"},
		{RecordedAtMs: day3 + 20*60_000, Lat: 37.77501, Lon: -122.41901, AccuracyM: f64(8), ActivityType: "STILL"},
	})
	if _, err := st.RecomputeRange(fMin, fMax); err != nil {
		t.Fatalf("recompute day3: %v", err)
	}
	d3, _ := st.GetDayTimeline("2026-12-20", 0)
	var v3 *TimelineItem
	for i := range d3.Items {
		if d3.Items[i].Kind == "visit" && d3.Items[i].StartMs == day3 {
			v3 = &d3.Items[i]
		}
	}
	if v3 == nil || v3.PlaceName != "Studio" {
		t.Fatalf("expected day3 visit auto-named Studio, got %+v", d3.Items)
	}

	// 3. Sticky + retroactive updates existing custom place in-place and renames day1 + day3.
	n3 := "Main Studio"
	updated, err := st.UpdateTimelineItem(v2.ID, TimelineItemPatch{
		PlaceName:        &n3,
		SaveAsCustom:     &bTrue,
		ApplyRetroactive: &bTrue,
	})
	if err != nil {
		t.Fatalf("retroactive rename: %v", err)
	}
	if updated.RetroactiveUpdated != 2 {
		t.Fatalf("expected 2 retroactive updates (day1 + day3), got %d", updated.RetroactiveUpdated)
	}
	customs2, _ := st.ListPlaces(true, "", 50)
	if len(customs2) != 1 || customs2[0].Name != "Main Studio" {
		t.Fatalf("expected 1 deduped custom place named Main Studio, got %+v", customs2)
	}
	v1Final, _ := st.GetTimelineItem(v1.ID)
	if v1Final.PlaceName != "Main Studio" || !v1Final.UserConfirmed {
		t.Fatalf("expected day1 renamed & confirmed, got %+v", v1Final)
	}
}

func TestHeatmapRecentBounds(t *testing.T) {
	st := openTestStore(t)
	oldDay := time.Date(2026, 11, 1, 12, 0, 0, 0, time.UTC).UnixMilli()
	newDay := time.Date(2026, 12, 20, 12, 0, 0, 0, time.UTC).UnixMilli()

	// Older distant visit in NYC, recent local visits in SF.
	_, _, _, minMs, maxMs, err := st.InsertPointsBatch("p", "P", nil, []RawPoint{
		{RecordedAtMs: oldDay, Lat: 40.7128, Lon: -74.0060, AccuracyM: f64(10), ActivityType: "STILL"},
		{RecordedAtMs: oldDay + 20*60_000, Lat: 40.7129, Lon: -74.0061, AccuracyM: f64(10), ActivityType: "STILL"},
		{RecordedAtMs: newDay, Lat: 37.7749, Lon: -122.4194, AccuracyM: f64(10), ActivityType: "STILL"},
		{RecordedAtMs: newDay + 20*60_000, Lat: 37.7750, Lon: -122.4193, AccuracyM: f64(10), ActivityType: "STILL"},
		{RecordedAtMs: newDay + 60*60_000, Lat: 37.7850, Lon: -122.4090, AccuracyM: f64(10), ActivityType: "STILL"},
		{RecordedAtMs: newDay + 80*60_000, Lat: 37.7851, Lon: -122.4091, AccuracyM: f64(10), ActivityType: "STILL"},
	})
	if err != nil {
		t.Fatalf("insert: %v", err)
	}
	if _, err := st.RecomputeRange(minMs, maxMs); err != nil {
		t.Fatalf("recompute: %v", err)
	}

	resp, err := st.QueryHeatmap(0, 0, false, [4]float64{}, 11)
	if err != nil {
		t.Fatalf("heatmap: %v", err)
	}
	if resp.RecentBounds == nil {
		t.Fatalf("expected non-nil recent_bounds")
	}
	rb := resp.RecentBounds
	if !(rb.MinLat > 37.0 && rb.MaxLat < 38.5 && rb.MinLon < -122.0) {
		t.Fatalf("expected SF recent_bounds excluding NYC, got %+v", rb)
	}
}

func TestArrivalAfterWalking(t *testing.T) {
	for _, activity := range []string{"STILL", "WALKING"} {
		points := []RawPoint{
			{Lat: 1, Lon: 2, RecordedAtMs: 100000, ActivityType: "WALKING"},
			{Lat: 1.001, Lon: 2, RecordedAtMs: 180000, ActivityType: "WALKING"},
		}
		// The phone retains one stationary sample every two minutes.
		for n := 0; n < 3; n++ {
			points = append(points, RawPoint{
				Lat: 1.002, Lon: 2, RecordedAtMs: int64(260000 + n*120000), ActivityType: activity,
			})
			segments := segmentChunk(filterNoisePoints(points), 4*60_000)
			wantVisit := n == 2 || (n == 1 && activity == "STILL")
			if gotVisit := len(segments) > 0 && segments[len(segments)-1].kind == "visit"; gotVisit != wantVisit {
				t.Fatalf("activity %s after %d minutes: %+v", activity, n*2, segments)
			}
		}
	}
}

func TestDayStartingPlace(t *testing.T) {
	const offset = -480
	midnight := time.Date(2026, 12, 22, 0, 0, 0, 0, time.FixedZone("client", offset*60))
	for _, tc := range []struct {
		name     string
		visitEnd int
		movement int
		tripAway bool
		carry    bool
	}{
		{"overnight gap", -1, 7, false, true},
		{"overnight trip", -2, -1, false, true},
		{"older visit", -25, 7, false, false},
		{"left last place", -4, 7, true, false},
		{"overnight visit already visible", 6, 7, false, false},
	} {
		t.Run(tc.name, func(t *testing.T) {
			st := openTestStore(t)
			ms := func(h int) int64 { return midnight.Add(time.Duration(h) * time.Hour).UnixMilli() }
			_, err := st.db.Exec(`
				INSERT INTO timeline_items(kind, start_ms, end_ms, day_key, place_name, lat, lon, polyline_json, distance_m)
				VALUES ('visit', ?, ?, '2026-12-22', 'Home', 1, 2, '[]', 0),
				       ('move', ?, ?, '2026-12-22', '', 4, 5, '[[2,1],[5,4]]', 500)
			`, ms(tc.visitEnd-8), ms(tc.visitEnd), ms(tc.movement), ms(tc.movement+2))
			if err != nil {
				t.Fatal(err)
			}
			if tc.tripAway {
				if _, err := st.db.Exec(`INSERT INTO timeline_items(kind, start_ms, end_ms, day_key) VALUES ('move', ?, ?, '2026-12-22')`, ms(-3), ms(-2)); err != nil {
					t.Fatal(err)
				}
			}
			day, err := st.GetDayTimeline("2026-12-22", offset)
			if err != nil {
				t.Fatal(err)
			}
			if tc.visitEnd > 0 {
				if day.StartingPlace != nil || day.Summary.VisitCount != 1 || len(day.Items) != 2 {
					t.Fatalf("duplicated overnight visit: %+v", day)
				}
				return
			}
			origin := day.StartingPlace
			if origin == nil || origin.PreviousDay != tc.carry || (origin.Name == "Home") != tc.carry || origin.Lat != 1 || origin.Lon != 2 {
				t.Fatalf("unexpected starting place: %+v", origin)
			}
			if len(day.Items) != 1 || day.Items[0].Kind != "move" || day.Summary.VisitCount != 0 || day.Summary.TotalDistanceM != 500 {
				t.Fatalf("changed recorded items or totals: %+v", day)
			}
		})
	}
}

func TestStartingPlaceMatchesNearbyAndRemembersCorrection(t *testing.T) {
	st := openTestStore(t)
	base := time.Date(2026, 12, 22, 0, 0, 0, 0, time.UTC).UnixMilli()
	for _, p := range []Place{
		{Name: "Park", Lat: 1.002, Lon: 2},
		{Name: "Home", Lat: 1.001, Lon: 2},
	} {
		if _, err := st.UpsertCustomPlace(p); err != nil {
			t.Fatal(err)
		}
	}
	_, err := st.db.Exec(`
		INSERT INTO timeline_items(kind, start_ms, end_ms, day_key, place_name, lat, lon, polyline_json)
		VALUES ('visit', ?, ?, '2026-12-21', 'Hotel', 4, 5, '[]'),
		       ('move', ?, ?, '2026-12-22', '', 4, 5, '[[2,1],[5,4]]')
	`, base-20000, base-10000, base+10000, base+20000)
	if err != nil {
		t.Fatal(err)
	}
	check := func(want string) TimelineItem {
		t.Helper()
		day, err := st.GetDayTimeline("2026-12-22", 0)
		if err != nil || day.StartingPlace == nil || day.StartingPlace.Name != want {
			t.Fatalf("expected %s, got %+v (%v)", want, day, err)
		}
		if len(day.Items) != 1 || day.Summary.VisitCount != 0 || day.Items[0].StartMs != base+10000 || day.Items[0].EndMs != base+20000 {
			t.Fatalf("unexpected trip changes: %+v", day)
		}
		return day.Items[0]
	}
	move := check("Home")
	park, err := st.ListPlaces(true, "Park", 1)
	if err != nil || len(park) != 1 {
		t.Fatalf("missing Park: %v", err)
	}
	if _, err := st.UpdateTimelineItem(move.ID, TimelineItemPatch{PlaceID: &park[0].ID}); err != nil {
		t.Fatal(err)
	}
	check("Park")
	name := "Friend’s house"
	if _, err := st.UpdateTimelineItem(move.ID, TimelineItemPatch{PlaceName: &name}); err != nil {
		t.Fatal(err)
	}
	if check(name).PlaceID != nil {
		t.Fatal("manual name still linked to Park")
	}
	previous, err := st.GetDayTimeline("2026-12-21", 0)
	if err != nil || len(previous.Items) != 1 || previous.Items[0].PlaceName != "Hotel" {
		t.Fatalf("previous visit changed: %+v (%v)", previous, err)
	}
}
