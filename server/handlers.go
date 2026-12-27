package main

import (
	"compress/gzip"
	"context"
	"crypto/subtle"
	"database/sql"
	"embed"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"io/fs"
	"log"
	"net/http"
	"path"
	"strconv"
	"strings"
	"time"
)

//go:embed all:webdist
var embeddedWeb embed.FS

const maxBatchBodyBytes = 32 << 20 // 32 MiB

type Server struct {
	store     *Store
	enricher  *PlaceEnricher
	authToken string
	startedAt time.Time
	mux       *http.ServeMux
	webFS     fs.FS
}

func NewServer(store *Store, enricher *PlaceEnricher, authToken string) *Server {
	sub, err := fs.Sub(embeddedWeb, "webdist")
	if err != nil {
		sub = embeddedWeb
	}
	s := &Server{
		store:     store,
		enricher:  enricher,
		authToken: authToken,
		startedAt: time.Now(),
		mux:       http.NewServeMux(),
		webFS:     sub,
	}

	s.mux.HandleFunc("GET /health", s.handleHealth)
	s.mux.HandleFunc("GET /v1/ping", s.requireAuth(s.handlePing))
	s.mux.HandleFunc("POST /v1/points/batch", s.requireAuth(s.handlePointsBatch))
	s.mux.HandleFunc("GET /v1/timeline/day", s.requireAuth(s.handleDayTimeline))
	s.mux.HandleFunc("GET /v1/timeline/calendar", s.requireAuth(s.handleCalendar))
	s.mux.HandleFunc("PATCH /v1/timeline/items/{id}", s.requireAuth(s.handleUpdateItem))
	s.mux.HandleFunc("DELETE /v1/timeline/items/{id}", s.requireAuth(s.handleDeleteItem))
	s.mux.HandleFunc("POST /v1/timeline/items/{id}/refresh-place", s.requireAuth(s.handleRefreshPlace))
	s.mux.HandleFunc("GET /v1/places", s.requireAuth(s.handleListPlaces))
	s.mux.HandleFunc("POST /v1/places", s.requireAuth(s.handleCreatePlace))
	s.mux.HandleFunc("PATCH /v1/places/{id}", s.requireAuth(s.handleUpdatePlace))
	s.mux.HandleFunc("DELETE /v1/places/{id}", s.requireAuth(s.handleDeletePlace))
	s.mux.HandleFunc("GET /v1/heatmap", s.requireAuth(s.handleHeatmap))
	s.mux.HandleFunc("POST /v1/import/google", s.requireAuth(s.handleImportGoogle))
	s.mux.HandleFunc("GET /v1/export/{format}", s.requireAuthQuery(s.handleExport))
	s.mux.HandleFunc("GET /v1/settings", s.requireAuth(s.handleGetSettings))
	s.mux.HandleFunc("PATCH /v1/settings", s.requireAuth(s.handlePatchSettings))
	s.mux.HandleFunc("GET /v1/admin/overview", s.requireAuth(s.handleAdminOverview))
	s.mux.HandleFunc("POST /v1/admin/vacuum", s.requireAuth(s.handleAdminVacuum))
	s.mux.HandleFunc("POST /v1/admin/recompute", s.requireAuth(s.handleAdminRecompute))
	s.mux.HandleFunc("/", s.handleStatic)
	return s
}

type statusRecorder struct {
	http.ResponseWriter
	status int
}

func (r *statusRecorder) WriteHeader(code int) {
	r.status = code
	r.ResponseWriter.WriteHeader(code)
}

func (s *Server) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	// Helpful CORS headers for local web development.
	w.Header().Set("X-Content-Type-Options", "nosniff")
	rec := &statusRecorder{ResponseWriter: w, status: http.StatusOK}
	s.mux.ServeHTTP(rec, r)
	if !strings.HasPrefix(r.URL.Path, "/assets/") {
		log.Printf("%s %s -> %d (%s)", r.Method, r.URL.Path, rec.status, r.RemoteAddr)
	}
}

func (s *Server) checkToken(r *http.Request, allowQuery bool) bool {
	token := ""
	header := r.Header.Get("Authorization")
	if strings.HasPrefix(header, "Bearer ") {
		token = strings.TrimPrefix(header, "Bearer ")
	} else if allowQuery {
		token = r.URL.Query().Get("token")
	}
	if token == "" {
		return false
	}
	return subtle.ConstantTimeCompare([]byte(token), []byte(s.authToken)) == 1
}

