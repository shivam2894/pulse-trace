package opamp

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"fmt"
	"log/slog"
	"net"
	"net/http"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/open-telemetry/opamp-go/protobufs"
	"github.com/open-telemetry/opamp-go/server"
	"github.com/open-telemetry/opamp-go/server/types"
	"github.com/shivam2894/pulsetrace/pulsetrace-opamp-server/internal/auth"
	"github.com/shivam2894/pulsetrace/pulsetrace-opamp-server/internal/controlplane"
)

type Config struct {
	ListenAddr     string
	ListenPath     string
	MaxConnections int
	SyncInterval   time.Duration
	WorkerCount    int
}

type agentConnState struct {
	conn              types.Connection
	identity          controlplane.AuthIdentity
	instanceUID       string
	agentType         string
	agentName         string
	acceptsRemoteCfg  bool
	lastPushedHash    string
	lastEffectiveHash string
	lastConfigStatus  string
}

type Metrics struct {
	ActiveConnections  atomic.Int64
	AuthSuccessTotal   atomic.Int64
	AuthFailureTotal   atomic.Int64
	MessagesReceived   atomic.Int64
	ConfigsPushed      atomic.Int64
	ReportQueueDropped atomic.Int64
}

type Gateway struct {
	cfg       Config
	logger    *slog.Logger
	cp        *controlplane.Client
	limiter   *auth.IPRateLimiter
	opampSrv  server.OpAMPServer
	metrics   Metrics
	reportCh  chan controlplane.StatusReport
	stopCh    chan struct{}
	wg        sync.WaitGroup

	mu          sync.RWMutex
	conns       map[types.Connection]*agentConnState
	desiredByID map[string]controlplane.DesiredConfig
}

func NewGateway(cfg Config, logger *slog.Logger, cp *controlplane.Client, limiter *auth.IPRateLimiter) *Gateway {
	if cfg.ListenAddr == "" {
		cfg.ListenAddr = "0.0.0.0:4320"
	}
	if cfg.ListenPath == "" {
		cfg.ListenPath = "/v1/opamp"
	}
	if cfg.MaxConnections <= 0 {
		cfg.MaxConnections = 2000
	}
	if cfg.SyncInterval <= 0 {
		cfg.SyncInterval = 5 * time.Second
	}
	if cfg.WorkerCount <= 0 {
		cfg.WorkerCount = 4
	}
	g := &Gateway{
		cfg:         cfg,
		logger:      logger,
		cp:          cp,
		limiter:     limiter,
		reportCh:    make(chan controlplane.StatusReport, 1024),
		stopCh:      make(chan struct{}),
		conns:       make(map[types.Connection]*agentConnState),
		desiredByID: make(map[string]controlplane.DesiredConfig),
	}
	g.opampSrv = server.New(&slogOpampAdapter{logger: logger})
	return g
}

func (g *Gateway) MetricsSnapshot() map[string]int64 {
	return map[string]int64{
		"active_connections":   g.metrics.ActiveConnections.Load(),
		"auth_success_total":   g.metrics.AuthSuccessTotal.Load(),
		"auth_failure_total":   g.metrics.AuthFailureTotal.Load(),
		"messages_received":    g.metrics.MessagesReceived.Load(),
		"configs_pushed_total": g.metrics.ConfigsPushed.Load(),
		"report_queue_dropped": g.metrics.ReportQueueDropped.Load(),
	}
}

func (g *Gateway) Start(ctx context.Context) error {
	for i := 0; i < g.cfg.WorkerCount; i++ {
		g.wg.Add(1)
		go g.reportWorker()
	}
	g.wg.Add(1)
	go g.syncDesiredConfigsLoop()

	settings := server.StartSettings{
		Settings: server.Settings{
			Callbacks: types.Callbacks{
				OnConnecting: g.onConnecting,
			},
		},
		ListenEndpoint: g.cfg.ListenAddr,
		ListenPath:     g.cfg.ListenPath,
	}
	return g.opampSrv.Start(settings)
}

func (g *Gateway) Shutdown(ctx context.Context) error {
	close(g.stopCh)
	err := g.opampSrv.Stop(ctx)
	g.wg.Wait()
	return err
}

