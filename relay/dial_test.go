package main

import (
	"context"
	"encoding/json"
	"errors"
	"net"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"
	"time"
)

// fakeNetwork answers lookups from a list and lets the test decide which addresses answer.
type fakeNetwork struct {
	mu      sync.Mutex
	lookups [][]string
	dead    map[string]bool
	dialled []string
}

func (f *fakeNetwork) dialer(timeout time.Duration) *upstreamDialer {
	return &upstreamDialer{attempts: 3, timeout: timeout,
		lookup: func(ctx context.Context, host string) ([]string, error) {
			f.mu.Lock()
			defer f.mu.Unlock()
			answer := f.lookups[0]
			if len(f.lookups) > 1 {
				f.lookups = f.lookups[1:]
			}
			return answer, nil
		},
		dial: func(ctx context.Context, network, address string) (net.Conn, error) {
			ip, _, _ := net.SplitHostPort(address)
			f.mu.Lock()
			f.dialled = append(f.dialled, ip)
			dead := f.dead[ip]
			f.mu.Unlock()
			if strings.Contains(ip, ":") {
				return nil, errors.New("connect: network is unreachable")
			}
			if dead {
				<-ctx.Done() // like a SYN nobody answers
				return nil, ctx.Err()
			}
			client, server := net.Pipe()
			go server.Close()
			return client, nil
		}}
}

func (f *fakeNetwork) tried() []string {
	f.mu.Lock()
	defer f.mu.Unlock()
	return append([]string(nil), f.dialled...)
}

func TestDialSkipsAnAddressThatDoesNotAnswer(t *testing.T) {
	network := &fakeNetwork{
		lookups: [][]string{{"2001:4860::1", "172.217.114.4"}, {"2001:4860::1", "172.217.114.4"}, {"172.217.112.4"}},
		dead:    map[string]bool{"172.217.114.4": true},
	}
	started := time.Now()
	conn, err := network.dialer(50*time.Millisecond).DialContext(context.Background(), "tcp", "generativelanguage.googleapis.com:443")
	if err != nil {
		t.Fatalf("dial failed: %v", err)
	}
	conn.Close()
	// The dead address is given up after one timeout each time a lookup still returns it (never the
	// unreachable IPv6 one), and the first fresh address answers.
	if got := strings.Join(network.tried(), " "); got != "172.217.114.4 172.217.114.4 172.217.112.4" {
		t.Fatalf("dialled %s", got)
	}
	if elapsed := time.Since(started); elapsed > time.Second {
		t.Fatalf("took %v", elapsed)
	}
}

func TestDialGivesUpAfterThreeAttemptsOnTheSameDeadAddress(t *testing.T) {
	network := &fakeNetwork{lookups: [][]string{{"172.217.114.4"}}, dead: map[string]bool{"172.217.114.4": true}}
	started := time.Now()
	_, err := network.dialer(30*time.Millisecond).DialContext(context.Background(), "tcp", "generativelanguage.googleapis.com:443")
	if err == nil || !strings.Contains(err.Error(), "3 attempts failed") {
		t.Fatalf("expected three failed attempts, got %v", err)
	}
	if len(network.tried()) != 3 {
		t.Fatalf("dialled %v", network.tried())
	}
	if elapsed := time.Since(started); elapsed < 90*time.Millisecond || elapsed > time.Second {
		t.Fatalf("each attempt should wait its own timeout, took %v", elapsed)
	}
}

func TestDialStopsWhenTheAppHangsUp(t *testing.T) {
	network := &fakeNetwork{lookups: [][]string{{"172.217.114.4"}}, dead: map[string]bool{"172.217.114.4": true}}
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Millisecond)
	defer cancel()
	_, err := network.dialer(time.Second).DialContext(ctx, "tcp", "generativelanguage.googleapis.com:443")
	if !errors.Is(err, context.DeadlineExceeded) || len(network.tried()) != 1 {
		t.Fatalf("expected one attempt cut short by the caller, got %v after %v", err, network.tried())
	}
}

func TestDialUsesAnAddressLiteralAsIs(t *testing.T) {
	network := &fakeNetwork{lookups: [][]string{{"10.0.0.1"}}}
	conn, err := network.dialer(time.Second).DialContext(context.Background(), "tcp", "127.0.0.1:8443")
	if err != nil {
		t.Fatal(err)
	}
	conn.Close()
	if got := network.tried(); len(got) != 1 || got[0] != "127.0.0.1" {
		t.Fatalf("dialled %v", got)
	}
}

func TestPickAddressPrefersFreshIPv4(t *testing.T) {
	tried := map[string]bool{"1.1.1.1": true}
	if got := pickAddress([]string{"::1", "1.1.1.1", "2.2.2.2"}, tried, "tcp"); got != "2.2.2.2" {
		t.Fatalf("got %s", got)
	}
	if got := pickAddress([]string{"::1", "1.1.1.1"}, tried, "tcp"); got != "1.1.1.1" {
		t.Fatalf("IPv6 only when there is no IPv4, got %s", got)
	}
	if got := pickAddress([]string{"::1", "::2"}, map[string]bool{"::1": true}, "tcp"); got != "::2" {
		t.Fatalf("got %s", got)
	}
	if got := pickAddress([]string{"::1"}, tried, "tcp4"); got != "" {
		t.Fatalf("tcp4 must not get an IPv6 address, got %s", got)
	}
}

func TestRejectedBatchKeepsTheGoodRows(t *testing.T) {
	var mu sync.Mutex
	var stored []requestRow
	posts := 0
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var rows []requestRow
		_ = json.NewDecoder(r.Body).Decode(&rows)
		mu.Lock()
		defer mu.Unlock()
		posts++
		for _, row := range rows {
			if row.Error == "bad" {
				w.WriteHeader(http.StatusBadRequest)
				_, _ = w.Write([]byte(`{"code":"23514","message":"new row violates check constraint \"relay_requests_error_check\"","details":"Failing row contains (secret learner text)"}`))
				return
			}
		}
		stored = append(stored, rows...)
		w.WriteHeader(http.StatusCreated)
	}))
	defer server.Close()
	rec := newRecorder(newStore(server.URL, "service"))
	rec.add(requestRow{KeyID: "k", Provider: providerGemini, Kind: "text", Response: "one"})
	rec.add(requestRow{KeyID: "k", Provider: providerGemini, Kind: "text", Error: "bad"})
	rec.add(requestRow{KeyID: "k", Provider: providerGemini, Kind: "text", Response: "three"})
	rec.flush(context.Background())

	rec.flush(context.Background())
	mu.Lock()
	if len(stored) != 2 || stored[0].Response != "one" || stored[1].Response != "three" {
		t.Fatalf("stored %+v", stored)
	}
	if posts != 4 {
		t.Fatalf("expected the batch, one post per row and no retry of the refused row, got %d posts", posts)
	}
	mu.Unlock()

	err := newStore(server.URL, "service").insertRequests(context.Background(), []requestRow{{Error: "bad"}})
	if !rejected(err) || !strings.Contains(err.Error(), "relay_requests_error_check") || strings.Contains(err.Error(), "secret") {
		t.Fatalf("the error keeps the constraint but never the row: %v", err)
	}
}