func (s *Server) requireAuth(next http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		if !s.checkToken(r, false) {
			writeJSON(w, r, http.StatusUnauthorized, ErrorResponse{Error: "unauthorized"})
			return
		}
		next(w, r)
	}
}

func (s *Server) requireAuthQuery(next http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		if !s.checkToken(r, true) {
			writeJSON(w, r, http.StatusUnauthorized, ErrorResponse{Error: "unauthorized"})
			return
		}
		next(w, r)
	}
}

func (s *Server) handleStatic(w http.ResponseWriter, r *http.Request) {
	reqPath := strings.TrimPrefix(path.Clean(r.URL.Path), "/")
	if reqPath == "" || reqPath == "." {
		reqPath = "index.html"
	}
	if data, err := fs.ReadFile(s.webFS, reqPath); err == nil {
		w.Header().Set("Content-Type", contentTypeFor(reqPath))
		if strings.HasPrefix(reqPath, "assets/") {
			w.Header().Set("Cache-Control", "public, max-age=31536000, immutable")
		}
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write(data)
		return
	}
	// SPA fallback.
	if data, err := fs.ReadFile(s.webFS, "index.html"); err == nil {
		w.Header().Set("Content-Type", "text/html; charset=utf-8")
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write(data)
		return
	}
	http.NotFound(w, r)
}

func contentTypeFor(name string) string {
	switch strings.ToLower(path.Ext(name)) {
	case ".html":
		return "text/html; charset=utf-8"
	case ".js", ".mjs":
		return "application/javascript; charset=utf-8"
	case ".css":
		return "text/css; charset=utf-8"
	case ".json":
		return "application/json; charset=utf-8"
	case ".svg":
		return "image/svg+xml"
	case ".png":
		return "image/png"
	case ".webp":
		return "image/webp"
	case ".woff2":
		return "font/woff2"
	case ".ico":
		return "image/x-icon"
	default:
		return "application/octet-stream"
	}
}

func (s *Server) handleHealth(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, r, http.StatusOK, map[string]string{
		"status":  "ok",
		"version": ServerVersion,
	})
}

func (s *Server) handlePing(w http.ResponseWriter, r *http.Request) {
	pts, visits, places, _ := s.store.PingStats()
	writeJSON(w, r, http.StatusOK, PingResponse{
		Status:      "ok",
		Version:     ServerVersion,
		TotalPoints: pts,
		TotalVisits: visits,
		TotalPlaces: places,
	})
}

func (s *Server) decodeBody(r *http.Request, maxBytes int64, dst any) error {
	var reader io.Reader = io.LimitReader(r.Body, maxBytes)
	if strings.EqualFold(strings.TrimSpace(r.Header.Get("Content-Encoding")), "gzip") {
		gz, err := gzip.NewReader(reader)
		if err != nil {
			return fmt.Errorf("invalid gzip body: %w", err)
		}
		defer gz.Close()
		reader = io.LimitReader(gz, maxBytes)
	}
	return json.NewDecoder(reader).Decode(dst)
}

func (s *Server) handlePointsBatch(w http.ResponseWriter, r *http.Request) {
	var req BatchPushRequest
	if err := s.decodeBody(r, maxBatchBodyBytes, &req); err != nil {
		writeJSON(w, r, http.StatusBadRequest, ErrorResponse{Error: "invalid request body: " + err.Error()})
		return
	}
	accepted, deduped, days, minMs, maxMs, err := s.store.InsertPointsBatch(req.DeviceID, req.DeviceName, req.BatteryPct, req.Points)
	if err != nil {
		writeJSON(w, r, http.StatusInternalServerError, ErrorResponse{Error: err.Error()})
		return
	}
	if accepted > 0 && minMs > 0 {
		newVisits, recErr := s.store.RecomputeRange(minMs, maxMs)
		if recErr != nil {
			log.Printf("recompute error: %v", recErr)
		} else if s.enricher != nil && len(newVisits) > 0 {
			s.enricher.Enqueue(newVisits...)
		}
	}
	total, _, _, _ := s.store.PingStats()
	writeJSON(w, r, http.StatusOK, BatchPushResponse{
		Accepted:     accepted,
		Deduped:      deduped,
		AffectedDays: days,
		TotalPoints:  total,
	})
}

