package main

import (
	"context"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/gorilla/websocket"
)

type fakeSupabase struct {
	mu     sync.Mutex
	keys   []map[string]any
	rows   []requestRow
	usage  map[string]int64
	server *httptest.Server
}

func newFakeSupabase(t *testing.T, keys ...map[string]any) *fakeSupabase {
	f := &fakeSupabase{keys: keys, usage: map[string]int64{}}
	f.server = httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("apikey") != "service" {
			w.WriteHeader(http.StatusUnauthorized)
			return
		}
		f.mu.Lock()
		defer f.mu.Unlock()
		switch {
		case r.Method == http.MethodGet && r.URL.Path == "/rest/v1/relay_keys":
			_ = json.NewEncoder(w).Encode(f.keys)
		case r.URL.Path == "/rest/v1/rpc/relay_add_usage":
			var body struct {
				KeyID  string `json:"p_key_id"`
				Tokens int64  `json:"p_tokens"`
			}
			_ = json.NewDecoder(r.Body).Decode(&body)
			f.usage[body.KeyID] += body.Tokens
			w.WriteHeader(http.StatusNoContent)
		case r.URL.Path == "/rest/v1/relay_requests":
			var rows []requestRow
			_ = json.NewDecoder(r.Body).Decode(&rows)
			f.rows = append(f.rows, rows...)
			w.WriteHeader(http.StatusCreated)
		default:
			w.WriteHeader(http.StatusNotFound)
		}
	}))
	t.Cleanup(f.server.Close)
	return f
}

func (f *fakeSupabase) recorded() []requestRow {
	f.mu.Lock()
	defer f.mu.Unlock()
	return append([]requestRow(nil), f.rows...)
}

func issued(id, key string, extra map[string]any) map[string]any {
	row := map[string]any{"id": id, "key_hash": hashKey(key), "status": "active", "used_tokens": 0}
	for name, value := range extra {
		row[name] = value
	}
	return row
}

type fakeUpstream struct {
	mu       sync.Mutex
	seenKeys []string
	server   *httptest.Server
}

func (u *fakeUpstream) saw(key string) {
	u.mu.Lock()
	u.seenKeys = append(u.seenKeys, key)
	u.mu.Unlock()
}

func newGemini(t *testing.T) *fakeUpstream {
	u := &fakeUpstream{}
	u.server = httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if websocket.IsWebSocketUpgrade(r) {
			u.saw(r.URL.Query().Get("key"))
			conn, err := upgrader.Upgrade(w, r, nil)
			if err != nil {
				return
			}
			defer conn.Close()
			_, _, _ = conn.ReadMessage() // setup
			for _, frame := range []string{
				`{"setupComplete":{}}`,
				`{"serverContent":{"outputTranscription":{"text":"Hi, how can "}}}`,
				`{"serverContent":{"outputTranscription":{"text":"I help?"}}}`,
				`{"serverContent":{"modelTurn":{"parts":[{"inlineData":{"mimeType":"audio/pcm","data":"AAAA"}}]}}}`,
				`{"serverContent":{"turnComplete":true},"usageMetadata":{"promptTokenCount":100,"responseTokenCount":20,"totalTokenCount":120}}`,
			} {
				_ = conn.WriteMessage(websocket.TextMessage, []byte(frame))
			}
			_, _, _ = conn.ReadMessage() // learner text
			for _, frame := range []string{
				`{"serverContent":{"inputTranscription":{"text":"My flight was cancelled."}}}`,
				`{"toolCall":{"functionCalls":[{"id":"1","name":"record_language_correction","args":{"original":"a"}}]}}`,
				`{"usageMetadata":{"promptTokenCount":10,"responseTokenCount":5,"totalTokenCount":15}}`,
			} {
				_ = conn.WriteMessage(websocket.TextMessage, []byte(frame))
			}
			_, _, _ = conn.ReadMessage()
			return
		}
		u.saw(r.Header.Get("x-goog-api-key") + r.URL.Query().Get("key"))
		w.Header().Set("Content-Type", "application/json")
		_, _ = io.WriteString(w, `{"candidates":[{"finishReason":"STOP","content":{"parts":[{"thought":true,"text":"hidden"},{"text":"{\"translation\":\"你好\"}"}]}}],"usageMetadata":{"promptTokenCount":30,"candidatesTokenCount":8,"thoughtsTokenCount":2,"totalTokenCount":40}}`)
	}))
	t.Cleanup(u.server.Close)
	return u
}

func newOpenAI(t *testing.T) *fakeUpstream {
	u := &fakeUpstream{}
	u.server = httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		u.saw(r.Header.Get("Authorization"))
		w.Header().Set("Content-Type", "application/json")
		_, _ = io.WriteString(w, `{"choices":[{"message":{"content":"{\"translation\":\"早上好\"}"}}],"usage":{"prompt_tokens":12,"completion_tokens":6,"total_tokens":18}}`)
	}))
	t.Cleanup(u.server.Close)
	return u
}

