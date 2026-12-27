package main

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"io"
	"log"
	"math"
	"net/http"
	"net/url"
	"sort"
	"strings"
	"sync"
	"time"
)

type PlaceEnricher struct {
	store        *Store
	httpClient   *http.Client
	overpassURL  string
	nominatimURL string
	queue        chan int64
	mu           sync.Mutex
	lastOsmReq   time.Time
}

func NewPlaceEnricher(store *Store) *PlaceEnricher {
	return &PlaceEnricher{
		store: store,
		httpClient: &http.Client{
			Timeout: 12 * time.Second,
		},
		overpassURL:  "https://overpass-api.de/api/interpreter",
		nominatimURL: "https://nominatim.openstreetmap.org/reverse",
		queue:        make(chan int64, 512),
	}
}

func (e *PlaceEnricher) Enqueue(itemIDs ...int64) {
	for _, id := range itemIDs {
		select {
		case e.queue <- id:
		default:
		}
	}
}

func (e *PlaceEnricher) Run(ctx context.Context) {
	ticker := time.NewTicker(45 * time.Second)
	defer ticker.Stop()

	e.sweepPending()
	for {
		select {
		case <-ctx.Done():
			return
		case id := <-e.queue:
			if err := e.EnrichVisit(ctx, id, false); err != nil {
				log.Printf("place enrich visit %d: %v", id, err)
			}
		case <-ticker.C:
			e.sweepPending()
		}
	}
}

func (e *PlaceEnricher) sweepPending() {
	settings, err := e.store.GetSettings()
	if err != nil || !settings.AutoEnrichPlaces {
		return
	}
	cutoff := time.Now().Add(-6 * time.Hour).UnixMilli()
	rows, err := e.store.db.Query(`
		SELECT id FROM timeline_items
		WHERE kind = 'visit' AND place_id IS NULL AND user_confirmed = 0
		  AND (enrich_attempted_ms = 0 OR enrich_attempted_ms < ?)
		ORDER BY start_ms DESC
		LIMIT 20
	`, cutoff)
	if err != nil {
		return
	}
	var ids []int64
	for rows.Next() {
		var id int64
		if err := rows.Scan(&id); err == nil {
			ids = append(ids, id)
		}
	}
	rows.Close()
	for _, id := range ids {
		e.Enqueue(id)
	}
}