func (s *Server) handleDayTimeline(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	tzOffset, ok := parseTzOffset(q.Get("tz_offset"))
	if !ok {
		writeJSON(w, r, http.StatusBadRequest, ErrorResponse{Error: "invalid tz_offset"})
		return
	}
	day, err := s.store.GetDayTimeline(q.Get("date"), tzOffset)
	if err != nil {
		writeJSON(w, r, http.StatusBadRequest, ErrorResponse{Error: err.Error()})
		return
	}
	writeJSON(w, r, http.StatusOK, day)
}

func (s *Server) handleCalendar(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	tzOffset, ok := parseTzOffset(q.Get("tz_offset"))
	if !ok {
		writeJSON(w, r, http.StatusBadRequest, ErrorResponse{Error: "invalid tz_offset"})
		return
	}
	cal, err := s.store.GetCalendarMonth(q.Get("month"), tzOffset)
	if err != nil {
		writeJSON(w, r, http.StatusBadRequest, ErrorResponse{Error: err.Error()})
		return
	}
	writeJSON(w, r, http.StatusOK, cal)
}

func (s *Server) handleUpdateItem(w http.ResponseWriter, r *http.Request) {
	id, err := strconv.ParseInt(r.PathValue("id"), 10, 64)
	if err != nil {
		writeJSON(w, r, http.StatusBadRequest, ErrorResponse{Error: "invalid item id"})
		return
	}
	var patch TimelineItemPatch
	if err := s.decodeBody(r, 1<<20, &patch); err != nil {
		writeJSON(w, r, http.StatusBadRequest, ErrorResponse{Error: "invalid JSON body"})
		return
	}
	updated, err := s.store.UpdateTimelineItem(id, patch)
	if err != nil {
		if errors.Is(err, sql.ErrNoRows) {
			writeJSON(w, r, http.StatusNotFound, ErrorResponse{Error: "item not found"})
			return
		}
		writeJSON(w, r, http.StatusBadRequest, ErrorResponse{Error: err.Error()})
		return
	}
	writeJSON(w, r, http.StatusOK, updated)
}

func (s *Server) handleDeleteItem(w http.ResponseWriter, r *http.Request) {
	id, err := strconv.ParseInt(r.PathValue("id"), 10, 64)
	if err != nil {
		writeJSON(w, r, http.StatusBadRequest, ErrorResponse{Error: "invalid item id"})
		return
	}
	if err := s.store.DeleteTimelineItem(id); err != nil {
		if errors.Is(err, sql.ErrNoRows) {
			writeJSON(w, r, http.StatusNotFound, ErrorResponse{Error: "item not found"})
			return
		}
		writeJSON(w, r, http.StatusInternalServerError, ErrorResponse{Error: err.Error()})
		return
	}
	writeJSON(w, r, http.StatusOK, map[string]string{"status": "deleted"})
}

func (s *Server) handleRefreshPlace(w http.ResponseWriter, r *http.Request) {
	id, err := strconv.ParseInt(r.PathValue("id"), 10, 64)
	if err != nil {
		writeJSON(w, r, http.StatusBadRequest, ErrorResponse{Error: "invalid item id"})
		return
	}
	ctx, cancel := context.WithTimeout(r.Context(), 25*time.Second)
	defer cancel()
	var body struct {
		Name string `json:"place_name"`
	}
	if err := s.decodeBody(r, 8192, &body); err != nil && !errors.Is(err, io.EOF) {
		writeJSON(w, r, http.StatusBadRequest, ErrorResponse{Error: "invalid lookup request"})
		return
	}
	if name := strings.TrimSpace(body.Name); name != "" && s.enricher != nil {
		it, err := s.store.GetTimelineItem(id)
		if err != nil || it.Kind != "visit" {
			writeJSON(w, r, http.StatusNotFound, ErrorResponse{Error: "visit not found"})
			return
		}
		it.Candidates, err = s.enricher.lookupByName(ctx, it, name)
		if err != nil {
			writeJSON(w, r, http.StatusBadGateway, ErrorResponse{Error: "place lookup failed"})
			return
		}
		writeJSON(w, r, http.StatusOK, it)
		return
	}
	if s.enricher != nil {
		if err := s.enricher.EnrichVisit(ctx, id, true); err != nil {
			writeJSON(w, r, http.StatusInternalServerError, ErrorResponse{Error: err.Error()})
			return
		}
	}
	it, err := s.store.GetTimelineItem(id)
	if err != nil {
		writeJSON(w, r, http.StatusNotFound, ErrorResponse{Error: "item not found"})
		return
	}
	writeJSON(w, r, http.StatusOK, it)
}

