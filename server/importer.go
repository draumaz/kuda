package main

import (
	"encoding/json"
	"encoding/xml"
	"errors"
	"fmt"
	"io"
	"strconv"
	"strings"
	"time"
)

// ImportGoogleTimeline auto-detects and imports:
//  1. Android on-device Timeline.json (`semanticSegments`)
//  2. Legacy Takeout Records.json (`locations`)
//  3. Legacy Takeout Semantic Location History (`timelineObjects`)
func (s *Store) ImportGoogleTimeline(r io.Reader) (*ImportResponse, error) {
	raw, err := io.ReadAll(io.LimitReader(r, 256<<20))
	if err != nil {
		return nil, err
	}
	var probe map[string]json.RawMessage
	if err := json.Unmarshal(raw, &probe); err != nil {
		return nil, fmt.Errorf("invalid JSON: %w", err)
	}

	var resp *ImportResponse
	switch {
	case hasKey(probe, "semanticSegments"):
		resp, err = s.importSemanticSegments(raw)
	case hasKey(probe, "locations"):
		resp, err = s.importRecordsJSON(raw)
	case hasKey(probe, "timelineObjects"):
		resp, err = s.importSemanticHistory(raw)
	default:
		return nil, errors.New("unrecognized Google Timeline JSON format (expected semanticSegments, locations, or timelineObjects)")
	}
	if err != nil {
		return nil, err
	}

	if resp.MinTimestampMs > 0 && resp.MaxTimestampMs >= resp.MinTimestampMs {
		_, _ = s.RecomputeRange(resp.MinTimestampMs, resp.MaxTimestampMs)
		days := int((resp.MaxTimestampMs-resp.MinTimestampMs)/(24*3600*1000)) + 1
		if days < 1 {
			days = 1
		}
		resp.DaysRecomputed = days
	}

	_, _ = s.db.Exec(
		`INSERT INTO import_jobs(format, points_inserted, visits_seeded, created_at_ms) VALUES (?, ?, ?, ?)`,
		resp.Format, resp.PointsInserted, resp.VisitsSeeded, time.Now().UnixMilli(),
	)
	return resp, nil
}

func hasKey(m map[string]json.RawMessage, k string) bool {
	v, ok := m[k]
	return ok && len(v) > 2
}

