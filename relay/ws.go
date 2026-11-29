package main

import (
	"errors"
	"log"
	"net/http"
	"regexp"
	"strings"
	"sync"
	"time"

	"github.com/gorilla/websocket"
)

var upgrader = websocket.Upgrader{
	ReadBufferSize:  64 << 10,
	WriteBufferSize: 64 << 10,
	CheckOrigin:     func(*http.Request) bool { return true },
}

const maxFrame = 4 << 20

var keyParam = regexp.MustCompile(`key=[^&\s"]+`)

// scrubKey removes API keys from error text before it is logged or stored.
func scrubKey(text string) string { return keyParam.ReplaceAllString(text, "key=***") }

// serveLive relays one voice call. The upstream is dialled before the app's socket is
// upgraded, so a rejected handshake (bad model, provider down) reaches the app as an HTTP status.
func (r *relay) serveLive(w http.ResponseWriter, req *http.Request, provider, model, realKey string, row keyRow) {
	started := time.Now()
	target := *r.upstream[provider]
	target.Scheme = map[string]string{"https": "wss", "http": "ws"}[target.Scheme]
	target.Path = strings.TrimRight(target.Path, "/") + upstreamPath(req.URL.Path)
	query := req.URL.Query()
	header := http.Header{}
	if provider == providerGemini {
		query.Set("key", realKey)
	} else {
		header.Set("Authorization", "Bearer "+realKey)
	}
	target.RawQuery = query.Encode()

	dialer := websocket.Dialer{HandshakeTimeout: 20 * time.Second, ReadBufferSize: 64 << 10, WriteBufferSize: 64 << 10,
		NetDialContext: r.dialer.DialContext}
	upstreamConn, response, err := dialer.DialContext(req.Context(), target.String(), header)
	record := requestRow{KeyID: row.ID, Provider: provider, Kind: "live", Model: truncate(model, 120)}
	if err != nil {
		status := http.StatusBadGateway
		if response != nil {
			status = response.StatusCode
		}
		record.Status, record.Error, record.DurationMS = status, truncate("upstream handshake failed: "+scrubKey(err.Error()), 500), time.Since(started).Milliseconds()
		log.Printf("live %s handshake failed (status %d): %s", provider, status, scrubKey(err.Error()))
		r.finish(record)
		writeProviderError(w, provider, status, "语音服务握手失败，请检查实时语音模型名称后重试。")
		return
	}
	clientConn, err := upgrader.Upgrade(w, req, nil)
	if err != nil {
		upstreamConn.Close()
		return
	}
	clientConn.SetReadLimit(maxFrame)
	upstreamConn.SetReadLimit(maxFrame)
	r.keys.record(row.ID, 0, 1)

	session := &liveSession{provider: provider}
	var mu sync.Mutex
	var recorded int64
	var closeReason string
	stop := make(chan struct{})
	var once sync.Once
	end := func(to *websocket.Conn, code int, text string) {
		once.Do(func() {
			mu.Lock()
			if code != websocket.CloseNormalClosure && code != websocket.CloseGoingAway {
				closeReason = truncate(text, 500)
			}
			mu.Unlock()
			deadline := time.Now().Add(time.Second)
			_ = to.WriteControl(websocket.CloseMessage, websocket.FormatCloseMessage(code, text), deadline)
			close(stop)
		})
	}
	pipe := func(from, to *websocket.Conn, fromApp bool) {
		for {
			messageType, data, err := from.ReadMessage()
			if err != nil {
				code, text := websocket.CloseNormalClosure, ""
				var closeErr *websocket.CloseError
				if errors.As(err, &closeErr) {
					code, text = closeErr.Code, closeErr.Text
				}
				if code == websocket.CloseNoStatusReceived || code == websocket.CloseAbnormalClosure {
					code = websocket.CloseNormalClosure
				}
				end(to, code, text)
				return
			}
			if messageType == websocket.TextMessage || (provider == providerGemini && messageType == websocket.BinaryMessage) {
				mu.Lock()
				if fromApp {
					session.clientFrame(data)
				} else if session.serverFrame(data) {
					delta := session.usage.total - recorded
					recorded = session.usage.total
					mu.Unlock()
					r.keys.record(row.ID, delta, 0)
					if limitErr := r.keys.exhausted(row.ID); limitErr != nil {
						end(clientConn, websocket.ClosePolicyViolation, limitErr.Error())
						return
					}
					mu.Lock()
				}
				mu.Unlock()
			}
			if err := to.WriteMessage(messageType, data); err != nil {
				end(from, websocket.CloseNormalClosure, "")
				return
			}
		}
	}
	go pipe(clientConn, upstreamConn, true)
	go pipe(upstreamConn, clientConn, false)
	<-stop
	time.Sleep(200 * time.Millisecond)
	clientConn.Close()
	upstreamConn.Close()

	mu.Lock()
	defer mu.Unlock()
	if provider == providerGemini {
		if name, ok := session.setup["model"].(string); ok {
			record.Model = truncate(strings.TrimPrefix(name, "models/"), 120)
		}
	}
	record.Status = http.StatusSwitchingProtocols
	record.DurationMS = time.Since(started).Milliseconds()
	record.Error = closeReason
	record.Request = session.request()
	record.Transcript = session.transcript()
	record.InputTokens, record.OutputTokens, record.TotalTokens = session.usage.input, session.usage.output, session.usage.total
	r.recorder.add(record)
}