func (s *Server) handleListPlaces(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	customOnly := q.Get("custom") == "true" || q.Get("custom") == "1"
	limit := 200
	if raw := q.Get("limit"); raw != "" {
		if v, err := strconv.Atoi(raw); err == nil && v > 0 {
			limit = v
		}
	}
	places, err := s.store.ListPlaces(customOnly, q.Get("q"), limit)
	if err != nil {
		writeJSON(w, r, http.StatusInternalServerError, ErrorResponse{Error: err.Error()})
		return
	}
	writeJSON(w, r, http.StatusOK, map[string]any{"places": places})
}

func (s *Server) handleCreatePlace(w http.ResponseWriter, r *http.Request) {
	var p Place
	if err := s.decodeBody(r, 1<<20, &p); err != nil {
		writeJSON(w, r, http.StatusBadRequest, ErrorResponse{Error: "invalid JSON body"})
		return
	}
	saved, err := s.store.UpsertCustomPlace(p)
	if err != nil {
		writeJSON(w, r, http.StatusBadRequest, ErrorResponse{Error: err.Error()})
		return
	}
	writeJSON(w, r, http.StatusCreated, saved)
}

func (s *Server) handleUpdatePlace(w http.ResponseWriter, r *http.Request) {
	id, err := strconv.ParseInt(r.PathValue("id"), 10, 64)
	if err != nil {
		writeJSON(w, r, http.StatusBadRequest, ErrorResponse{Error: "invalid place id"})
		return
	}
	existing, err := s.store.GetPlace(id)
	if err != nil {
		writeJSON(w, r, http.StatusNotFound, ErrorResponse{Error: "place not found"})
		return
	}
	var patch struct {
		Name        *string  `json:"name"`
		Category    *string  `json:"category"`
		Address     *string  `json:"address"`
		RadiusM     *float64 `json:"radius_m"`
		CustomLabel *string  `json:"custom_label"`
		Lat         *float64 `json:"lat"`
		Lon         *float64 `json:"lon"`
	}
	if err := s.decodeBody(r, 1<<20, &patch); err != nil {
		writeJSON(w, r, http.StatusBadRequest, ErrorResponse{Error: "invalid JSON body"})
		return
	}
	if patch.Name != nil {
		existing.Name = *patch.Name
	}
	if patch.Category != nil {
		existing.Category = *patch.Category
	}
	if patch.Address != nil {
		existing.Address = *patch.Address
	}
	if patch.RadiusM != nil {
		existing.RadiusM = *patch.RadiusM
	}
	if patch.CustomLabel != nil {
		existing.CustomLabel = *patch.CustomLabel
	}
	if patch.Lat != nil {
		existing.Lat = *patch.Lat
	}
	if patch.Lon != nil {
		existing.Lon = *patch.Lon
	}
	saved, err := s.store.UpsertCustomPlace(*existing)
	if err != nil {
		writeJSON(w, r, http.StatusBadRequest, ErrorResponse{Error: err.Error()})
		return
	}
	writeJSON(w, r, http.StatusOK, saved)
}

func (s *Server) handleDeletePlace(w http.ResponseWriter, r *http.Request) {
	id, err := strconv.ParseInt(r.PathValue("id"), 10, 64)
	if err != nil {
		writeJSON(w, r, http.StatusBadRequest, ErrorResponse{Error: "invalid place id"})
		return
	}
	if err := s.store.DeletePlace(id); err != nil {
		if errors.Is(err, sql.ErrNoRows) {
			writeJSON(w, r, http.StatusNotFound, ErrorResponse{Error: "place not found"})
			return
		}
		writeJSON(w, r, http.StatusInternalServerError, ErrorResponse{Error: err.Error()})
		return
	}
	writeJSON(w, r, http.StatusOK, map[string]string{"status": "deleted"})
}