func (e *PlaceEnricher) EnrichVisit(ctx context.Context, itemID int64, force bool) error {
	it, err := e.store.GetTimelineItem(itemID)
	if err != nil || it.Kind != "visit" {
		return err
	}
	if it.UserConfirmed && !force {
		return nil
	}
	settings, err := e.store.GetSettings()
	if err != nil {
		return err
	}
	if !settings.AutoEnrichPlaces && !force {
		return nil
	}

	nowMs := time.Now().UnixMilli()
	_, _ = e.store.db.Exec(`UPDATE timeline_items SET enrich_attempted_ms = ? WHERE id = ?`, nowMs, itemID)

	// 1. Custom place or local cache match.
	if !force {
		if matched, isCustom, mErr := e.store.FindMatchingPlace(it.Lat, it.Lon, 40.0); mErr == nil && matched != nil {
			conf := 0.85
			if isCustom {
				conf = 1.0
			}
			_, err = e.store.db.Exec(`
				UPDATE timeline_items
				SET place_id = ?, place_name = ?, place_category = ?, place_address = ?, place_confidence = ?
				WHERE id = ?
			`, matched.ID, matched.Name, matched.Category, matched.Address, conf, itemID)
			return err
		}
	}

	dwellMin := float64(it.EndMs-it.StartMs) / 60000.0
	var candidates []PlaceCandidate
	var fallbackAddr, fallbackCity, fallbackCountry, fallbackName string

	// 2. Optional Google Places API (New).
	if strings.TrimSpace(settings.GooglePlacesAPIKey) != "" {
		gCands, gErr := e.queryGooglePlaces(ctx, settings.GooglePlacesAPIKey, it.Lat, it.Lon, dwellMin, 75, 5)
		if gErr == nil && len(gCands) > 0 {
			candidates = gCands
		} else if gErr != nil {
			log.Printf("google places fallback to OSM for visit %d: %v", itemID, gErr)
		}
	}

	// 3. Zero-key OpenStreetMap Overpass + Nominatim.
	if len(candidates) == 0 {
		e.waitRateLimit(ctx)
		osmCands, oErr := e.queryOverpass(ctx, it.Lat, it.Lon, dwellMin, 80, 25)
		if oErr != nil {
			log.Printf("overpass error for visit %d: %v", itemID, oErr)
		} else {
			candidates = osmCands
		}

		e.waitRateLimit(ctx)
		addr, city, country, name, nErr := e.queryNominatim(ctx, it.Lat, it.Lon)
		if nErr == nil {
			fallbackAddr = addr
			fallbackCity = city
			fallbackCountry = country
			fallbackName = name
			for i := range candidates {
				if candidates[i].Address == "" {
					candidates[i].Address = addr
				}
				if candidates[i].City == "" {
					candidates[i].City = city
				}
				if candidates[i].Country == "" {
					candidates[i].Country = country
				}
			}
		}
	}

	if len(candidates) == 0 && fallbackName == "" && fallbackAddr == "" {
		return nil
	}

	if len(candidates) == 0 {
		candidates = []PlaceCandidate{{
			Name:      nonEmpty(fallbackName, fallbackAddr),
			Category:  "address",
			Address:   fallbackAddr,
			City:      fallbackCity,
			Country:   fallbackCountry,
			Lat:       it.Lat,
			Lon:       it.Lon,
			DistanceM: 0,
			Score:     0.5,
			Provider:  "nominatim",
		}}
	}

	if len(candidates) > 5 {
		candidates = candidates[:5]
	}

	// Persist top candidates and winning place.
	_, _ = e.store.db.Exec(`DELETE FROM place_candidates WHERE timeline_item_id = ?`, itemID)
	var winner *Place
	for i, c := range candidates {
		saved, sErr := e.cacheCandidate(c)
		var pid *int64
		if sErr == nil && saved != nil {
			id := saved.ID
			pid = &id
			if i == 0 {
				winner = saved
			}
		}
		_, _ = e.store.db.Exec(`
			INSERT INTO place_candidates (timeline_item_id, place_id, name, category, address, city, country, lat, lon, distance_m, score, provider)
			VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
		`, itemID, nullableInt64(pid), c.Name, c.Category, c.Address, c.City, c.Country, c.Lat, c.Lon, c.DistanceM, c.Score, c.Provider)
	}

	if winner != nil {
		conf := math.Min(0.95, math.Max(0.4, candidates[0].Score))
		_, err = e.store.db.Exec(`
			UPDATE timeline_items
			SET place_id = ?, place_name = ?, place_category = ?, place_address = ?, place_confidence = ?
			WHERE id = ? AND (user_confirmed = 0 OR ? = 1)
		`, winner.ID, winner.Name, winner.Category, winner.Address, conf, itemID, boolToInt(force))
	}
	return err
}

func (e *PlaceEnricher) waitRateLimit(ctx context.Context) {
	e.mu.Lock()
	defer e.mu.Unlock()
	wait := 1100*time.Millisecond - time.Since(e.lastOsmReq)
	if wait > 0 {
		t := time.NewTimer(wait)
		select {
		case <-ctx.Done():
			t.Stop()
		case <-t.C:
		}
	}
	e.lastOsmReq = time.Now()
}

func (e *PlaceEnricher) cacheCandidate(c PlaceCandidate) (*Place, error) {
	return e.store.UpsertPlace(Place{
		Provider:   c.Provider,
		ExternalID: fmt.Sprintf("%s:%.5f,%.5f:%s", c.Provider, c.Lat, c.Lon, c.Name),
		Name:       c.Name,
		Category:   c.Category,
		Address:    c.Address,
		City:       c.City,
		Country:    c.Country,
		Lat:        c.Lat,
		Lon:        c.Lon,
		RadiusM:    60,
	})
}

