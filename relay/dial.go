package main

import (
	"context"
	"fmt"
	"log"
	"net"
	"net/http"
	"time"
)

const (
	// upstreamDialTimeout covers one address: the first SYN and the kernel's retransmits at
	// 1 s and 3 s. An address that has not answered by then is treated as down for this call.
	upstreamDialTimeout  = 4 * time.Second
	upstreamDialAttempts = 3
)

// upstreamDialer connects to Google and OpenAI. Seen from Tokyo, one provider front-end
// address sometimes stops answering while the others work, and a lookup returns a single
// address, so a plain dial waits on the dead one until the app gives up. Here each attempt
// waits at most upstreamDialTimeout, and the next one prefers an address not tried yet.
type upstreamDialer struct {
	attempts int
	timeout  time.Duration
	lookup   func(ctx context.Context, host string) ([]string, error)
	dial     func(ctx context.Context, network, address string) (net.Conn, error)
}

func newUpstreamDialer() *upstreamDialer {
	dialer := &net.Dialer{KeepAlive: 30 * time.Second}
	return &upstreamDialer{
		attempts: upstreamDialAttempts,
		timeout:  upstreamDialTimeout,
		lookup:   net.DefaultResolver.LookupHost,
		dial:     dialer.DialContext,
	}
}

// upstreamTransport is http.DefaultTransport dialling through d.
func upstreamTransport(d *upstreamDialer) *http.Transport {
	transport := http.DefaultTransport.(*http.Transport).Clone()
	transport.DialContext = d.DialContext
	return transport
}

func (d *upstreamDialer) DialContext(ctx context.Context, network, address string) (net.Conn, error) {
	host, port, err := net.SplitHostPort(address)
	if err != nil {
		return nil, err
	}
	if net.ParseIP(host) != nil {
		return d.dialOnce(ctx, network, address)
	}
	tried := map[string]bool{}
	var lastErr error
	for attempt := 1; attempt <= d.attempts; attempt++ {
		if err := ctx.Err(); err != nil {
			return nil, err
		}
		addresses, err := d.lookup(ctx, host)
		if err != nil {
			lastErr = err
			continue
		}
		ip := pickAddress(addresses, tried, network)
		if ip == "" {
			lastErr = fmt.Errorf("no %s address for %s", network, host)
			continue
		}
		tried[ip] = true
		conn, err := d.dialOnce(ctx, network, net.JoinHostPort(ip, port))
		if err == nil {
			if attempt > 1 {
				log.Printf("upstream %s reached via %s on attempt %d", host, ip, attempt)
			}
			return conn, nil
		}
		lastErr = err
		if ctx.Err() != nil {
			return nil, err
		}
		log.Printf("upstream %s: %s did not answer (attempt %d of %d): %v", host, ip, attempt, d.attempts, err)
	}
	return nil, fmt.Errorf("dial %s: %d attempts failed: %w", host, d.attempts, lastErr)
}

func (d *upstreamDialer) dialOnce(ctx context.Context, network, address string) (net.Conn, error) {
	attempt, cancel := context.WithTimeout(ctx, d.timeout)
	defer cancel()
	return d.dial(attempt, network, address)
}

// pickAddress prefers an address not tried yet and IPv4 over IPv6: the Tokyo host has no
// IPv6 route, so an IPv6 address is used only when the answer has no IPv4 at all. When every
// address has been tried, the first one is tried again.
func pickAddress(addresses []string, tried map[string]bool, network string) string {
	var fresh4, first4, fresh6, first6 string
	for _, address := range addresses {
		ip := net.ParseIP(address)
		if ip == nil {
			continue
		}
		v4 := ip.To4() != nil
		if (network == "tcp4" && !v4) || (network == "tcp6" && v4) {
			continue
		}
		switch {
		case v4 && first4 == "":
			first4 = address
		case !v4 && first6 == "":
			first6 = address
		}
		if tried[address] {
			continue
		}
		switch {
		case v4 && fresh4 == "":
			fresh4 = address
		case !v4 && fresh6 == "":
			fresh6 = address
		}
	}
	for _, choice := range []string{fresh4, first4, fresh6, first6} {
		if choice != "" {
			return choice
		}
	}
	return ""
}