func (s *Server) handleHeatmap(w http.ResponseWriter, r *http.Request) {
	q := r.URL.Query()
	var fromMs, toMs int64
	if raw := q.Get("from"); raw != "" {
		fromMs = parseDateOrMs(raw, false)
	}
	if raw := q.Get("to"); raw != "" {
		toMs = parseDateOrMs(raw, true)
	}
	zoom := 12.0
	if raw := q.Get("zoom"); raw != "" {
		if v, err := strconv.ParseFloat(raw, 64); err == nil {
			zoom = v
		}
	}
	var hasBbox bool
	var bbox [4]float64
	if raw := q.Get("bbox"); raw != "" {
		parts := strings.Split(raw, ",")
		if len(parts) == 4 {
			ok := true
			for i := 0; i < 4; i++ {
				v, err := strconv.ParseFloat(strings.TrimSpace(parts[i]), 64)
				if err != nil {
					ok = false
					break
				}
				bbox[i] = v
			}
			hasBbox = ok
		}
	}
	hm, err := s.store.QueryHeatmap(fromMs, toMs, hasBbox, bbox, zoom)
	if err != nil {
		writeJSON(w, r, http.StatusInternalServerError, ErrorResponse{Error: err.Error()})
		return
	}
	writeJSON(w, r, http.StatusOK, hm)
}

func (s *Server) handleImportGoogle(w http.ResponseWriter, r *http.Request) {
	var reader io.Reader = r.Body
	ct := r.Header.Get("Content-Type")
	if strings.HasPrefix(ct, "multipart/form-data") {
		if err := r.ParseMultipartForm(64 << 20); err != nil {
			writeJSON(w, r, http.StatusBadRequest, ErrorResponse{Error: "invalid multipart upload: " + err.Error()})
			return
		}
		file, _, err := r.FormFile("file")
		if err != nil {
			writeJSON(w, r, http.StatusBadRequest, ErrorResponse{Error: "missing file field"})
			return
		}
		defer file.Close()
		reader = file
	}
	resp, err := s.store.ImportGoogleTimeline(reader)
	if err != nil {
		writeJSON(w, r, http.StatusBadRequest, ErrorResponse{Error: err.Error()})
		return
	}
	if s.enricher != nil {
		go s.enricher.sweepPending()
	}
	writeJSON(w, r, http.StatusOK, resp)
}

func (s *Server) handleExport(w http.ResponseWriter, r *http.Request) {
	format := strings.ToLower(strings.TrimSpace(r.PathValue("format")))
	q := r.URL.Query()
	var fromMs int64 = 0
	var toMs int64 = time.Now().Add(24 * time.Hour).UnixMilli()
	if raw := q.Get("from"); raw != "" {
		fromMs = parseDateOrMs(raw, false)
	}
	if raw := q.Get("to"); raw != "" {
		toMs = parseDateOrMs(raw, true)
	}
	pts, err := s.store.ExportPointsRange(fromMs, toMs)
	if err != nil {
		writeJSON(w, r, http.StatusInternalServerError, ErrorResponse{Error: err.Error()})
		return
	}
	dateTag := time.Now().UTC().Format("2006-01-02")
	switch format {
	case "gpx":
		data, err := BuildGPX(pts)
		if err != nil {
			writeJSON(w, r, http.StatusInternalServerError, ErrorResponse{Error: err.Error()})
			return
		}
		w.Header().Set("Content-Type", "application/gpx+xml; charset=utf-8")
		w.Header().Set("Content-Disposition", fmt.Sprintf(`attachment; filename="kuda-%s.gpx"`, dateTag))
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write(data)
	case "geojson":
		data, err := BuildGeoJSON(pts)
		if err != nil {
			writeJSON(w, r, http.StatusInternalServerError, ErrorResponse{Error: err.Error()})
			return
		}
		w.Header().Set("Content-Type", "application/geo+json; charset=utf-8")
		w.Header().Set("Content-Disposition", fmt.Sprintf(`attachment; filename="kuda-%s.geojson"`, dateTag))
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write(data)
	default:
		writeJSON(w, r, http.StatusBadRequest, ErrorResponse{Error: "supported export formats: gpx, geojson"})
	}
}

