package main

import (
	"os"
	"strings"
)

type EnvConfig struct {
	Port               string
	DBPath             string
	AuthToken          string
	GooglePlacesAPIKey string
	OSRMURL            string
}

func LoadEnvConfig() EnvConfig {
	return EnvConfig{
		Port:               envOrDefault("KUDA_PORT", "8080"),
		DBPath:             envOrDefault("KUDA_DB_PATH", "/data/kuda.db"),
		AuthToken:          strings.TrimSpace(os.Getenv("KUDA_AUTH_TOKEN")),
		GooglePlacesAPIKey: strings.TrimSpace(os.Getenv("KUDA_GOOGLE_PLACES_KEY")),
		OSRMURL:            strings.TrimRight(strings.TrimSpace(os.Getenv("KUDA_OSRM_URL")), "/"),
	}
}

func envOrDefault(key, fallback string) string {
	if v := strings.TrimSpace(os.Getenv(key)); v != "" {
		return v
	}
	return fallback
}