// A typed name is a preview. Keep it on the user's server and never change
// the saved visit until the user confirms their selection.
func (e *PlaceEnricher) lookupByName(ctx context.Context, it *TimelineItem, name string) ([]PlaceCandidate, error) {
	const radius = 250
	settings, err := e.store.GetSettings()
	if err != nil {
		return nil, err
	}
	dwell := float64(it.EndMs-it.StartMs) / 60000
	var nearby []PlaceCandidate
	if key := strings.TrimSpace(settings.GooglePlacesAPIKey); key != "" {
		nearby, err = e.queryGooglePlaces(ctx, key, it.Lat, it.Lon, dwell, radius, 20)
	}
	if len(nearby) == 0 {
		e.waitRateLimit(ctx)
		nearby, err = e.queryOverpass(ctx, it.Lat, it.Lon, dwell, radius, 500)
	}
	query := strings.ToLower(name)
	rank := func(c PlaceCandidate) int {
		n := strings.ToLower(strings.TrimSpace(c.Name))
		switch {
		case n == query:
			return 0
		case strings.Contains(n, query):
			return 1
		default:
			return 2
		}
	}
	// Keep existing place IDs and reverse-geocoded addresses when possible.
	all := append(it.Candidates, nearby...)
	sort.SliceStable(all, func(i, j int) bool {
		a, b := rank(all[i]), rank(all[j])
		if a != b {
			return a < b
		}
		return all[i].Score > all[j].Score
	})
	seen := make(map[string]bool)
	var results []PlaceCandidate
	for _, c := range all {
		key := strings.ToLower(c.Name)
		if seen[key] || (c.DistanceM > 80 && rank(c) == 2) {
			continue
		}
		seen[key] = true
		if c.PlaceID == nil {
			saved, saveErr := e.cacheCandidate(c)
			if saveErr != nil {
				return nil, saveErr
			}
			c.PlaceID = &saved.ID
		}
		results = append(results, c)
		if len(results) == 5 {
			break
		}
	}
	if len(results) == 0 {
		return nil, err
	}
	return results, nil
}

func (e *PlaceEnricher) queryOverpass(ctx context.Context, lat, lon, dwellMin float64, radius, limit int) ([]PlaceCandidate, error) {
	query := fmt.Sprintf(`[out:json][timeout:10];nwr(around:%d,%.6f,%.6f)["name"];out center %d;`, radius, lat, lon, limit)
	form := url.Values{}
	form.Set("data", query)
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, e.overpassURL, strings.NewReader(form.Encode()))
	if err != nil {
		return nil, err
	}
	req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	req.Header.Set("User-Agent", "Kuda/1.0 (self-hosted timeline)")

	resp, err := e.httpClient.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return nil, fmt.Errorf("overpass HTTP %d", resp.StatusCode)
	}
	var payload struct {
		Elements []struct {
			ID     int64   `json:"id"`
			Lat    float64 `json:"lat"`
			Lon    float64 `json:"lon"`
			Center *struct {
				Lat float64 `json:"lat"`
				Lon float64 `json:"lon"`
			} `json:"center"`
			Tags map[string]string `json:"tags"`
		} `json:"elements"`
	}
	if err := json.NewDecoder(io.LimitReader(resp.Body, 2<<20)).Decode(&payload); err != nil {
		return nil, err
	}

	candidates := make([]PlaceCandidate, 0)
	seen := make(map[string]bool)
	for _, el := range payload.Elements {
		name := strings.TrimSpace(el.Tags["name"])
		if name == "" {
			continue
		}
		key := strings.ToLower(name)
		if seen[key] {
			continue
		}
		pLat, pLon := el.Lat, el.Lon
		if pLat == 0 && pLon == 0 && el.Center != nil {
			pLat, pLon = el.Center.Lat, el.Center.Lon
		}
		if !validLatLon(pLat, pLon) {
			continue
		}
		cat, tagBonus := classifyOsmTags(el.Tags)
		if cat == "" {
			continue
		}
		seen[key] = true
		dist := haversineMeters(lat, lon, pLat, pLon)
		score := scoreCandidate(dist, tagBonus, cat, dwellMin)
		addr := formatOsmAddress(el.Tags)
		candidates = append(candidates, PlaceCandidate{
			Name:      name,
			Category:  cat,
			Address:   addr,
			City:      el.Tags["addr:city"],
			Country:   el.Tags["addr:country"],
			Lat:       pLat,
			Lon:       pLon,
			DistanceM: dist,
			Score:     score,
			Provider:  "osm",
		})
	}
	sort.Slice(candidates, func(i, j int) bool {
		return candidates[i].Score > candidates[j].Score
	})
	return candidates, nil
}

