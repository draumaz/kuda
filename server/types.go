package main

const ServerVersion = "1.0.0"

// RawPoint is a single recorded location fix from a device or import.
type RawPoint struct {
	ID           int64    `json:"id,omitempty"`
	DeviceID     string   `json:"device_id"`
	RecordedAtMs int64    `json:"recorded_at_ms"`
	Lat          float64  `json:"lat"`
	Lon          float64  `json:"lon"`
	AccuracyM    *float64 `json:"accuracy_m,omitempty"`
	AltitudeM    *float64 `json:"altitude_m,omitempty"`
	SpeedMps     *float64 `json:"speed_mps,omitempty"`
	BearingDeg   *float64 `json:"bearing_deg,omitempty"`
	ActivityType string   `json:"activity_type,omitempty"`
	ActivityConf *int     `json:"activity_conf,omitempty"`
	BatteryPct   *int     `json:"battery_pct,omitempty"`
	Provider     string   `json:"provider,omitempty"`
	Source       string   `json:"source,omitempty"`
}

type BatchPushRequest struct {
	DeviceID   string     `json:"device_id"`
	DeviceName string     `json:"device_name,omitempty"`
	BatteryPct *int       `json:"battery_pct,omitempty"`
	Points     []RawPoint `json:"points"`
}

type BatchPushResponse struct {
	Accepted     int      `json:"accepted"`
	Deduped      int      `json:"deduped"`
	AffectedDays []string `json:"affected_days"`
	TotalPoints  int64    `json:"total_points"`
}

type Place struct {
	ID           int64   `json:"id"`
	Provider     string  `json:"provider"`
	ExternalID   string  `json:"external_id,omitempty"`
	Name         string  `json:"name"`
	Category     string  `json:"category"`
	Address      string  `json:"address,omitempty"`
	City         string  `json:"city,omitempty"`
	Country      string  `json:"country,omitempty"`
	Lat          float64 `json:"lat"`
	Lon          float64 `json:"lon"`
	RadiusM      float64 `json:"radius_m"`
	IsCustom     bool    `json:"is_custom"`
	CustomLabel  string  `json:"custom_label,omitempty"`
	IconHint     string  `json:"icon_hint,omitempty"`
	UpdatedAtMs  int64   `json:"updated_at_ms"`
	VisitCount   int     `json:"visit_count,omitempty"`
	TotalDwellMs int64   `json:"total_dwell_ms,omitempty"`
	LastVisitMs  int64   `json:"last_visit_ms,omitempty"`
}

type PlaceCandidate struct {
	ID        int64   `json:"id,omitempty"`
	PlaceID   *int64  `json:"place_id,omitempty"`
	Name      string  `json:"name"`
	Category  string  `json:"category"`
	Address   string  `json:"address,omitempty"`
	City      string  `json:"city,omitempty"`
	Country   string  `json:"country,omitempty"`
	Lat       float64 `json:"lat"`
	Lon       float64 `json:"lon"`
	DistanceM float64 `json:"distance_m"`
	Score     float64 `json:"score"`
	Provider  string  `json:"provider"`
}

type TimelineItem struct {
	ID              int64            `json:"id"`
	Kind            string           `json:"kind"` // "visit" or "move"
	StartMs         int64            `json:"start_ms"`
	EndMs           int64            `json:"end_ms"`
	DayKey          string           `json:"day_key"`
	Lat             float64          `json:"lat"`
	Lon             float64          `json:"lon"`
	PlaceID         *int64           `json:"place_id,omitempty"`
	PlaceName       string           `json:"place_name,omitempty"`
	PlaceCategory   string           `json:"place_category,omitempty"`
	PlaceAddress    string           `json:"place_address,omitempty"`
	PlaceConfidence float64          `json:"place_confidence,omitempty"`
	UserConfirmed   bool             `json:"user_confirmed"`
	ActivityMode    string           `json:"activity_mode,omitempty"`
	DistanceM       float64          `json:"distance_m"`
	Polyline        [][]float64      `json:"polyline,omitempty"`         // [lon, lat]
	SnappedPolyline [][]float64      `json:"snapped_polyline,omitempty"` // [lon, lat]
	PointCount         int              `json:"point_count"`
	Candidates         []PlaceCandidate `json:"candidates,omitempty"`
	RetroactiveUpdated int              `json:"retroactive_updated,omitempty"`
}

type DaySummary struct {
	TotalDistanceM   float64            `json:"total_distance_m"`
	MovingDurationMs int64              `json:"moving_duration_ms"`
	VisitCount       int                `json:"visit_count"`
	DistanceByMode   map[string]float64 `json:"distance_by_mode"`
	DurationByMode   map[string]int64   `json:"duration_by_mode"`
	PointCount       int                `json:"point_count"`
}

// StartingPlace provides context for a leading move without creating a visit.
type StartingPlace struct {
	Name        string  `json:"name,omitempty"`
	Address     string  `json:"address,omitempty"`
	Category    string  `json:"category,omitempty"`
	Lat         float64 `json:"lat"`
	Lon         float64 `json:"lon"`
	PreviousDay bool    `json:"previous_day,omitempty"`
}

