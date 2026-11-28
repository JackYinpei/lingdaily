package main

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"log"
	"net/http"
	"strings"
	"sync"
	"time"
)

const issuedKeyPrefix = "ld-"

func isIssuedKey(key string) bool { return strings.HasPrefix(key, issuedKeyPrefix) }

func hashKey(key string) string {
	sum := sha256.Sum256([]byte(key))
	return hex.EncodeToString(sum[:])
}

// keyError is why an issued key may not be used right now, with the HTTP status to answer.
type keyError struct {
	status  int
	message string
}

func (e *keyError) Error() string { return e.message }

var (
	errUnknownKey  = &keyError{http.StatusUnauthorized, "API Key 无效。请检查 LingDaily 发放的 Key 是否填写完整。"}
	errDisabledKey = &keyError{http.StatusForbidden, "这个 Key 已被停用。"}
	errExpiredKey  = &keyError{http.StatusForbidden, "这个 Key 已过期。"}
	errQuotaKey    = &keyError{http.StatusTooManyRequests, "这个 Key 的额度已用完。"}
	errRateKey     = &keyError{http.StatusTooManyRequests, "请求太频繁，请稍后再试。"}
	errKeysOffline = &keyError{http.StatusServiceUnavailable, "Key 校验服务暂时不可用，请稍后再试。"}
)

type usage struct{ tokens, requests int64 }

// keyStore caches relay_keys, enforces limits, and batches usage back to Supabase.
// The relay runs as a single instance, so in-memory rate windows are authoritative.
type keyStore struct {
	store *store
	now   func() time.Time

	mu         sync.Mutex
	byHash     map[string]keyRow
	loaded     bool
	lastReload time.Time
	pending    map[string]usage
	windows    map[string][]time.Time
}

func newKeyStore(s *store) *keyStore {
	return &keyStore{store: s, now: time.Now, byHash: map[string]keyRow{}, pending: map[string]usage{}, windows: map[string][]time.Time{}}
}

func (k *keyStore) run(ctx context.Context) {
	k.reload(ctx)
	reload := time.NewTicker(15 * time.Second)
	flush := time.NewTicker(3 * time.Second)
	defer reload.Stop()
	defer flush.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-reload.C:
			k.reload(ctx)
		case <-flush.C:
			k.flush(ctx)
		}
	}
}

func (k *keyStore) reload(ctx context.Context) {
	rows, err := k.store.loadKeys(ctx)
	k.mu.Lock()
	defer k.mu.Unlock()
	k.lastReload = k.now()
	if err != nil {
		log.Printf("relay keys reload failed: %v", err)
		return
	}
	byHash := make(map[string]keyRow, len(rows))
	for _, row := range rows {
		byHash[row.KeyHash] = row
	}
	k.byHash = byHash
	k.loaded = true
}

// authorize checks an issued key and counts the request against its rate limit.
func (k *keyStore) authorize(ctx context.Context, key string) (keyRow, error) {
	hash := hashKey(key)
	k.mu.Lock()
	row, ok := k.byHash[hash]
	stale := !ok && k.now().Sub(k.lastReload) > 3*time.Second
	k.mu.Unlock()
	if stale {
		k.reload(ctx)
		k.mu.Lock()
		row, ok = k.byHash[hash]
		k.mu.Unlock()
	}
	k.mu.Lock()
	defer k.mu.Unlock()
	if !ok {
		if !k.loaded {
			return row, errKeysOffline
		}
		return row, errUnknownKey
	}
	if err := k.limitsLocked(row); err != nil {
		return row, err
	}
	if row.RateLimitPerMinute != nil {
		now := k.now()
		window := k.windows[row.ID][:0]
		for _, at := range k.windows[row.ID] {
			if now.Sub(at) < time.Minute {
				window = append(window, at)
			}
		}
		if len(window) >= *row.RateLimitPerMinute {
			k.windows[row.ID] = window
			return row, errRateKey
		}
		k.windows[row.ID] = append(window, now)
	}
	return row, nil
}

func (k *keyStore) limitsLocked(row keyRow) error {
	if row.Status != "active" {
		return errDisabledKey
	}
	if row.ExpiresAt != nil && !k.now().Before(*row.ExpiresAt) {
		return errExpiredKey
	}
	if row.TokenQuota != nil && row.UsedTokens+k.pending[row.ID].tokens >= *row.TokenQuota {
		return errQuotaKey
	}
	return nil
}

// exhausted reports whether a key ran out of quota (or was disabled) mid-session.
func (k *keyStore) exhausted(keyID string) error {
	k.mu.Lock()
	defer k.mu.Unlock()
	for _, row := range k.byHash {
		if row.ID == keyID {
			return k.limitsLocked(row)
		}
	}
	return nil
}

func (k *keyStore) record(keyID string, tokens, requests int64) {
	if tokens <= 0 && requests <= 0 {
		return
	}
	k.mu.Lock()
	current := k.pending[keyID]
	k.pending[keyID] = usage{current.tokens + tokens, current.requests + requests}
	k.mu.Unlock()
}

func (k *keyStore) flush(ctx context.Context) {
	k.mu.Lock()
	batch := k.pending
	k.pending = map[string]usage{}
	k.mu.Unlock()
	for keyID, used := range batch {
		if err := k.store.addUsage(ctx, keyID, used.tokens, used.requests); err != nil {
			log.Printf("relay usage flush failed for key %s: %v", keyID, err)
			k.record(keyID, used.tokens, used.requests)
			continue
		}
		k.mu.Lock()
		for hash, row := range k.byHash {
			if row.ID == keyID {
				row.UsedTokens += used.tokens
				k.byHash[hash] = row
			}
		}
		k.mu.Unlock()
	}
}
