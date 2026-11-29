package main

import (
	"bytes"
	"encoding/json"
	"io"
	"log"
	"mime"
	"mime/multipart"
	"net/http"
	"net/http/httputil"
	"net/url"
	"regexp"
	"strings"
	"time"
	"unicode/utf8"
)

const (
	providerGemini = "gemini"
	providerOpenAI = "openai"
	liveGeminiPath = "/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
)

var geminiGeneratePath = regexp.MustCompile(`^/v1beta/models/([^/:]+):generateContent$`)

type relay struct {
	cfg         config
	keys        *keyStore
	recorder    *recorder
	upstream    map[string]*url.URL
	passThrough map[string]*httputil.ReverseProxy
	client      *http.Client
	dialer      *upstreamDialer
}

func newRelay(cfg config, keys *keyStore, rec *recorder) *relay {
	dialer := newUpstreamDialer()
	transport := upstreamTransport(dialer)
	r := &relay{cfg: cfg, keys: keys, recorder: rec, upstream: map[string]*url.URL{}, passThrough: map[string]*httputil.ReverseProxy{},
		client: &http.Client{Timeout: 3 * time.Minute, Transport: transport}, dialer: dialer}
	quiet := log.New(io.Discard, "", 0)
	for provider, raw := range map[string]string{providerGemini: cfg.geminiUpstream, providerOpenAI: cfg.openAIUpstream} {
		target, err := url.Parse(raw)
		if err != nil {
			log.Fatalf("bad %s upstream: %v", provider, err)
		}
		r.upstream[provider] = target
		r.passThrough[provider] = &httputil.ReverseProxy{
			Rewrite: func(out *httputil.ProxyRequest) {
				out.Out.URL.Path, out.Out.URL.RawPath = upstreamPath(out.In.URL.Path), ""
				out.SetURL(target)
				out.Out.Host = target.Host
			},
			Transport:     transport,
			FlushInterval: -1,
			ErrorLog:      quiet,
		}
	}
	return r
}

// route picks the provider: OpenAI lives under /openai, everything else is Gemini.
func route(path string) string {
	if path == "/openai" || strings.HasPrefix(path, "/openai/") {
		return providerOpenAI
	}
	return providerGemini
}

func upstreamPath(path string) string {
	if route(path) == providerOpenAI {
		return strings.TrimPrefix(path, "/openai")
	}
	return path
}

func requestKey(provider string, r *http.Request) string {
	if provider == providerOpenAI {
		return strings.TrimSpace(strings.TrimPrefix(r.Header.Get("Authorization"), "Bearer "))
	}
	if key := r.Header.Get("x-goog-api-key"); key != "" {
		return strings.TrimSpace(key)
	}
	return strings.TrimSpace(r.URL.Query().Get("key"))
}

func isWebSocket(r *http.Request) bool {
	return strings.EqualFold(r.Header.Get("Upgrade"), "websocket")
}

// classify names what an issued key may call; anything else is refused.
func classify(provider string, r *http.Request) (kind, model string) {
	path := upstreamPath(r.URL.Path)
	if provider == providerGemini {
		switch {
		case isWebSocket(r) && path == liveGeminiPath:
			return "live", ""
		case r.Method == http.MethodPost && geminiGeneratePath.MatchString(path):
			return "text", geminiGeneratePath.FindStringSubmatch(path)[1]
		case r.Method == http.MethodGet && path == "/v1beta/models":
			return "models", ""
		}
		return "", ""
	}
	switch {
	case isWebSocket(r) && path == "/v1/realtime":
		return "live", r.URL.Query().Get("model")
	case r.Method == http.MethodPost && path == "/v1/chat/completions":
		return "text", ""
	case r.Method == http.MethodPost && path == "/v1/audio/speech":
		return "speech", ""
	case r.Method == http.MethodPost && path == "/v1/audio/transcriptions":
		return "transcribe", ""
	case r.Method == http.MethodGet && path == "/v1/models":
		return "models", ""
	}
	return "", ""
}

func (r *relay) ServeHTTP(w http.ResponseWriter, req *http.Request) {
	if req.URL.Path == "/relay/health" {
		writeJSON(w, http.StatusOK, map[string]any{"ok": true})
		return
	}
	provider := route(req.URL.Path)
	key := requestKey(provider, req)
	if !isIssuedKey(key) {
		r.passThrough[provider].ServeHTTP(w, req)
		return
	}
	row, err := r.keys.authorize(req.Context(), key)
	if err != nil {
		keyErr, _ := err.(*keyError)
		writeProviderError(w, provider, keyErr.status, keyErr.message)
		return
	}
	kind, model := classify(provider, req)
	if kind == "" {
		writeProviderError(w, provider, http.StatusForbidden, "这个 Key 不能调用该接口。")
		return
	}
	realKey := r.cfg.geminiKey
	if provider == providerOpenAI {
		realKey = r.cfg.openAIKey
	}
	if realKey == "" {
		writeProviderError(w, provider, http.StatusServiceUnavailable, "中转暂未开通这个服务商。")
		return
	}
	if kind == "live" {
		r.serveLive(w, req, provider, model, realKey, row)
		return
	}
	r.serveHTTP(w, req, provider, kind, model, realKey, row)
}