func (g *Gateway) onConnecting(request *http.Request) types.ConnectionResponse {
	ip := clientIP(request)
	if !g.limiter.Allow(ip) {
		g.metrics.AuthFailureTotal.Add(1)
		return types.ConnectionResponse{
			Accept:         false,
			HTTPStatusCode: http.StatusTooManyRequests,
		}
	}

	g.mu.RLock()
	active := len(g.conns)
	g.mu.RUnlock()
	if active >= g.cfg.MaxConnections {
		g.metrics.AuthFailureTotal.Add(1)
		return types.ConnectionResponse{
			Accept:         false,
			HTTPStatusCode: http.StatusServiceUnavailable,
		}
	}

	apiKey := extractAPIKey(request)
	if apiKey == "" {
		g.metrics.AuthFailureTotal.Add(1)
		return types.ConnectionResponse{
			Accept:         false,
			HTTPStatusCode: http.StatusUnauthorized,
		}
	}

	authCtx, cancel := context.WithTimeout(request.Context(), 3*time.Second)
	defer cancel()
	identity, err := g.cp.Authenticate(authCtx, apiKey)
	if err != nil {
		g.metrics.AuthFailureTotal.Add(1)
		g.logger.Warn("opamp auth rejected", "remoteIp", ip, "error", err.Error())
		return types.ConnectionResponse{
			Accept:         false,
			HTTPStatusCode: http.StatusUnauthorized,
		}
	}

	g.metrics.AuthSuccessTotal.Add(1)
	return types.ConnectionResponse{
		Accept: true,
		ConnectionCallbacks: types.ConnectionCallbacks{
			OnConnected: func(ctx context.Context, conn types.Connection) {
				g.mu.Lock()
				g.conns[conn] = &agentConnState{
					conn:     conn,
					identity: identity,
				}
				g.mu.Unlock()
				g.metrics.ActiveConnections.Add(1)
			},
			OnMessage:         g.onMessage,
			OnConnectionClose: g.onConnectionClose,
		},
	}
}

func (g *Gateway) onConnectionClose(conn types.Connection) {
	g.mu.Lock()
	state, ok := g.conns[conn]
	if ok {
		delete(g.conns, conn)
	}
	g.mu.Unlock()

	if !ok {
		return
	}
	g.metrics.ActiveConnections.Add(-1)

	if state.instanceUID != "" {
		g.enqueueReport(controlplane.StatusReport{
			TenantID:         state.identity.TenantID,
			ApplicationID:    state.identity.ApplicationID,
			EnvironmentID:    state.identity.EnvironmentID,
			InstanceUID:      state.instanceUID,
			AgentType:        state.agentType,
			AgentName:        state.agentName,
			ConnectionStatus: "OFFLINE",
		})
	}
}