// 1. Android on-device Timeline.json (`semanticSegments`).
func (s *Store) importSemanticSegments(raw []byte) (*ImportResponse, error) {
	var doc struct {
		SemanticSegments []struct {
			StartTime    string `json:"startTime"`
			EndTime      string `json:"endTime"`
			TimelinePath []struct {
				Point string `json:"point"`
				Time  string `json:"time"`
			} `json:"timelinePath"`
			Visit *struct {
				TopCandidate struct {
					PlaceID       string `json:"placeId"`
					SemanticType  string `json:"semanticType"`
					PlaceLocation struct {
						LatLng string `json:"latLng"`
					} `json:"placeLocation"`
				} `json:"topCandidate"`
			} `json:"visit"`
			Activity *struct {
				Start struct {
					LatLng string `json:"latLng"`
				} `json:"start"`
				End struct {
					LatLng string `json:"latLng"`
				} `json:"end"`
				DistanceMeters float64 `json:"distanceMeters"`
				TopCandidate   struct {
					Type string `json:"type"`
				} `json:"topCandidate"`
			} `json:"activity"`
		} `json:"semanticSegments"`
	}
	if err := json.Unmarshal(raw, &doc); err != nil {
		return nil, err
	}

	pts := make([]RawPoint, 0, len(doc.SemanticSegments)*4)
	resp := &ImportResponse{Format: "android_timeline_json"}

	for _, seg := range doc.SemanticSegments {
		for _, tp := range seg.TimelinePath {
			lat, lon, ok := parseLatLngString(tp.Point)
			ts := parseFlexTimeMs(tp.Time)
			if ok && ts > 0 {
				pts = append(pts, RawPoint{
					DeviceID:     "google-import",
					RecordedAtMs: ts,
					Lat:          lat,
					Lon:          lon,
					Provider:     "google_timeline",
					Source:       "google_import",
				})
			}
		}
		if seg.Visit != nil {
			lat, lon, ok := parseLatLngString(seg.Visit.TopCandidate.PlaceLocation.LatLng)
			startMs := parseFlexTimeMs(seg.StartTime)
			endMs := parseFlexTimeMs(seg.EndTime)
			if ok && startMs > 0 {
				act := "STILL"
				pts = append(pts, RawPoint{
					DeviceID: "google-import", RecordedAtMs: startMs, Lat: lat, Lon: lon,
					ActivityType: act, Provider: "google_visit", Source: "google_import",
				})
				if endMs > startMs {
					pts = append(pts, RawPoint{
						DeviceID: "google-import", RecordedAtMs: endMs, Lat: lat, Lon: lon,
						ActivityType: act, Provider: "google_visit", Source: "google_import",
					})
				}
				resp.VisitsSeeded++
			}
		}
		if seg.Activity != nil {
			mode := mapGoogleActivityType(seg.Activity.TopCandidate.Type)
			startMs := parseFlexTimeMs(seg.StartTime)
			endMs := parseFlexTimeMs(seg.EndTime)
			if lat, lon, ok := parseLatLngString(seg.Activity.Start.LatLng); ok && startMs > 0 {
				pts = append(pts, RawPoint{
					DeviceID: "google-import", RecordedAtMs: startMs, Lat: lat, Lon: lon,
					ActivityType: mode, Provider: "google_activity", Source: "google_import",
				})
			}
			if lat, lon, ok := parseLatLngString(seg.Activity.End.LatLng); ok && endMs > 0 {
				pts = append(pts, RawPoint{
					DeviceID: "google-import", RecordedAtMs: endMs, Lat: lat, Lon: lon,
					ActivityType: mode, Provider: "google_activity", Source: "google_import",
				})
			}
		}
	}

	acc, ded, _, minMs, maxMs, err := s.InsertPointsBatch("google-import", "Google Timeline Import", nil, pts)
	if err != nil {
		return nil, err
	}
	resp.PointsInserted = acc
	resp.PointsDeduped = ded
	resp.MinTimestampMs = minMs
	resp.MaxTimestampMs = maxMs
	return resp, nil
}

// 2. Legacy Takeout Records.json (`locations`).
func (s *Store) importRecordsJSON(raw []byte) (*ImportResponse, error) {
	var doc struct {
		Locations []struct {
			LatitudeE7  int64   `json:"latitudeE7"`
			LongitudeE7 int64   `json:"longitudeE7"`
			Accuracy    *float64 `json:"accuracy"`
			Altitude    *float64 `json:"altitude"`
			Velocity    *float64 `json:"velocity"`
			Heading     *float64 `json:"heading"`
			Timestamp   string  `json:"timestamp"`
			TimestampMs string  `json:"timestampMs"`
			Activity    []struct {
				Activity []struct {
					Type       string `json:"type"`
					Confidence int    `json:"confidence"`
				} `json:"activity"`
			} `json:"activity"`
		} `json:"locations"`
	}
	if err := json.Unmarshal(raw, &doc); err != nil {
		return nil, err
	}

	pts := make([]RawPoint, 0, len(doc.Locations))
	for _, loc := range doc.Locations {
		ts := parseFlexTimeMs(loc.Timestamp)
		if ts == 0 && loc.TimestampMs != "" {
			ts, _ = strconv.ParseInt(loc.TimestampMs, 10, 64)
		}
		if ts <= 0 {
			continue
		}
		lat := float64(loc.LatitudeE7) / 1e7
		lon := float64(loc.LongitudeE7) / 1e7
		if !validLatLon(lat, lon) {
			continue
		}
		act := "UNKNOWN"
		var conf *int
		if len(loc.Activity) > 0 && len(loc.Activity[0].Activity) > 0 {
			top := loc.Activity[0].Activity[0]
			act = mapGoogleActivityType(top.Type)
			c := top.Confidence
			conf = &c
		}
		pts = append(pts, RawPoint{
			DeviceID:     "google-takeout",
			RecordedAtMs: ts,
			Lat:          lat,
			Lon:          lon,
			AccuracyM:    loc.Accuracy,
			AltitudeM:    loc.Altitude,
			SpeedMps:     loc.Velocity,
			BearingDeg:   loc.Heading,
			ActivityType: act,
			ActivityConf: conf,
			Provider:     "google_records",
			Source:       "google_import",
		})
	}
	acc, ded, _, minMs, maxMs, err := s.InsertPointsBatch("google-takeout", "Google Takeout Records", nil, pts)
	if err != nil {
		return nil, err
	}
	return &ImportResponse{
		Format:         "takeout_records_json",
		PointsInserted: acc,
		PointsDeduped:  ded,
		MinTimestampMs: minMs,
		MaxTimestampMs: maxMs,
	}, nil
}

