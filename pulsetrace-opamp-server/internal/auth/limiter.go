package auth

import (
	"sync"
	"time"
)

type ipEntry struct {
	tokens     float64
	lastRefill time.Time
	lastSeen   time.Time
}

// IPRateLimiter enforces bounded per-IP token-bucket rate limiting with LRU-style eviction.
type IPRateLimiter struct {
	mu         sync.Mutex
	rpm        float64
	burst      float64
	maxEntries int
	ttl        time.Duration
	entries    map[string]*ipEntry
}

func NewIPRateLimiter(rpm int, maxEntries int, ttl time.Duration) *IPRateLimiter {
	if rpm <= 0 {
		rpm = 120
	}
	if maxEntries <= 0 {
		maxEntries = 10000
	}
	if ttl <= 0 {
		ttl = 10 * time.Minute
	}
	return &IPRateLimiter{
		rpm:        float64(rpm),
		burst:      float64(rpm),
		maxEntries: maxEntries,
		ttl:        ttl,
		entries:    make(map[string]*ipEntry),
	}
}

func (l *IPRateLimiter) Allow(ip string) bool {
	now := time.Now()
	l.mu.Lock()
	defer l.mu.Unlock()

	l.evictExpiredLocked(now)

	entry, ok := l.entries[ip]
	if !ok {
		if len(l.entries) >= l.maxEntries {
			l.evictOldestLocked()
		}
		l.entries[ip] = &ipEntry{
			tokens:     l.burst - 1,
			lastRefill: now,
			lastSeen:   now,
		}
		return true
	}

	elapsedMinutes := now.Sub(entry.lastRefill).Minutes()
	entry.tokens += elapsedMinutes * l.rpm
	if entry.tokens > l.burst {
		entry.tokens = l.burst
	}
	entry.lastRefill = now
	entry.lastSeen = now

	if entry.tokens < 1.0 {
		return false
	}
	entry.tokens -= 1.0
	return true
}

func (l *IPRateLimiter) evictExpiredLocked(now time.Time) {
	for k, v := range l.entries {
		if now.Sub(v.lastSeen) > l.ttl {
			delete(l.entries, k)
		}
	}
}

func (l *IPRateLimiter) evictOldestLocked() {
	var oldestKey string
	var oldestTime time.Time
	first := true
	for k, v := range l.entries {
		if first || v.lastSeen.Before(oldestTime) {
			oldestKey = k
			oldestTime = v.lastSeen
			first = false
		}
	}
	if oldestKey != "" {
		delete(l.entries, oldestKey)
	}
}