func classifyOsmTags(tags map[string]string) (category string, bonus float64) {
	// Skip highways / bus route relations / non-place boundaries.
	if tags["highway"] != "" && tags["amenity"] == "" && tags["public_transport"] == "" {
		return "", 0
	}
	switch {
	case tags["amenity"] != "":
		return tags["amenity"], 0.25
	case tags["shop"] != "":
		return "shop:" + tags["shop"], 0.25
	case tags["tourism"] != "":
		return tags["tourism"], 0.22
	case tags["leisure"] != "":
		return tags["leisure"], 0.20
	case tags["healthcare"] != "":
		return "healthcare:" + tags["healthcare"], 0.22
	case tags["office"] != "":
		return "office", 0.18
	case tags["craft"] != "":
		return "craft:" + tags["craft"], 0.18
	case tags["aeroway"] != "":
		return "airport", 0.28
	case tags["railway"] == "station" || tags["public_transport"] == "station":
		return "transit_station", 0.22
	case tags["building"] != "" && tags["building"] != "yes" && tags["building"] != "house" && tags["building"] != "residential":
		return tags["building"], 0.08
	default:
		return "", 0
	}
}

func scoreCandidate(distM, tagBonus float64, category string, dwellMin float64) float64 {
	distScore := 1.0 / (1.0 + distM/25.0)
	dwellBoost := 0.0
	cat := strings.ToLower(category)
	switch {
	case strings.Contains(cat, "restaurant") || strings.Contains(cat, "cafe") || strings.Contains(cat, "bar") || strings.Contains(cat, "pub") || strings.Contains(cat, "cinema") || strings.Contains(cat, "fitness") || strings.Contains(cat, "gym"):
		if dwellMin >= 20 {
			dwellBoost = 0.15
		}
	case strings.Contains(cat, "office") || strings.Contains(cat, "university") || strings.Contains(cat, "school") || strings.Contains(cat, "library"):
		if dwellMin >= 45 {
			dwellBoost = 0.18
		}
	case strings.Contains(cat, "fuel") || strings.Contains(cat, "convenience") || strings.Contains(cat, "pharmacy") || strings.Contains(cat, "fast_food") || strings.Contains(cat, "bank"):
		if dwellMin >= 2 && dwellMin <= 20 {
			dwellBoost = 0.15
		}
	}
	return math.Min(0.99, distScore*0.65+tagBonus+dwellBoost)
}

func formatOsmAddress(tags map[string]string) string {
	num := strings.TrimSpace(tags["addr:housenumber"])
	street := strings.TrimSpace(tags["addr:street"])
	city := strings.TrimSpace(tags["addr:city"])
	parts := make([]string, 0, 2)
	line1 := strings.TrimSpace(num + " " + street)
	if line1 != "" {
		parts = append(parts, line1)
	}
	if city != "" {
		parts = append(parts, city)
	}
	return strings.Join(parts, ", ")
}

func (e *PlaceEnricher) queryNominatim(ctx context.Context, lat, lon float64) (address, city, country, name string, err error) {
	u := fmt.Sprintf("%s?format=jsonv2&lat=%.6f&lon=%.6f&addressdetails=1&zoom=18", e.nominatimURL, lat, lon)
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, u, nil)
	if err != nil {
		return "", "", "", "", err
	}
	req.Header.Set("User-Agent", "Kuda/1.0 (self-hosted timeline)")
	resp, err := e.httpClient.Do(req)
	if err != nil {
		return "", "", "", "", err
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return "", "", "", "", fmt.Errorf("nominatim HTTP %d", resp.StatusCode)
	}
	var payload struct {
		Name        string            `json:"name"`
		DisplayName string            `json:"display_name"`
		Address     map[string]string `json:"address"`
	}
	if err := json.NewDecoder(io.LimitReader(resp.Body, 1<<20)).Decode(&payload); err != nil {
		return "", "", "", "", err
	}
	a := payload.Address
	city = nonEmpty(a["city"], nonEmpty(a["town"], nonEmpty(a["village"], a["suburb"])))
	country = a["country"]
	line1 := strings.TrimSpace(a["house_number"] + " " + a["road"])
	parts := make([]string, 0, 3)
	if line1 != "" {
		parts = append(parts, line1)
	}
	if city != "" {
		parts = append(parts, city)
	}
	if a["state"] != "" {
		parts = append(parts, a["state"])
	}
	address = strings.Join(parts, ", ")
	if address == "" {
		address = payload.DisplayName
	}
	name = nonEmpty(payload.Name, line1)
	return address, city, country, name, nil
}

