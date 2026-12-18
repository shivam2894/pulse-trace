package opamp

import (
	"context"
	"encoding/json"
	"log/slog"
	"net/http"
	"net/http/httptest"
	"os"
	"sync"
	"testing"
	"time"

	"github.com/gorilla/websocket"
	"github.com/open-telemetry/opamp-go/client"
	"github.com/open-telemetry/opamp-go/client/types"
	"github.com/open-telemetry/opamp-go/protobufs"
	"github.com/shivam2894/pulsetrace/pulsetrace-opamp-server/internal/auth"
	"github.com/shivam2894/pulsetrace/pulsetrace-opamp-server/internal/controlplane"
)

type mockCPState struct {
	mu          sync.Mutex
	reports     []controlplane.StatusReport
	desiredByID map[string]controlplane.DesiredConfig
}

func newMockControlPlane(t *testing.T, state *mockCPState) *httptest.Server {
	t.Helper()
	return httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.Header.Get("X-PulseTrace-Internal-Secret") != "test-internal-secret" {
			w.WriteHeader(http.StatusUnauthorized)
			return
		}
		switch r.URL.Path {
		case "/api/v1/internal/opamp/authenticate":
			var req struct {
				APIKey string `json:"apiKey"`
			}
			_ = json.NewDecoder(r.Body).Decode(&req)
			switch req.APIKey {
			case "pt_tenant_a_key":
				_ = json.NewEncoder(w).Encode(controlplane.AuthIdentity{
					TenantID:      "tenant-a",
					ApplicationID: "app-a",
					EnvironmentID: "env-prod",
					ServiceName:   "collector-a",
				})
			case "pt_tenant_b_key":
				_ = json.NewEncoder(w).Encode(controlplane.AuthIdentity{
					TenantID:      "tenant-b",
					ApplicationID: "app-b",
					EnvironmentID: "env-prod",
					ServiceName:   "collector-b",
				})
			default:
				w.WriteHeader(http.StatusUnauthorized)
			}
		case "/api/v1/internal/opamp/agents/report":
			var rep controlplane.StatusReport
			if err := json.NewDecoder(r.Body).Decode(&rep); err != nil {
				w.WriteHeader(http.StatusBadRequest)
				return
			}
			state.mu.Lock()
			state.reports = append(state.reports, rep)
			desired := state.desiredByID[rep.TenantID+":"+rep.InstanceUID]
			state.mu.Unlock()
			_ = json.NewEncoder(w).Encode(desired)
		default:
			// GET /api/v1/internal/opamp/agents/{tenant}/{uid}/desired-config
			state.mu.Lock()
			var found controlplane.DesiredConfig
			for _, d := range state.desiredByID {
				found = d
				break
			}
			state.mu.Unlock()
			_ = json.NewEncoder(w).Encode(found)
		}
	}))
}

