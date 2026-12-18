package controlplane

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"strings"
	"sync"
	"time"
)

const internalSecretHeader = "X-PulseTrace-Internal-Secret"

var ErrUnauthorized = errors.New("unauthorized")

type AuthIdentity struct {
	TenantID        string `json:"tenantId"`
	ApplicationID   string `json:"applicationId,omitempty"`
	EnvironmentID   string `json:"environmentId,omitempty"`
	EnvironmentName string `json:"environmentName,omitempty"`
	ServiceName     string `json:"serviceName,omitempty"`
}

type StatusReport struct {
	TenantID            string         `json:"tenantId"`
	ApplicationID       string         `json:"applicationId,omitempty"`
	EnvironmentID       string         `json:"environmentId,omitempty"`
	InstanceUID         string         `json:"instanceUid"`
	AgentType           string         `json:"agentType"`
	AgentName           string         `json:"agentName"`
	ServiceIdentity     string         `json:"serviceIdentity,omitempty"`
	AgentVersion        string         `json:"agentVersion,omitempty"`
	RuntimePlatform     string         `json:"runtimePlatform,omitempty"`
	HostName            string         `json:"hostName,omitempty"`
	ConnectionStatus    string         `json:"connectionStatus"`
	Capabilities        map[string]any `json:"capabilities,omitempty"`
	HealthStatus        string         `json:"healthStatus,omitempty"`
	HealthDetail        string         `json:"healthDetail,omitempty"`
	EffectiveConfigYAML string         `json:"effectiveConfigYaml,omitempty"`
	EffectiveConfigHash string         `json:"effectiveConfigHash,omitempty"`
	ConfigStatus        string         `json:"configStatus,omitempty"`
	LastConfigError     string         `json:"lastConfigError,omitempty"`
}

type DesiredConfig struct {
	ID                string `json:"id"`
	TenantID          string `json:"tenantId"`
	InstanceUID       string `json:"instanceUid"`
	DesiredConfigYAML string `json:"desiredConfigYaml"`
	DesiredConfigHash string `json:"desiredConfigHash"`
	ConfigStatus      string `json:"configStatus"`
}

type cachedAuth struct {
	identity  AuthIdentity
	expiresAt time.Time
}

type Client struct {
	baseURL        string
	internalSecret string
	httpClient     *http.Client

	authMu    sync.RWMutex
	authCache map[string]cachedAuth
	authTTL   time.Duration
}

func NewClient(baseURL string, internalSecret string, timeout time.Duration) *Client {
	if timeout <= 0 {
		timeout = 5 * time.Second
	}
	return &Client{
		baseURL:        strings.TrimRight(baseURL, "/"),
		internalSecret: internalSecret,
		httpClient: &http.Client{
			Timeout: timeout,
		},
		authCache: make(map[string]cachedAuth),
		authTTL:   30 * time.Second,
	}
}

func (c *Client) Authenticate(ctx context.Context, apiKey string) (AuthIdentity, error) {
	if strings.TrimSpace(c.internalSecret) == "" {
		return AuthIdentity{}, fmt.Errorf("internal auth secret not configured")
	}
	trimmed := strings.TrimSpace(apiKey)
	if trimmed == "" {
		return AuthIdentity{}, ErrUnauthorized
	}

	keyHash := hashKey(trimmed)
	now := time.Now()
	c.authMu.RLock()
	if cached, ok := c.authCache[keyHash]; ok && now.Before(cached.expiresAt) {
		c.authMu.RUnlock()
		return cached.identity, nil
	}
	c.authMu.RUnlock()

	payload, _ := json.Marshal(map[string]string{"apiKey": trimmed})
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, c.baseURL+"/api/v1/internal/opamp/authenticate", bytes.NewReader(payload))
	if err != nil {
		return AuthIdentity{}, err
	}
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set(internalSecretHeader, c.internalSecret)

	resp, err := c.httpClient.Do(req)
	if err != nil {
		return AuthIdentity{}, err
	}
	defer resp.Body.Close()

	if resp.StatusCode == http.StatusUnauthorized || resp.StatusCode == http.StatusForbidden {
		return AuthIdentity{}, ErrUnauthorized
	}
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return AuthIdentity{}, fmt.Errorf("control-plane auth returned status %d", resp.StatusCode)
	}

	var identity AuthIdentity
	if err := json.NewDecoder(io.LimitReader(resp.Body, 64*1024)).Decode(&identity); err != nil {
		return AuthIdentity{}, err
	}
	if identity.TenantID == "" {
		return AuthIdentity{}, ErrUnauthorized
	}

	c.authMu.Lock()
	if len(c.authCache) > 4096 {
		for k, v := range c.authCache {
			if now.After(v.expiresAt) {
				delete(c.authCache, k)
			}
		}
	}
	c.authCache[keyHash] = cachedAuth{
		identity:  identity,
		expiresAt: now.Add(c.authTTL),
	}
	c.authMu.Unlock()

	return identity, nil
}

func (c *Client) ReportStatus(ctx context.Context, report StatusReport) (DesiredConfig, error) {
	payload, err := json.Marshal(report)
	if err != nil {
		return DesiredConfig{}, err
	}
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, c.baseURL+"/api/v1/internal/opamp/agents/report", bytes.NewReader(payload))
	if err != nil {
		return DesiredConfig{}, err
	}
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set(internalSecretHeader, c.internalSecret)

	resp, err := c.httpClient.Do(req)
	if err != nil {
		return DesiredConfig{}, err
	}
	defer resp.Body.Close()
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return DesiredConfig{}, fmt.Errorf("report status returned %d", resp.StatusCode)
	}
	var desired DesiredConfig
	if err := json.NewDecoder(io.LimitReader(resp.Body, 256*1024)).Decode(&desired); err != nil {
		return DesiredConfig{}, err
	}
	return desired, nil
}

func (c *Client) GetDesiredConfig(ctx context.Context, tenantID, instanceUID string) (DesiredConfig, error) {
	url := fmt.Sprintf("%s/api/v1/internal/opamp/agents/%s/%s/desired-config", c.baseURL, tenantID, instanceUID)
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, url, nil)
	if err != nil {
		return DesiredConfig{}, err
	}
	req.Header.Set(internalSecretHeader, c.internalSecret)

	resp, err := c.httpClient.Do(req)
	if err != nil {
		return DesiredConfig{}, err
	}
	defer resp.Body.Close()
	if resp.StatusCode < 200 || resp.StatusCode >= 300 {
		return DesiredConfig{}, fmt.Errorf("desired-config returned %d", resp.StatusCode)
	}
	var desired DesiredConfig
	if err := json.NewDecoder(io.LimitReader(resp.Body, 256*1024)).Decode(&desired); err != nil {
		return DesiredConfig{}, err
	}
	return desired, nil
}

func hashKey(raw string) string {
	sum := sha256.Sum256([]byte(raw))
	return hex.EncodeToString(sum[:])
}