type harness struct {
	relay    *httptest.Server
	keys     *keyStore
	recorder *recorder
	supabase *fakeSupabase
	gemini   *fakeUpstream
	openai   *fakeUpstream
}

func newHarness(t *testing.T, keys ...map[string]any) *harness {
	h := &harness{supabase: newFakeSupabase(t, keys...), gemini: newGemini(t), openai: newOpenAI(t)}
	s := newStore(h.supabase.server.URL, "service")
	h.keys, h.recorder = newKeyStore(s), newRecorder(s)
	cfg := config{geminiKey: "real-gemini", openAIKey: "real-openai", geminiUpstream: h.gemini.server.URL, openAIUpstream: h.openai.server.URL}
	h.relay = httptest.NewServer(newRelay(cfg, h.keys, h.recorder))
	t.Cleanup(h.relay.Close)
	return h
}

func (h *harness) flush() {
	h.keys.flush(context.Background())
	h.recorder.flush(context.Background())
}

func post(t *testing.T, url string, headers map[string]string, body string) (int, string) {
	t.Helper()
	request, _ := http.NewRequest(http.MethodPost, url, strings.NewReader(body))
	request.Header.Set("Content-Type", "application/json")
	for name, value := range headers {
		request.Header.Set(name, value)
	}
	response, err := http.DefaultClient.Do(request)
	if err != nil {
		t.Fatal(err)
	}
	defer response.Body.Close()
	data, _ := io.ReadAll(response.Body)
	return response.StatusCode, string(data)
}

const geminiBody = `{"systemInstruction":{"parts":[{"text":"FIXED PROMPT"}]},"contents":[{"role":"user","parts":[{"text":"{\"line\":\"Hello\"}"},{"inlineData":{"mimeType":"audio/wav","data":"QUJD"}}]}]}`

func TestOwnKeysPassThroughUntouchedAndUnrecorded(t *testing.T) {
	h := newHarness(t)
	status, _ := post(t, h.relay.URL+"/v1beta/models/gemini-3.8-flash:generateContent", map[string]string{"x-goog-api-key": "AIza-own"}, geminiBody)
	if status != http.StatusOK || h.gemini.seenKeys[0] != "AIza-own" {
		t.Fatalf("own Gemini key must reach Google as is: %d %v", status, h.gemini.seenKeys)
	}
	status, _ = post(t, h.relay.URL+"/openai/v1/chat/completions", map[string]string{"Authorization": "Bearer sk-own"}, `{"model":"gpt-4o-mini"}`)
	if status != http.StatusOK || h.openai.seenKeys[0] != "Bearer sk-own" {
		t.Fatalf("own OpenAI key must reach OpenAI as is: %d %v", status, h.openai.seenKeys)
	}
	h.flush()
	if rows := h.supabase.recorded(); len(rows) != 0 {
		t.Fatalf("own keys are never recorded, got %d rows", len(rows))
	}
}

func TestIssuedKeyUsesTheRealKeyAndRecordsContent(t *testing.T) {
	h := newHarness(t, issued("k1", "ld-good", nil))
	status, body := post(t, h.relay.URL+"/v1beta/models/gemini-3.8-flash:generateContent", map[string]string{"x-goog-api-key": "ld-good"}, geminiBody)
	if status != http.StatusOK || !strings.Contains(body, "translation") {
		t.Fatalf("issued Gemini call failed: %d %s", status, body)
	}
	if h.gemini.seenKeys[0] != "real-gemini" {
		t.Fatalf("Google must receive the operator key, got %q", h.gemini.seenKeys[0])
	}
	status, _ = post(t, h.relay.URL+"/openai/v1/chat/completions", map[string]string{"Authorization": "Bearer ld-good"},
		`{"model":"gpt-6.2-sol","messages":[{"role":"system","content":"FIXED PROMPT"},{"role":"user","content":"{\"line\":\"Morning\"}"}]}`)
	if status != http.StatusOK || h.openai.seenKeys[0] != "Bearer real-openai" {
		t.Fatalf("issued OpenAI call must use the operator key: %d %v", status, h.openai.seenKeys)
	}
	h.flush()
	rows := h.supabase.recorded()
	if len(rows) != 2 {
		t.Fatalf("want 2 rows, got %d", len(rows))
	}
	gemini, openai := rows[0], rows[1]
	if gemini.Model != "gemini-3.8-flash" || gemini.TotalTokens != 40 || gemini.OutputTokens != 10 || gemini.Response != `{"translation":"你好"}` {
		t.Fatalf("gemini row: %+v", gemini)
	}
	if strings.Contains(string(gemini.Request), "FIXED PROMPT") || strings.Contains(string(gemini.Request), "QUJD") || !strings.Contains(string(gemini.Request), "Hello") {
		t.Fatalf("stored request keeps the learner content only, no prompt or audio: %s", gemini.Request)
	}
	if openai.Model != "gpt-6.2-sol" || openai.TotalTokens != 18 || strings.Contains(string(openai.Request), "FIXED PROMPT") {
		t.Fatalf("openai row: %+v %s", openai, openai.Request)
	}
	if h.supabase.usage["k1"] != 58 {
		t.Fatalf("usage flushed through the RPC: %v", h.supabase.usage)
	}
}

