// Command ldrelay is the Tokyo relay for the LingDaily apps.
//
// Requests carrying a key the operator issued (prefix "ld-") are authenticated against
// Supabase, limited (quota, expiry, requests per minute), forwarded to Google Gemini or
// OpenAI with the operator's real key, and recorded with their content. Any other key is
// the learner's own provider key and is passed through untouched and unrecorded.
//
// Routes (behind nginx at lingdailyapi-jp.yasobi.xyz):
//
//	/openai/...   OpenAI (HTTP and Realtime WebSocket), "/openai" stripped
//	everything    Google Gemini (HTTP and Live WebSocket under /ws/)
package main

import (
	"context"
	"errors"
	"log"
	"net/http"
	"os"
	"os/signal"
	"syscall"
	"time"
)

type config struct {
	listen          string
	geminiKey       string
	openAIKey       string
	geminiUpstream  string
	openAIUpstream  string
	supabaseURL     string
	supabaseService string
}

func env(name, fallback string) string {
	if value := os.Getenv(name); value != "" {
		return value
	}
	return fallback
}

func loadConfig() config {
	return config{
		listen:          env("RELAY_LISTEN", "127.0.0.1:8090"),
		geminiKey:       os.Getenv("GEMINI_API_KEY"),
		openAIKey:       os.Getenv("OPENAI_API_KEY"),
		geminiUpstream:  env("GEMINI_UPSTREAM", "https://generativelanguage.googleapis.com"),
		openAIUpstream:  env("OPENAI_UPSTREAM", "https://api.openai.com"),
		supabaseURL:     os.Getenv("SUPABASE_URL"),
		supabaseService: os.Getenv("SUPABASE_SERVICE_ROLE_KEY"),
	}
}

func main() {
	cfg := loadConfig()
	if cfg.supabaseURL == "" || cfg.supabaseService == "" {
		log.Print("SUPABASE_URL / SUPABASE_SERVICE_ROLE_KEY missing: issued keys will be refused, own keys still pass through")
	}
	store := newStore(cfg.supabaseURL, cfg.supabaseService)
	keys := newKeyStore(store)
	recorder := newRecorder(store)
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	go keys.run(ctx)
	go recorder.run(ctx)

	server := &http.Server{
		Addr:              cfg.listen,
		Handler:           newRelay(cfg, keys, recorder),
		ReadHeaderTimeout: 15 * time.Second,
	}
	go func() {
		<-ctx.Done()
		shutdown, cancel := context.WithTimeout(context.Background(), 10*time.Second)
		defer cancel()
		_ = server.Shutdown(shutdown)
	}()
	log.Printf("ldrelay listening on %s", cfg.listen)
	if err := server.ListenAndServe(); err != nil && !errors.Is(err, http.ErrServerClosed) {
		log.Fatal(err)
	}
	keys.flush(context.Background())
	recorder.flush(context.Background())
}
