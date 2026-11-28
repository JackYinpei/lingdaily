package main

import (
	"context"
	"log"
	"sync"
	"time"
)

// recorder batches relay_requests rows; a failed batch is retried a few times, then dropped
// (the content never goes to the process log).
type recorder struct {
	store *store
	mu    sync.Mutex
	rows  []requestRow
	tries int
}

func newRecorder(s *store) *recorder { return &recorder{store: s} }

func (r *recorder) add(row requestRow) {
	r.mu.Lock()
	r.rows = append(r.rows, row)
	r.mu.Unlock()
}

func (r *recorder) run(ctx context.Context) {
	ticker := time.NewTicker(2 * time.Second)
	defer ticker.Stop()
	for {
		select {
		case <-ctx.Done():
			return
		case <-ticker.C:
			r.flush(ctx)
		}
	}
}

func (r *recorder) flush(ctx context.Context) {
	r.mu.Lock()
	batch := r.rows
	r.rows = nil
	r.mu.Unlock()
	if len(batch) == 0 {
		return
	}
	if err := r.store.insertRequests(ctx, batch); err != nil {
		r.mu.Lock()
		defer r.mu.Unlock()
		r.tries++
		if r.tries >= 5 {
			log.Printf("relay request log dropped %d rows after repeated failures: %v", len(batch), err)
			r.tries = 0
			return
		}
		r.rows = append(batch, r.rows...)
		return
	}
	r.mu.Lock()
	r.tries = 0
	r.mu.Unlock()
}