func (g *Gateway) onMessage(ctx context.Context, conn types.Connection, msg *protobufs.AgentToServer) *protobufs.ServerToAgent {
	g.metrics.MessagesReceived.Add(1)

	g.mu.RLock()
	state, ok := g.conns[conn]
	g.mu.RUnlock()
	if !ok {
		return &protobufs.ServerToAgent{
			ErrorResponse: &protobufs.ServerErrorResponse{
				Type:         protobufs.ServerErrorResponseType_ServerErrorResponseType_Unavailable,
				ErrorMessage: "unauthenticated connection",
			},
		}
	}

	uid := formatInstanceUID(msg.InstanceUid)
	if uid == "" {
		return &protobufs.ServerToAgent{
			ErrorResponse: &protobufs.ServerErrorResponse{
				Type:         protobufs.ServerErrorResponseType_ServerErrorResponseType_BadRequest,
				ErrorMessage: "missing instance_uid",
			},
		}
	}

	caps := decodeCapabilities(msg.Capabilities)
	acceptsRemote := (msg.Capabilities & uint64(protobufs.AgentCapabilities_AgentCapabilities_AcceptsRemoteConfig)) != 0

	attrs := extractAttributes(msg.AgentDescription)
	agentName := firstNonEmpty(attrs["pulsetrace.agent_name"], attrs["service.name"], state.agentName, "collector-"+uid[:8])
	agentType := detectAgentType(attrs)
	agentVersion := firstNonEmpty(attrs["service.version"], attrs["otelcol.version"], "unknown")
	runtimePlatform := strings.TrimSpace(strings.Join(nonEmptySlice(attrs["os.type"], attrs["host.arch"]), "/"))
	hostName := firstNonEmpty(attrs["host.name"], attrs["k8s.node.name"])
	serviceIdentity := firstNonEmpty(attrs["service.name"], state.identity.ServiceName, agentName)

	healthStatus := "UNKNOWN"
	healthDetail := ""
	if msg.Health != nil {
		if msg.Health.Healthy {
			healthStatus = "HEALTHY"
		} else {
			healthStatus = "UNHEALTHY"
		}
		healthDetail = msg.Health.LastError
	}

	effectiveYAML, effectiveHash := extractEffectiveConfig(msg.EffectiveConfig)
	cfgStatus := ""
	lastCfgErr := ""
	if msg.RemoteConfigStatus != nil {
		switch msg.RemoteConfigStatus.Status {
		case protobufs.RemoteConfigStatuses_RemoteConfigStatuses_APPLIED:
			cfgStatus = "APPLIED"
		case protobufs.RemoteConfigStatuses_RemoteConfigStatuses_APPLYING:
			cfgStatus = "APPLYING"
		case protobufs.RemoteConfigStatuses_RemoteConfigStatuses_FAILED:
			cfgStatus = "FAILED"
			lastCfgErr = msg.RemoteConfigStatus.ErrorMessage
		case protobufs.RemoteConfigStatuses_RemoteConfigStatuses_UNSET:
			cfgStatus = "UNSET"
		}
	}

	g.mu.Lock()
	state.instanceUID = uid
	state.agentType = agentType
	state.agentName = agentName
	state.acceptsRemoteCfg = acceptsRemote
	if effectiveHash != "" && cfgStatus != "FAILED" {
		state.lastEffectiveHash = effectiveHash
	}
	if cfgStatus != "" {
		state.lastConfigStatus = cfgStatus
	}
	cacheKey := state.identity.TenantID + ":" + uid
	desired, hasDesired := g.desiredByID[cacheKey]
	g.mu.Unlock()

	g.enqueueReport(controlplane.StatusReport{
		TenantID:            state.identity.TenantID,
		ApplicationID:       state.identity.ApplicationID,
		EnvironmentID:       state.identity.EnvironmentID,
		InstanceUID:         uid,
		AgentType:           agentType,
		AgentName:           agentName,
		ServiceIdentity:     serviceIdentity,
		AgentVersion:        agentVersion,
		RuntimePlatform:     runtimePlatform,
		HostName:            hostName,
		ConnectionStatus:    "CONNECTED",
		Capabilities:        caps,
		HealthStatus:        healthStatus,
		HealthDetail:        healthDetail,
		EffectiveConfigYAML: effectiveYAML,
		EffectiveConfigHash: effectiveHash,
		ConfigStatus:        cfgStatus,
		LastConfigError:     lastCfgErr,
	})

	resp := &protobufs.ServerToAgent{
		InstanceUid: msg.InstanceUid,
		Capabilities: uint64(
			protobufs.ServerCapabilities_ServerCapabilities_AcceptsStatus |
				protobufs.ServerCapabilities_ServerCapabilities_OffersRemoteConfig |
				protobufs.ServerCapabilities_ServerCapabilities_AcceptsEffectiveConfig |
				protobufs.ServerCapabilities_ServerCapabilities_AcceptsConnectionSettingsRequest,
		),
	}

	if acceptsRemote && hasDesired && desired.DesiredConfigYAML != "" && desired.DesiredConfigHash != "" {
		if desired.DesiredConfigHash != state.lastPushedHash {
			resp.RemoteConfig = buildRemoteConfig(desired.DesiredConfigYAML, desired.DesiredConfigHash)
			g.mu.Lock()
			state.lastPushedHash = desired.DesiredConfigHash
			g.mu.Unlock()
			g.metrics.ConfigsPushed.Add(1)
		}
	}

	return resp
}

