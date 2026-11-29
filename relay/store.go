package main

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"strings"
	"time"
)

// store talks to Supabase PostgREST with the service role key (relay_keys, relay_requests,
// relay_add_usage). It never logs bodies: they hold learners' content.
type store struct {
	base   string
	key    string
	client *http.Client
}

func newStore(url, serviceKey string) *store {
	return &store{base: strings.TrimRight(url, "/"), key: serviceKey, client: &http.Client{Timeout: 20 * time.Second}}
}

func (s *store) configured() bool { return s.base != "" && s.key != "" }

func (s *store) do(ctx context.Context, method, path string, body any, out any) error {
	if !s.configured() {
		return errors.New("supabase not configured")
	}
	var reader io.Reader
	if body != nil {
		data, err := json.Marshal(body)
		if err != nil {
			return err
		}
		reader = bytes.NewReader(data)
	}
	request, err := http.NewRequestWithContext(ctx, method, s.base+"/rest/v1/"+path, reader)
	if err != nil {
		return err
	}
	request.Header.Set("apikey", s.key)
	request.Header.Set("Authorization", "Bearer "+s.key)
	request.Header.Set("Content-Type", "application/json")
	request.Header.Set("Prefer", "return=minimal")
	response, err := s.client.Do(request)
	if err != nil {
		return err
	}
	defer response.Body.Close()
	if response.StatusCode/100 != 2 {
		failure := &supabaseError{method: method, path: strings.SplitN(path, "?", 2)[0], status: response.StatusCode}
		var reply struct{ Code, Message string }
		if json.NewDecoder(io.LimitReader(response.Body, 1<<16)).Decode(&reply) == nil {
			failure.code, failure.message = truncate(reply.Code, 16), truncate(reply.Message, 200)
		}
		return failure
	}
	if out == nil {
		io.Copy(io.Discard, response.Body)
		return nil
	}
	return json.NewDecoder(io.LimitReader(response.Body, 32<<20)).Decode(out)
}

// supabaseError keeps PostgREST's code and message (for example which check constraint
// failed) but never its details, which can echo the row and so a learner's content.
type supabaseError struct {
	method, path  string
	status        int
	code, message string
}

func (e *supabaseError) Error() string {
	text := fmt.Sprintf("supabase %s %s: HTTP %d", e.method, e.path, e.status)
	if e.code != "" || e.message != "" {
		text += fmt.Sprintf(" (%s %s)", e.code, e.message)
	}
	return text
}

// rejected is true when PostgREST refused the data itself, so sending it again cannot help.
func rejected(err error) bool {
	var failure *supabaseError
	return errors.As(err, &failure) && failure.status/100 == 4 && failure.status != http.StatusRequestTimeout &&
		failure.status != http.StatusTooManyRequests && failure.status != http.StatusUnauthorized && failure.status != http.StatusForbidden
}

type keyRow struct {
	ID                 string     `json:"id"`
	KeyHash            string     `json:"key_hash"`
	Status             string     `json:"status"`
	TokenQuota         *int64     `json:"token_quota"`
	UsedTokens         int64      `json:"used_tokens"`
	RateLimitPerMinute *int       `json:"rate_limit_per_minute"`
	ExpiresAt          *time.Time `json:"expires_at"`
}

func (s *store) loadKeys(ctx context.Context) ([]keyRow, error) {
	var rows []keyRow
	err := s.do(ctx, http.MethodGet, "relay_keys?select=id,key_hash,status,token_quota,used_tokens,rate_limit_per_minute,expires_at", nil, &rows)
	return rows, err
}

func (s *store) addUsage(ctx context.Context, keyID string, tokens, requests int64) error {
	return s.do(ctx, http.MethodPost, "rpc/relay_add_usage",
		map[string]any{"p_key_id": keyID, "p_tokens": tokens, "p_requests": requests}, nil)
}

// requestRow is one relayed call, as stored in relay_requests.
type requestRow struct {
	KeyID        string          `json:"key_id"`
	Provider     string          `json:"provider"`
	Kind         string          `json:"kind"`
	Model        string          `json:"model"`
	Status       int             `json:"status"`
	InputTokens  int64           `json:"input_tokens"`
	OutputTokens int64           `json:"output_tokens"`
	TotalTokens  int64           `json:"total_tokens"`
	DurationMS   int64           `json:"duration_ms"`
	Error        string          `json:"error"`
	Request      json.RawMessage `json:"request,omitempty"`
	Response     string          `json:"response"`
	Transcript   json.RawMessage `json:"transcript,omitempty"`
}

func (s *store) insertRequests(ctx context.Context, rows []requestRow) error {
	return s.do(ctx, http.MethodPost, "relay_requests", rows, nil)
}