// 3. Legacy Takeout Semantic Location History (`timelineObjects`).
func (s *Store) importSemanticHistory(raw []byte) (*ImportResponse, error) {
	var doc struct {
		TimelineObjects []struct {
			PlaceVisit *struct {
				Location struct {
					LatitudeE7  int64  `json:"latitudeE7"`
					LongitudeE7 int64  `json:"longitudeE7"`
					PlaceID     string `json:"placeId"`
					Address     string `json:"address"`
					Name        string `json:"name"`
				} `json:"location"`
				Duration struct {
					StartTimestamp   string `json:"startTimestamp"`
					EndTimestamp     string `json:"endTimestamp"`
					StartTimestampMs string `json:"startTimestampMs"`
					EndTimestampMs   string `json:"endTimestampMs"`
				} `json:"duration"`
			} `json:"placeVisit"`
			ActivitySegment *struct {
				StartLocation struct {
					LatitudeE7  int64 `json:"latitudeE7"`
					LongitudeE7 int64 `json:"longitudeE7"`
				} `json:"startLocation"`
				EndLocation struct {
					LatitudeE7  int64 `json:"latitudeE7"`
					LongitudeE7 int64 `json:"longitudeE7"`
				} `json:"endLocation"`
				Duration struct {
					StartTimestamp   string `json:"startTimestamp"`
					EndTimestamp     string `json:"endTimestamp"`
					StartTimestampMs string `json:"startTimestampMs"`
					EndTimestampMs   string `json:"endTimestampMs"`
				} `json:"duration"`
				ActivityType string `json:"activityType"`
				WaypointPath *struct {
					Waypoints []struct {
						LatE7 int64 `json:"latE7"`
						LngE7 int64 `json:"lngE7"`
					} `json:"waypoints"`
				} `json:"waypointPath"`
				SimplifiedRawPath *struct {
					Points []struct {
						LatE7     int64  `json:"latE7"`
						LngE7     int64  `json:"lngE7"`
						Timestamp string `json:"timestamp"`
					} `json:"points"`
				} `json:"simplifiedRawPath"`
			} `json:"activitySegment"`
		} `json:"timelineObjects"`
	}
	if err := json.Unmarshal(raw, &doc); err != nil {
		return nil, err
	}

	pts := make([]RawPoint, 0)
	resp := &ImportResponse{Format: "takeout_semantic_history"}

	for _, obj := range doc.TimelineObjects {
		if pv := obj.PlaceVisit; pv != nil {
			lat := float64(pv.Location.LatitudeE7) / 1e7
			lon := float64(pv.Location.LongitudeE7) / 1e7
			startMs := parseFlexTimeMs(pv.Duration.StartTimestamp)
			if startMs == 0 {
				startMs, _ = strconv.ParseInt(pv.Duration.StartTimestampMs, 10, 64)
			}
			endMs := parseFlexTimeMs(pv.Duration.EndTimestamp)
			if endMs == 0 {
				endMs, _ = strconv.ParseInt(pv.Duration.EndTimestampMs, 10, 64)
			}
			if validLatLon(lat, lon) && startMs > 0 {
				if strings.TrimSpace(pv.Location.Name) != "" {
					_, _ = s.UpsertPlace(Place{
						Provider:   "google_import",
						ExternalID: nonEmpty(pv.Location.PlaceID, fmt.Sprintf("gi:%.5f,%.5f:%s", lat, lon, pv.Location.Name)),
						Name:       pv.Location.Name,
						Category:   "place",
						Address:    pv.Location.Address,
						Lat:        lat,
						Lon:        lon,
						RadiusM:    60,
					})
					resp.PlacesSeeded++
				}
				pts = append(pts, RawPoint{
					DeviceID: "google-semantic", RecordedAtMs: startMs, Lat: lat, Lon: lon,
					ActivityType: "STILL", Provider: "google_semantic", Source: "google_import",
				})
				if endMs > startMs {
					pts = append(pts, RawPoint{
						DeviceID: "google-semantic", RecordedAtMs: endMs, Lat: lat, Lon: lon,
						ActivityType: "STILL", Provider: "google_semantic", Source: "google_import",
					})
				}
				resp.VisitsSeeded++
			}
		}
		if as := obj.ActivitySegment; as != nil {
			startMs := parseFlexTimeMs(as.Duration.StartTimestamp)
			if startMs == 0 {
				startMs, _ = strconv.ParseInt(as.Duration.StartTimestampMs, 10, 64)
			}
			endMs := parseFlexTimeMs(as.Duration.EndTimestamp)
			if endMs == 0 {
				endMs, _ = strconv.ParseInt(as.Duration.EndTimestampMs, 10, 64)
			}
			mode := mapGoogleActivityType(as.ActivityType)
			if as.SimplifiedRawPath != nil && len(as.SimplifiedRawPath.Points) > 0 {
				for _, p := range as.SimplifiedRawPath.Points {
					ts := parseFlexTimeMs(p.Timestamp)
					if ts <= 0 {
						ts = startMs
					}
					pts = append(pts, RawPoint{
						DeviceID: "google-semantic", RecordedAtMs: ts,
						Lat: float64(p.LatE7) / 1e7, Lon: float64(p.LngE7) / 1e7,
						ActivityType: mode, Provider: "google_semantic", Source: "google_import",
					})
				}
			} else if as.WaypointPath != nil && len(as.WaypointPath.Waypoints) > 0 && startMs > 0 && endMs > startMs {
				step := (endMs - startMs) / int64(len(as.WaypointPath.Waypoints)+1)
				for idx, wp := range as.WaypointPath.Waypoints {
					pts = append(pts, RawPoint{
						DeviceID: "google-semantic", RecordedAtMs: startMs + step*int64(idx+1),
						Lat: float64(wp.LatE7) / 1e7, Lon: float64(wp.LngE7) / 1e7,
						ActivityType: mode, Provider: "google_semantic", Source: "google_import",
					})
				}
			} else if startMs > 0 && endMs > startMs {
				pts = append(pts, RawPoint{
					DeviceID: "google-semantic", RecordedAtMs: startMs,
					Lat: float64(as.StartLocation.LatitudeE7) / 1e7, Lon: float64(as.StartLocation.LongitudeE7) / 1e7,
					ActivityType: mode, Provider: "google_semantic", Source: "google_import",
				})
				pts = append(pts, RawPoint{
					DeviceID: "google-semantic", RecordedAtMs: endMs,
					Lat: float64(as.EndLocation.LatitudeE7) / 1e7, Lon: float64(as.EndLocation.LongitudeE7) / 1e7,
					ActivityType: mode, Provider: "google_semantic", Source: "google_import",
				})
			}
		}
	}

	acc, ded, _, minMs, maxMs, err := s.InsertPointsBatch("google-semantic", "Google Semantic History", nil, pts)
	if err != nil {
		return nil, err
	}
	resp.PointsInserted = acc
	resp.PointsDeduped = ded
	resp.MinTimestampMs = minMs
	resp.MaxTimestampMs = maxMs
	return resp, nil
}