type DayTimelineResponse struct {
	StartingPlace *StartingPlace `json:"starting_place,omitempty"`
	Date          string         `json:"date"`
	Items         []TimelineItem `json:"items"`
	Summary       DaySummary     `json:"summary"`
	RawPointCount int            `json:"raw_point_count"`
}

type CalendarDayStat struct {
	PointCount int     `json:"point_count"`
	VisitCount int     `json:"visit_count"`
	DistanceM  float64 `json:"distance_m"`
}

type CalendarResponse struct {
	Month string                     `json:"month"`
	Days  map[string]CalendarDayStat `json:"days"`
}

type HeatmapCell struct {
	Lat    float64 `json:"lat"`
	Lon    float64 `json:"lon"`
	Weight int     `json:"weight"`
}

type BoundsBox struct {
	MinLat    float64 `json:"min_lat"`
	MinLon    float64 `json:"min_lon"`
	MaxLat    float64 `json:"max_lat"`
	MaxLon    float64 `json:"max_lon"`
	CenterLat float64 `json:"center_lat"`
	CenterLon float64 `json:"center_lon"`
}

type HeatmapResponse struct {
	Cells         []HeatmapCell `json:"cells"`
	TotalPoints   int64         `json:"total_points"`
	ExploredCells int64         `json:"explored_cells"`
	CellSizeM     float64       `json:"cell_size_m"`
	RecentBounds  *BoundsBox    `json:"recent_bounds,omitempty"`
}

type SettingsPayload struct {
	GooglePlacesAPIKey   string `json:"google_places_api_key"`
	GooglePlacesKeySet   bool   `json:"google_places_key_set,omitempty"`
	OSRMURL              string `json:"osrm_url"`
	Units                string `json:"units"` // "metric" or "imperial"
	FogRadiusM           int    `json:"fog_radius_m"`
	MinVisitMinutes      int    `json:"min_visit_minutes"`
	AutoEnrichPlaces     bool   `json:"auto_enrich_places"`
}

type SettingsPatch struct {
	GooglePlacesAPIKey *string `json:"google_places_api_key,omitempty"`
	OSRMURL            *string `json:"osrm_url,omitempty"`
	Units              *string `json:"units,omitempty"`
	FogRadiusM         *int    `json:"fog_radius_m,omitempty"`
	MinVisitMinutes    *int    `json:"min_visit_minutes,omitempty"`
	AutoEnrichPlaces   *bool   `json:"auto_enrich_places,omitempty"`
}

type TimelineItemPatch struct {
	PlaceID       *int64  `json:"place_id,omitempty"`
	PlaceName     *string `json:"place_name,omitempty"`
	PlaceCategory *string `json:"place_category,omitempty"`
	PlaceAddress  *string `json:"place_address,omitempty"`
	UserConfirmed *bool   `json:"user_confirmed,omitempty"`
	ActivityMode  *string `json:"activity_mode,omitempty"`
	StartMs       *int64  `json:"start_ms,omitempty"`
	EndMs         *int64  `json:"end_ms,omitempty"`
	SaveAsCustom     *bool    `json:"save_as_custom,omitempty"`
	ApplyRetroactive *bool    `json:"apply_retroactive,omitempty"`
	CustomLabel      *string  `json:"custom_label,omitempty"`
	RadiusM          *float64 `json:"radius_m,omitempty"`
}

type DeviceStat struct {
	DeviceID       string `json:"device_id"`
	Name           string `json:"name"`
	LastSeenMs     int64  `json:"last_seen_ms"`
	LastBatteryPct *int   `json:"last_battery_pct,omitempty"`
	PointCount     int64  `json:"point_count"`
}

type AdminOverviewResponse struct {
	ServerVersion string       `json:"server_version"`
	UptimeSeconds int64        `json:"uptime_seconds"`
	DbPath        string       `json:"db_path"`
	DbSizeBytes   int64        `json:"db_size_bytes"`
	TotalPoints   int64        `json:"total_points"`
	TotalVisits   int64        `json:"total_visits"`
	TotalMoves    int64        `json:"total_moves"`
	TotalPlaces   int64        `json:"total_places"`
	CustomPlaces  int64        `json:"custom_places"`
	PendingPlaces int64        `json:"pending_places"`
	OldestPointMs int64        `json:"oldest_point_ms"`
	NewestPointMs int64        `json:"newest_point_ms"`
	Devices       []DeviceStat `json:"devices"`
}

type ImportResponse struct {
	Format          string `json:"format"`
	PointsInserted  int    `json:"points_inserted"`
	PointsDeduped   int    `json:"points_deduped"`
	VisitsSeeded    int    `json:"visits_seeded"`
	PlacesSeeded    int    `json:"places_seeded"`
	MinTimestampMs  int64  `json:"min_timestamp_ms"`
	MaxTimestampMs  int64  `json:"max_timestamp_ms"`
	DaysRecomputed  int    `json:"days_recomputed"`
}

type PingResponse struct {
	Status      string `json:"status"`
	Version     string `json:"version"`
	TotalPoints int64  `json:"total_points"`
	TotalVisits int64  `json:"total_visits"`
	TotalPlaces int64  `json:"total_places"`
}

type ErrorResponse struct {
	Error string `json:"error"`
}