func (e *PlaceEnricher) queryGooglePlaces(ctx context.Context, apiKey string, lat, lon, dwellMin float64, radius, limit int) ([]PlaceCandidate, error) {
	body := map[string]any{
		"maxResultCount": limit,
		"locationRestriction": map[string]any{
			"circle": map[string]any{
				"center": map[string]float64{"latitude": lat, "longitude": lon},
				"radius": radius,
			},
		},
	}
	buf, _ := json.Marshal(body)
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, "https://places.googleapis.com/v1/places:searchNearby", bytes.NewReader(buf))
	if err != nil {
		return nil, err
	}
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("X-Goog-Api-Key", apiKey)
	req.Header.Set("X-Goog-FieldMask", "places.id,places.displayName,places.formattedAddress,places.location,places.primaryType")
	resp, err := e.httpClient.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return nil, fmt.Errorf("google places HTTP %d", resp.StatusCode)
	}
	var payload struct {
		Places []struct {
			ID          string `json:"id"`
			DisplayName struct {
				Text string `json:"text"`
			} `json:"displayName"`
			FormattedAddress string `json:"formattedAddress"`
			PrimaryType      string `json:"primaryType"`
			Location         struct {
				Latitude  float64 `json:"latitude"`
				Longitude float64 `json:"longitude"`
			} `json:"location"`
		} `json:"places"`
	}
	if err := json.NewDecoder(io.LimitReader(resp.Body, 1<<20)).Decode(&payload); err != nil {
		return nil, err
	}
	out := make([]PlaceCandidate, 0, len(payload.Places))
	for _, p := range payload.Places {
		if p.DisplayName.Text == "" {
			continue
		}
		dist := haversineMeters(lat, lon, p.Location.Latitude, p.Location.Longitude)
		cat := nonEmpty(p.PrimaryType, "place")
		out = append(out, PlaceCandidate{
			Name:      p.DisplayName.Text,
			Category:  cat,
			Address:   p.FormattedAddress,
			Lat:       p.Location.Latitude,
			Lon:       p.Location.Longitude,
			DistanceM: dist,
			Score:     scoreCandidate(dist, 0.28, cat, dwellMin),
			Provider:  "google",
		})
	}
	sort.Slice(out, func(i, j int) bool {
		return out[i].Score > out[j].Score
	})
	return out, nil
}

func (e *PlaceEnricher) SnapMoveOSRM(ctx context.Context, itemID int64) error {
	settings, err := e.store.GetSettings()
	if err != nil || strings.TrimSpace(settings.OSRMURL) == "" {
		return nil
	}
	it, err := e.store.GetTimelineItem(itemID)
	if err != nil || it.Kind != "move" || len(it.Polyline) < 2 || len(it.Polyline) > 100 {
		return nil
	}
	profile := "driving"
	switch it.ActivityMode {
	case "walking":
		profile = "foot"
	case "cycling":
		profile = "bike"
	case "flying":
		return nil
	}
	coords := make([]string, len(it.Polyline))
	for i, c := range it.Polyline {
		coords[i] = fmt.Sprintf("%.6f,%.6f", c[0], c[1])
	}
	u := fmt.Sprintf("%s/match/v1/%s/%s?geometries=geojson&overview=full",
		strings.TrimRight(settings.OSRMURL, "/"), profile, strings.Join(coords, ";"))
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, u, nil)
	if err != nil {
		return err
	}
	resp, err := e.httpClient.Do(req)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return nil
	}
	var payload struct {
		Matchings []struct {
			Geometry struct {
				Coordinates [][]float64 `json:"coordinates"`
			} `json:"geometry"`
		} `json:"matchings"`
	}
	if err := json.NewDecoder(io.LimitReader(resp.Body, 4<<20)).Decode(&payload); err != nil {
		return err
	}
	snapped := make([][]float64, 0)
	for _, m := range payload.Matchings {
		snapped = append(snapped, m.Geometry.Coordinates...)
	}
	if len(snapped) >= 2 {
		b, _ := json.Marshal(snapped)
		_, _ = e.store.db.Exec(`UPDATE timeline_items SET snapped_polyline_json = ? WHERE id = ?`, string(b), itemID)
	}
	return nil
}

func boolToInt(b bool) int {
	if b {
		return 1
	}
	return 0
}