func (g *Gateway) enqueueReport(report controlplane.StatusReport) {
	select {
	case g.reportCh <- report:
	default:
		g.metrics.ReportQueueDropped.Add(1)
	}
}

func (g *Gateway) reportWorker() {
	defer g.wg.Done()
	for {
		select {
		case <-g.stopCh:
			return
		case report := <-g.reportCh:
			ctx, cancel := context.WithTimeout(context.Background(), 4*time.Second)
			desired, err := g.cp.ReportStatus(ctx, report)
			cancel()
			if err != nil {
				g.logger.Warn("control-plane status report failed", "instanceUid", report.InstanceUID, "error", err.Error())
				continue
			}
			if desired.DesiredConfigHash != "" && desired.DesiredConfigYAML != "" {
				cacheKey := report.TenantID + ":" + report.InstanceUID
				g.mu.Lock()
				g.desiredByID[cacheKey] = desired
				g.mu.Unlock()
			}
		}
	}
}

func (g *Gateway) syncDesiredConfigsLoop() {
	defer g.wg.Done()
	ticker := time.NewTicker(g.cfg.SyncInterval)
	defer ticker.Stop()

	for {
		select {
		case <-g.stopCh:
			return
		case <-ticker.C:
			g.mu.RLock()
			snapshot := make([]*agentConnState, 0, len(g.conns))
			for _, st := range g.conns {
				if st.instanceUID != "" && st.acceptsRemoteCfg {
					snapshot = append(snapshot, st)
				}
			}
			g.mu.RUnlock()

			for _, st := range snapshot {
				ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
				desired, err := g.cp.GetDesiredConfig(ctx, st.identity.TenantID, st.instanceUID)
				cancel()
				if err != nil {
					continue
				}
				cacheKey := st.identity.TenantID + ":" + st.instanceUID
				g.mu.Lock()
				g.desiredByID[cacheKey] = desired
				needsPush := desired.DesiredConfigYAML != "" && desired.DesiredConfigHash != "" && desired.DesiredConfigHash != st.lastPushedHash
				if needsPush {
					st.lastPushedHash = desired.DesiredConfigHash
				}
				g.mu.Unlock()

				if needsPush {
					pushCtx, pushCancel := context.WithTimeout(context.Background(), 3*time.Second)
					err := st.conn.Send(pushCtx, &protobufs.ServerToAgent{
						RemoteConfig: buildRemoteConfig(desired.DesiredConfigYAML, desired.DesiredConfigHash),
					})
					pushCancel()
					if err != nil {
						g.logger.Warn("failed to push remote config", "instanceUid", st.instanceUID, "error", err.Error())
						g.mu.Lock()
						st.lastPushedHash = ""
						g.mu.Unlock()
					} else {
						g.metrics.ConfigsPushed.Add(1)
					}
				}
			}
		}
	}
}

func buildRemoteConfig(yaml string, hash string) *protobufs.AgentRemoteConfig {
	return &protobufs.AgentRemoteConfig{
		Config: &protobufs.AgentConfigMap{
			ConfigMap: map[string]*protobufs.AgentConfigFile{
				"": {
					Body:        []byte(yaml),
					ContentType: "text/yaml",
				},
			},
		},
		ConfigHash: []byte(hash),
	}
}

func extractAPIKey(r *http.Request) string {
	if key := strings.TrimSpace(r.Header.Get("X-APM-API-Key")); key != "" {
		return key
	}
	authz := strings.TrimSpace(r.Header.Get("Authorization"))
	if len(authz) > 7 && strings.EqualFold(authz[:7], "Bearer ") {
		return strings.TrimSpace(authz[7:])
	}
	return ""
}

func clientIP(r *http.Request) string {
	host, _, err := net.SplitHostPort(strings.TrimSpace(r.RemoteAddr))
	if err == nil && host != "" {
		return host
	}
	return strings.TrimSpace(r.RemoteAddr)
}

func formatInstanceUID(raw []byte) string {
	if len(raw) == 0 {
		return ""
	}
	if len(raw) == 16 {
		return fmt.Sprintf("%x-%x-%x-%x-%x", raw[0:4], raw[4:6], raw[6:8], raw[8:10], raw[10:16])
	}
	return hex.EncodeToString(raw)
}