func (r *relay) serveHTTP(w http.ResponseWriter, req *http.Request, provider, kind, model, realKey string, row keyRow) {
	started := time.Now()
	limit := int64(8 << 20)
	if kind == "transcribe" {
		limit = 26 << 20
	}
	body, err := io.ReadAll(http.MaxBytesReader(w, req.Body, limit))
	if err != nil {
		writeProviderError(w, provider, http.StatusRequestEntityTooLarge, "请求内容太大。")
		return
	}
	var payload map[string]any
	if kind == "text" || kind == "speech" {
		_ = json.Unmarshal(body, &payload)
		if provider == providerOpenAI {
			model, _ = payload["model"].(string)
			if stream, _ := payload["stream"].(bool); stream {
				writeProviderError(w, provider, http.StatusBadRequest, "中转暂不支持流式输出。")
				return
			}
		}
	}
	if kind == "transcribe" {
		model = multipartField(req.Header.Get("Content-Type"), body, "model")
	}

	target := *r.upstream[provider]
	target.Path = strings.TrimRight(target.Path, "/") + upstreamPath(req.URL.Path)
	query := req.URL.Query()
	query.Del("key")
	target.RawQuery = query.Encode()
	out, err := http.NewRequestWithContext(req.Context(), req.Method, target.String(), bytes.NewReader(body))
	if err != nil {
		writeProviderError(w, provider, http.StatusBadGateway, "中转请求失败。")
		return
	}
	for _, header := range []string{"Content-Type", "Accept"} {
		if value := req.Header.Get(header); value != "" {
			out.Header.Set(header, value)
		}
	}
	if provider == providerGemini {
		out.Header.Set("x-goog-api-key", realKey)
	} else {
		out.Header.Set("Authorization", "Bearer "+realKey)
	}

	record := requestRow{KeyID: row.ID, Provider: provider, Kind: kind, Model: truncate(model, 120)}
	response, err := r.client.Do(out)
	if err != nil {
		record.Status, record.Error, record.DurationMS = http.StatusBadGateway, "upstream unreachable", time.Since(started).Milliseconds()
		r.finish(record)
		writeProviderError(w, provider, http.StatusBadGateway, "暂时连不上模型服务，请稍后重试。")
		return
	}
	defer response.Body.Close()
	answer, err := io.ReadAll(io.LimitReader(response.Body, 64<<20))
	if err != nil {
		record.Status, record.Error = http.StatusBadGateway, "upstream read failed"
	}
	record.Status, record.DurationMS = response.StatusCode, time.Since(started).Milliseconds()

	var reply map[string]any
	if strings.Contains(response.Header.Get("Content-Type"), "json") {
		_ = json.Unmarshal(answer, &reply)
	}
	var used tokens
	switch {
	case kind == "text" && provider == providerGemini:
		record.Request = geminiTextRequest(payload)
		record.Response, used = geminiTextResponse(reply)
	case kind == "text":
		record.Request = openAIChatRequest(payload)
		record.Response, used = openAIChatResponse(reply)
	case kind == "speech":
		input, _ := payload["input"].(string)
		record.Request = marshalStored(map[string]any{"model": payload["model"], "voice": payload["voice"], "input": input})
		count := int64(utf8.RuneCountInString(input))
		used = tokens{input: count, total: count}
	case kind == "transcribe":
		record.Request = marshalStored(map[string]any{"model": model})
		record.Response, _ = reply["text"].(string)
		if usageObject, ok := reply["usage"].(map[string]any); ok {
			used = openAIUsage(usageObject)
		}
		if used.total == 0 {
			count := int64(utf8.RuneCountInString(record.Response))
			used = tokens{output: count, total: count}
		}
	}
	if response.StatusCode/100 != 2 {
		record.Error = truncate(providerMessage(reply), 500)
		used = tokens{}
	}
	record.Response = truncate(record.Response, 200_000)
	record.InputTokens, record.OutputTokens, record.TotalTokens = used.input, used.output, used.total
	r.finish(record)

	for _, header := range []string{"Content-Type", "Content-Disposition", "Cache-Control"} {
		if value := response.Header.Get(header); value != "" {
			w.Header().Set(header, value)
		}
	}
	w.WriteHeader(response.StatusCode)
	_, _ = w.Write(answer)
}

func (r *relay) finish(record requestRow) {
	r.keys.record(record.KeyID, record.TotalTokens, 1)
	r.recorder.add(record)
}

func multipartField(contentType string, body []byte, name string) string {
	_, params, err := mime.ParseMediaType(contentType)
	if err != nil || params["boundary"] == "" {
		return ""
	}
	reader := multipart.NewReader(bytes.NewReader(body), params["boundary"])
	for {
		part, err := reader.NextPart()
		if err != nil {
			return ""
		}
		if part.FormName() == name {
			value, _ := io.ReadAll(io.LimitReader(part, 200))
			return strings.TrimSpace(string(value))
		}
	}
}

func providerMessage(reply map[string]any) string {
	if errObject, ok := reply["error"].(map[string]any); ok {
		message, _ := errObject["message"].(string)
		return message
	}
	return ""
}

func writeJSON(w http.ResponseWriter, status int, value any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(value)
}

// writeProviderError answers in the provider's own error shape, so the apps' existing
// error handling (401/403 = key problem, 429 = quota) applies unchanged.
func writeProviderError(w http.ResponseWriter, provider string, status int, message string) {
	if provider == providerGemini {
		writeJSON(w, status, map[string]any{"error": map[string]any{"code": status, "message": message, "status": http.StatusText(status)}})
		return
	}
	writeJSON(w, status, map[string]any{"error": map[string]any{"message": message, "type": "invalid_request_error", "code": http.StatusText(status)}})
}