func parseLatLngString(s string) (lat, lon float64, ok bool) {
	s = strings.TrimSpace(s)
	if s == "" {
		return 0, 0, false
	}
	s = strings.TrimPrefix(s, "geo:")
	s = strings.ReplaceAll(s, "°", "")
	parts := strings.Split(s, ",")
	if len(parts) != 2 {
		return 0, 0, false
	}
	var err1, err2 error
	lat, err1 = strconv.ParseFloat(strings.TrimSpace(parts[0]), 64)
	lon, err2 = strconv.ParseFloat(strings.TrimSpace(parts[1]), 64)
	if err1 != nil || err2 != nil || !validLatLon(lat, lon) {
		return 0, 0, false
	}
	return lat, lon, true
}

func parseFlexTimeMs(s string) int64 {
	s = strings.TrimSpace(s)
	if s == "" {
		return 0
	}
	if t, err := time.Parse(time.RFC3339Nano, s); err == nil {
		return t.UnixMilli()
	}
	if t, err := time.Parse(time.RFC3339, s); err == nil {
		return t.UnixMilli()
	}
	if t, err := time.Parse("2006-01-02T15:04:05.000-07:00", s); err == nil {
		return t.UnixMilli()
	}
	return 0
}

func mapGoogleActivityType(raw string) string {
	switch strings.ToUpper(strings.TrimSpace(raw)) {
	case "STILL":
		return "STILL"
	case "WALKING", "ON_FOOT", "RUNNING":
		return "WALKING"
	case "CYCLING", "ON_BICYCLE":
		return "ON_BICYCLE"
	case "IN_VEHICLE", "IN_PASSENGER_VEHICLE", "MOTORCYCLING", "IN_TAXI":
		return "IN_VEHICLE"
	case "IN_BUS", "IN_TRAIN", "IN_SUBWAY", "IN_TRAM", "IN_FERRY":
		return "IN_TRANSIT"
	case "FLYING":
		return "FLYING"
	default:
		return "UNKNOWN"
	}
}