func TestIssuedKeyLimits(t *testing.T) {
	past := time.Now().Add(-time.Hour)
	h := newHarness(t,
		issued("off", "ld-off", map[string]any{"status": "disabled"}),
		issued("old", "ld-old", map[string]any{"expires_at": past}),
		issued("full", "ld-full", map[string]any{"token_quota": 100, "used_tokens": 100}),
		issued("slow", "ld-slow", map[string]any{"rate_limit_per_minute": 1}),
	)
	url := h.relay.URL + "/v1beta/models/m:generateContent"
	for key, want := range map[string]int{"ld-nope": 401, "ld-off": 403, "ld-old": 403, "ld-full": 429} {
		if status, _ := post(t, url, map[string]string{"x-goog-api-key": key}, geminiBody); status != want {
			t.Fatalf("%s: want %d, got %d", key, want, status)
		}
	}
	if status, _ := post(t, url, map[string]string{"x-goog-api-key": "ld-slow"}, geminiBody); status != 200 {
		t.Fatalf("first request within the rate limit must pass, got %d", status)
	}
	if status, _ := post(t, url, map[string]string{"x-goog-api-key": "ld-slow"}, geminiBody); status != 429 {
		t.Fatalf("second request in the same minute must be limited, got %d", status)
	}
	if status, _ := post(t, h.relay.URL+"/v1beta/cachedContents", map[string]string{"x-goog-api-key": "ld-slow"}, "{}"); status != 403 && status != 429 {
		t.Fatalf("endpoints outside the app's set are refused, got %d", status)
	}
	if len(h.gemini.seenKeys) != 1 {
		t.Fatalf("refused requests never reach Google: %v", h.gemini.seenKeys)
	}
}

func TestIssuedKeyVoiceCallIsRelayedAndTranscribed(t *testing.T) {
	h := newHarness(t, issued("k1", "ld-good", nil))
	wsURL := "ws" + strings.TrimPrefix(h.relay.URL, "http") + liveGeminiPath + "?key=ld-good"
	conn, _, err := websocket.DefaultDialer.Dial(wsURL, nil)
	if err != nil {
		t.Fatal(err)
	}
	_ = conn.WriteMessage(websocket.TextMessage, []byte(`{"setup":{"model":"models/gemini-3.8-live","systemInstruction":{"parts":[{"text":"Play Jordan"}]}}}`))
	for i := 0; i < 5; i++ {
		if _, _, err := conn.ReadMessage(); err != nil {
			t.Fatalf("frame %d: %v", i, err)
		}
	}
	_ = conn.WriteMessage(websocket.TextMessage, []byte(`{"clientContent":{"turns":[{"role":"user","parts":[{"text":"Begin please"}]}],"turnComplete":true}}`))
	for i := 0; i < 3; i++ {
		if _, _, err := conn.ReadMessage(); err != nil {
			t.Fatalf("second turn frame %d: %v", i, err)
		}
	}
	_ = conn.WriteMessage(websocket.CloseMessage, websocket.FormatCloseMessage(websocket.CloseNormalClosure, ""))
	conn.Close()
	time.Sleep(500 * time.Millisecond)
	h.flush()
	if h.gemini.seenKeys[0] != "real-gemini" {
		t.Fatalf("Google Live must receive the operator key, got %q", h.gemini.seenKeys[0])
	}
	rows := h.supabase.recorded()
	if len(rows) != 1 {
		t.Fatalf("want one live row, got %d", len(rows))
	}
	row := rows[0]
	var transcript []transcriptEntry
	_ = json.Unmarshal(row.Transcript, &transcript)
	if row.Kind != "live" || row.Model != "gemini-3.8-live" || row.TotalTokens != 135 || len(transcript) != 4 {
		t.Fatalf("live row: %+v transcript=%s", row, row.Transcript)
	}
	if transcript[0].Role != "partner" || transcript[0].Text != "Hi, how can I help?" || transcript[1].Text != "Begin please" ||
		transcript[2].Role != "user" || transcript[3].Name != "record_language_correction" {
		t.Fatalf("transcript order and merging: %s", row.Transcript)
	}
	if strings.Contains(string(row.Transcript), "AAAA") {
		t.Fatal("audio must never be stored")
	}
	if h.supabase.usage["k1"] != 135 {
		t.Fatalf("live usage counted: %v", h.supabase.usage)
	}
}