func extractAttributes(desc *protobufs.AgentDescription) map[string]string {
	out := make(map[string]string)
	if desc == nil {
		return out
	}
	for _, kv := range desc.IdentifyingAttributes {
		if kv != nil && kv.Value != nil {
			out[kv.Key] = kv.Value.GetStringValue()
		}
	}
	for _, kv := range desc.NonIdentifyingAttributes {
		if kv != nil && kv.Value != nil {
			if _, exists := out[kv.Key]; !exists {
				out[kv.Key] = kv.Value.GetStringValue()
			}
		}
	}
	return out
}

func detectAgentType(attrs map[string]string) string {
	explicit := strings.ToUpper(strings.TrimSpace(attrs["pulsetrace.agent_type"]))
	switch explicit {
	case "OTEL_COLLECTOR", "OTEL_SUPERVISOR", "OBI_SIDECAR":
		return explicit
	}
	svc := strings.ToLower(attrs["service.name"])
	if strings.Contains(svc, "obi") || strings.Contains(svc, "ebpf") {
		return "OBI_SIDECAR"
	}
	if strings.Contains(svc, "supervisor") {
		return "OTEL_SUPERVISOR"
	}
	return "OTEL_COLLECTOR"
}

func decodeCapabilities(mask uint64) map[string]any {
	return map[string]any{
		"rawBitmask":             mask,
		"reportsStatus":          (mask & uint64(protobufs.AgentCapabilities_AgentCapabilities_ReportsStatus)) != 0,
		"acceptsRemoteConfig":    (mask & uint64(protobufs.AgentCapabilities_AgentCapabilities_AcceptsRemoteConfig)) != 0,
		"reportsEffectiveConfig": (mask & uint64(protobufs.AgentCapabilities_AgentCapabilities_ReportsEffectiveConfig)) != 0,
		"reportsHealth":          (mask & uint64(protobufs.AgentCapabilities_AgentCapabilities_ReportsHealth)) != 0,
		"reportsOwnMetrics":      (mask & uint64(protobufs.AgentCapabilities_AgentCapabilities_ReportsOwnMetrics)) != 0,
		"reportsOwnLogs":         (mask & uint64(protobufs.AgentCapabilities_AgentCapabilities_ReportsOwnLogs)) != 0,
		"reportsOwnTraces":       (mask & uint64(protobufs.AgentCapabilities_AgentCapabilities_ReportsOwnTraces)) != 0,
		"acceptsRestartCommand":  (mask & uint64(protobufs.AgentCapabilities_AgentCapabilities_AcceptsRestartCommand)) != 0,
	}
}

func extractEffectiveConfig(ec *protobufs.EffectiveConfig) (string, string) {
	if ec == nil || ec.ConfigMap == nil || len(ec.ConfigMap.ConfigMap) == 0 {
		return "", ""
	}
	if file, ok := ec.ConfigMap.ConfigMap[""]; ok && file != nil && len(file.Body) > 0 {
		sum := sha256.Sum256(file.Body)
		return string(file.Body), hex.EncodeToString(sum[:])
	}
	for _, file := range ec.ConfigMap.ConfigMap {
		if file != nil && len(file.Body) > 0 {
			sum := sha256.Sum256(file.Body)
			return string(file.Body), hex.EncodeToString(sum[:])
		}
	}
	return "", ""
}

func firstNonEmpty(vals ...string) string {
	for _, v := range vals {
		if strings.TrimSpace(v) != "" {
			return strings.TrimSpace(v)
		}
	}
	return ""
}

func nonEmptySlice(vals ...string) []string {
	var out []string
	for _, v := range vals {
		if strings.TrimSpace(v) != "" {
			out = append(out, strings.TrimSpace(v))
		}
	}
	return out
}

type slogOpampAdapter struct {
	logger *slog.Logger
}

func (l *slogOpampAdapter) Debugf(_ context.Context, format string, v ...any) {
	l.logger.Debug(fmt.Sprintf(format, v...))
}

func (l *slogOpampAdapter) Errorf(_ context.Context, format string, v ...any) {
	l.logger.Error(fmt.Sprintf(format, v...))
}