// ExportGPX builds a standards-compliant GPX 1.1 document for the given raw points.
func BuildGPX(points []RawPoint) ([]byte, error) {
	type trkpt struct {
		Lat  float64 `xml:"lat,attr"`
		Lon  float64 `xml:"lon,attr"`
		Ele  *float64 `xml:"ele,omitempty"`
		Time string  `xml:"time"`
	}
	type gpx struct {
		XMLName xml.Name `xml:"gpx"`
		Version string   `xml:"version,attr"`
		Creator string   `xml:"creator,attr"`
		XMLNS   string   `xml:"xmlns,attr"`
		Trk     struct {
			Name   string  `xml:"name"`
			Trkseg []trkpt `xml:"trkpt"`
		} `xml:"trk"`
	}
	doc := gpx{
		Version: "1.1",
		Creator: "Kuda " + ServerVersion,
		XMLNS:   "http://www.topografix.com/GPX/1/1",
	}
	doc.Trk.Name = "Kuda Location History"
	doc.Trk.Trkseg = make([]trkpt, 0, len(points))
	for _, p := range points {
		doc.Trk.Trkseg = append(doc.Trk.Trkseg, trkpt{
			Lat:  p.Lat,
			Lon:  p.Lon,
			Ele:  p.AltitudeM,
			Time: time.UnixMilli(p.RecordedAtMs).UTC().Format(time.RFC3339),
		})
	}
	out, err := xml.MarshalIndent(doc, "", "  ")
	if err != nil {
		return nil, err
	}
	return append([]byte(xml.Header), out...), nil
}

// BuildGeoJSON builds a GeoJSON FeatureCollection for the given raw points.
func BuildGeoJSON(points []RawPoint) ([]byte, error) {
	features := make([]map[string]any, 0, len(points))
	for _, p := range points {
		props := map[string]any{
			"recorded_at":   time.UnixMilli(p.RecordedAtMs).UTC().Format(time.RFC3339),
			"device_id":     p.DeviceID,
			"activity_type": p.ActivityType,
			"source":        p.Source,
		}
		if p.AccuracyM != nil {
			props["accuracy_m"] = *p.AccuracyM
		}
		if p.SpeedMps != nil {
			props["speed_mps"] = *p.SpeedMps
		}
		features = append(features, map[string]any{
			"type": "Feature",
			"geometry": map[string]any{
				"type":        "Point",
				"coordinates": []float64{p.Lon, p.Lat},
			},
			"properties": props,
		})
	}
	fc := map[string]any{
		"type":     "FeatureCollection",
		"features": features,
	}
	return json.MarshalIndent(fc, "", "  ")
}