func (s *Server) handleGetSettings(w http.ResponseWriter, r *http.Request) {
	st, err := s.store.GetSettings()
	if err != nil {
		writeJSON(w, r, http.StatusInternalServerError, ErrorResponse{Error: err.Error()})
		return
	}
	// Never echo raw secret key back in full if set; mask it.
	if st.GooglePlacesAPIKey != "" {
		st.GooglePlacesAPIKey = ""
		st.GooglePlacesKeySet = true
	}
	writeJSON(w, r, http.StatusOK, st)
}

func (s *Server) handlePatchSettings(w http.ResponseWriter, r *http.Request) {
	var p SettingsPatch
	if err := s.decodeBody(r, 1<<20, &p); err != nil {
		writeJSON(w, r, http.StatusBadRequest, ErrorResponse{Error: "invalid JSON body"})
		return
	}
	st, err := s.store.PatchSettings(p)
	if err != nil {
		writeJSON(w, r, http.StatusInternalServerError, ErrorResponse{Error: err.Error()})
		return
	}
	if st.GooglePlacesAPIKey != "" {
		st.GooglePlacesAPIKey = ""
		st.GooglePlacesKeySet = true
	}
	writeJSON(w, r, http.StatusOK, st)
}

func (s *Server) handleAdminOverview(w http.ResponseWriter, r *http.Request) {
	ov, err := s.store.AdminOverview(int64(time.Since(s.startedAt).Seconds()))
	if err != nil {
		writeJSON(w, r, http.StatusInternalServerError, ErrorResponse{Error: err.Error()})
		return
	}
	writeJSON(w, r, http.StatusOK, ov)
}

func (s *Server) handleAdminVacuum(w http.ResponseWriter, r *http.Request) {
	before, after, err := s.store.Vacuum()
	if err != nil {
		writeJSON(w, r, http.StatusInternalServerError, ErrorResponse{Error: err.Error()})
		return
	}
	writeJSON(w, r, http.StatusOK, map[string]int64{
		"before_bytes": before,
		"after_bytes":  after,
	})
}

func (s *Server) handleAdminRecompute(w http.ResponseWriter, r *http.Request) {
	var minMs, maxMs int64
	_ = s.store.db.QueryRow(`SELECT COALESCE(MIN(recorded_at_ms), 0), COALESCE(MAX(recorded_at_ms), 0) FROM raw_points`).Scan(&minMs, &maxMs)
	if minMs == 0 || maxMs == 0 {
		writeJSON(w, r, http.StatusOK, map[string]any{"visits_queued": 0})
		return
	}
	newVisits, err := s.store.RecomputeRange(minMs, maxMs)
	if err != nil {
		writeJSON(w, r, http.StatusInternalServerError, ErrorResponse{Error: err.Error()})
		return
	}
	if s.enricher != nil && len(newVisits) > 0 {
		s.enricher.Enqueue(newVisits...)
	}
	writeJSON(w, r, http.StatusOK, map[string]any{"visits_queued": len(newVisits)})
}

func parseTzOffset(raw string) (int, bool) {
	if strings.TrimSpace(raw) == "" {
		return 0, true
	}
	v, err := strconv.Atoi(strings.TrimSpace(raw))
	if err != nil || v < -840 || v > 840 {
		return 0, false
	}
	return v, true
}

func parseDateOrMs(raw string, endOfDay bool) int64 {
	raw = strings.TrimSpace(raw)
	if n, err := strconv.ParseInt(raw, 10, 64); err == nil {
		return n
	}
	if t, err := time.Parse("2006-01-02", raw); err == nil {
		if endOfDay {
			return t.Add(24*time.Hour - time.Millisecond).UnixMilli()
		}
		return t.UnixMilli()
	}
	return 0
}

func writeJSON(w http.ResponseWriter, r *http.Request, status int, payload any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.Header().Add("Vary", "Accept-Encoding")
	if r != nil && strings.Contains(r.Header.Get("Accept-Encoding"), "gzip") {
		w.Header().Set("Content-Encoding", "gzip")
		w.WriteHeader(status)
		gz := gzip.NewWriter(w)
		_ = json.NewEncoder(gz).Encode(payload)
		_ = gz.Close()
		return
	}
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(payload)
}