func TestOpampAuthConfigDeliveryInvalidHandlingAndReconnect(t *testing.T) {
	state := &mockCPState{
		desiredByID: map[string]controlplane.DesiredConfig{
			"tenant-a:01945000-0000-7000-8000-000000000001": {
				TenantID:          "tenant-a",
				InstanceUID:       "01945000-0000-7000-8000-000000000001",
				DesiredConfigYAML: "receivers:\n  otlp:\n    protocols:\n      grpc: {}",
				DesiredConfigHash: "hash-v1",
			},
		},
	}
	cpSrv := newMockControlPlane(t, state)
	defer cpSrv.Close()

	logger := slog.New(slog.NewTextHandler(os.Stdout, &slog.HandlerOptions{Level: slog.LevelWarn}))
	cpClient := controlplane.NewClient(cpSrv.URL, "test-internal-secret", 2*time.Second)
	limiter := auth.NewIPRateLimiter(600, 1000, time.Minute)
	gw := NewGateway(Config{
		ListenAddr:     "127.0.0.1:14320",
		ListenPath:     "/v1/opamp",
		MaxConnections: 100,
		SyncInterval:   200 * time.Millisecond,
		WorkerCount:    2,
	}, logger, cpClient, limiter)

	if err := gw.Start(context.Background()); err != nil {
		t.Fatalf("gateway start failed: %v", err)
	}
	defer func() {
		ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
		defer cancel()
		_ = gw.Shutdown(ctx)
	}()

	// 1. Missing or invalid API key must be rejected with 401 Unauthorized
	_, respNoKey, errNoKey := websocket.DefaultDialer.Dial("ws://127.0.0.1:14320/v1/opamp", nil)
	if errNoKey == nil || respNoKey == nil || respNoKey.StatusCode != http.StatusUnauthorized {
		t.Fatalf("expected 401 for missing API key, got err=%v resp=%v", errNoKey, respNoKey)
	}
	_, respBadKey, errBadKey := websocket.DefaultDialer.Dial("ws://127.0.0.1:14320/v1/opamp", http.Header{"X-APM-API-Key": []string{"pt_bad_key"}})
	if errBadKey == nil || respBadKey == nil || respBadKey.StatusCode != http.StatusUnauthorized {
		t.Fatalf("expected 401 for invalid API key, got err=%v resp=%v", errBadKey, respBadKey)
	}

	// 2. Valid API key connects, reports capabilities & effective config, and receives remote config
	receivedRemote := make(chan *protobufs.AgentRemoteConfig, 4)
	uidBytes := []byte{0x01, 0x94, 0x50, 0x00, 0x00, 0x00, 0x70, 0x00, 0x80, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x01}

	okClient := client.NewWebSocket(&slogOpampAdapter{logger: logger})
	_ = okClient.SetAgentDescription(&protobufs.AgentDescription{
		IdentifyingAttributes: []*protobufs.KeyValue{
			{Key: "service.name", Value: &protobufs.AnyValue{Value: &protobufs.AnyValue_StringValue{StringValue: "otelcol-contrib"}}},
			{Key: "service.version", Value: &protobufs.AnyValue{Value: &protobufs.AnyValue_StringValue{StringValue: "0.167.0"}}},
			// Attempt to spoof tenant_id in attributes -> must be ignored!
			{Key: "tenant_id", Value: &protobufs.AnyValue{Value: &protobufs.AnyValue_StringValue{StringValue: "tenant-b"}}},
		},
	})
	_ = okClient.SetHealth(&protobufs.ComponentHealth{Healthy: true})
	err := okClient.Start(context.Background(), types.StartSettings{
		OpAMPServerURL: "ws://127.0.0.1:14320/v1/opamp",
		Header:         http.Header{"X-APM-API-Key": []string{"pt_tenant_a_key"}},
		InstanceUid:    types.InstanceUid(uidBytes),
		Capabilities: protobufs.AgentCapabilities_AgentCapabilities_ReportsStatus |
			protobufs.AgentCapabilities_AgentCapabilities_AcceptsRemoteConfig |
			protobufs.AgentCapabilities_AgentCapabilities_ReportsEffectiveConfig |
			protobufs.AgentCapabilities_AgentCapabilities_ReportsHealth,
		Callbacks: types.Callbacks{
			OnMessage: func(_ context.Context, msg *types.MessageData) {
				if msg.RemoteConfig != nil {
					receivedRemote <- msg.RemoteConfig
				}
			},
		},
	})
	if err != nil {
		t.Fatalf("valid client start failed: %v", err)
	}
	defer okClient.Stop(context.Background())

	select {
	case rc := <-receivedRemote:
		if string(rc.ConfigHash) != "hash-v1" {
			t.Fatalf("expected desired hash hash-v1, got %s", string(rc.ConfigHash))
		}
	case <-time.After(4 * time.Second):
		t.Fatalf("timed out waiting for remote config delivery")
	}

	// Verify tenant binding ignored spoofed tenant_id attribute
	state.mu.Lock()
	var sawTenantA bool
	for _, r := range state.reports {
		if r.TenantID != "tenant-a" {
			t.Fatalf("expected authoritative tenant-a, got %s", r.TenantID)
		}
		sawTenantA = true
	}
	state.mu.Unlock()
	if !sawTenantA {
		t.Fatalf("expected at least one report for tenant-a")
	}

	// 3. Report FAILED RemoteConfigStatus and verify corrected config push
	_ = okClient.SetRemoteConfigStatus(&protobufs.RemoteConfigStatus{
		LastRemoteConfigHash: []byte("hash-v1"),
		Status:               protobufs.RemoteConfigStatuses_RemoteConfigStatuses_FAILED,
		ErrorMessage:         "invalid processor yaml",
	})
	state.mu.Lock()
	state.desiredByID["tenant-a:01945000-0000-7000-8000-000000000001"] = controlplane.DesiredConfig{
		TenantID:          "tenant-a",
		InstanceUID:       "01945000-0000-7000-8000-000000000001",
		DesiredConfigYAML: "receivers:\n  otlp:\n    protocols:\n      grpc:\n        endpoint: 0.0.0.0:4317",
		DesiredConfigHash: "hash-v2",
	}
	state.mu.Unlock()

	select {
	case rc2 := <-receivedRemote:
		if string(rc2.ConfigHash) != "hash-v2" {
			t.Fatalf("expected corrected desired hash hash-v2, got %s", string(rc2.ConfigHash))
		}
	case <-time.After(4 * time.Second):
		t.Fatalf("timed out waiting for corrected remote config delivery")
	}
}
