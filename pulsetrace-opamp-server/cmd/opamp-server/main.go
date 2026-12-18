package main

import (
	"context"
	"fmt"
	"log/slog"
	"net/http"
	"os"
	"os/signal"
	"strconv"
	"syscall"
	"time"

	"github.com/shivam2894/pulsetrace/pulsetrace-opamp-server/internal/auth"
	"github.com/shivam2894/pulsetrace/pulsetrace-opamp-server/internal/controlplane"
	"github.com/shivam2894/pulsetrace/pulsetrace-opamp-server/internal/opamp"
)

func main() {
	logger := slog.New(slog.NewJSONHandler(os.Stdout, &slog.HandlerOptions{Level: slog.LevelInfo}))

	listenAddr := envOrDefault("OPAMP_LISTEN_ADDR", "0.0.0.0:4320")
	listenPath := envOrDefault("OPAMP_LISTEN_PATH", "/v1/opamp")
	healthAddr := envOrDefault("OPAMP_HEALTH_ADDR", "0.0.0.0:4321")
	cpURL := envOrDefault("CONTROL_PLANE_URL", "http://localhost:8080")
	internalSecret := os.Getenv("PULSETRACE_INTERNAL_AUTH_SECRET")
	maxConns := envIntOrDefault("OPAMP_MAX_CONNECTIONS", 2000)
	authRpm := envIntOrDefault("OPAMP_AUTH_RPM_PER_IP", 120)
	syncSeconds := envIntOrDefault("OPAMP_SYNC_INTERVAL_SECONDS", 5)

	if internalSecret == "" {
		logger.Warn("PULSETRACE_INTERNAL_AUTH_SECRET is not set; OpAMP agent authentication will fail closed")
	}

	cpClient := controlplane.NewClient(cpURL, internalSecret, 5*time.Second)
	limiter := auth.NewIPRateLimiter(authRpm, 10000, 10*time.Minute)
	gateway := opamp.NewGateway(opamp.Config{
		ListenAddr:     listenAddr,
		ListenPath:     listenPath,
		MaxConnections: maxConns,
		SyncInterval:   time.Duration(syncSeconds) * time.Second,
		WorkerCount:    4,
	}, logger, cpClient, limiter)

	if err := gateway.Start(context.Background()); err != nil {
		logger.Error("failed to start OpAMP server", "error", err)
		os.Exit(1)
	}
	logger.Info("pulsetrace-opamp-server started", "listenAddr", listenAddr, "listenPath", listenPath, "healthAddr", healthAddr)

	mux := http.NewServeMux()
	mux.HandleFunc("/healthz", func(w http.ResponseWriter, _ *http.Request) {
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write([]byte("ok\n"))
	})
	mux.HandleFunc("/readyz", func(w http.ResponseWriter, _ *http.Request) {
		w.WriteHeader(http.StatusOK)
		_, _ = w.Write([]byte("ready\n"))
	})
	mux.HandleFunc("/metrics", func(w http.ResponseWriter, _ *http.Request) {
		m := gateway.MetricsSnapshot()
		w.Header().Set("Content-Type", "text/plain; version=0.0.4")
		_, _ = fmt.Fprintf(w,
			"# TYPE pulsetrace_opamp_active_connections gauge\npulsetrace_opamp_active_connections %d\n"+
				"# TYPE pulsetrace_opamp_auth_success_total counter\npulsetrace_opamp_auth_success_total %d\n"+
				"# TYPE pulsetrace_opamp_auth_failure_total counter\npulsetrace_opamp_auth_failure_total %d\n"+
				"# TYPE pulsetrace_opamp_messages_received_total counter\npulsetrace_opamp_messages_received_total %d\n"+
				"# TYPE pulsetrace_opamp_configs_pushed_total counter\npulsetrace_opamp_configs_pushed_total %d\n"+
				"# TYPE pulsetrace_opamp_report_queue_dropped_total counter\npulsetrace_opamp_report_queue_dropped_total %d\n",
			m["active_connections"],
			m["auth_success_total"],
			m["auth_failure_total"],
			m["messages_received"],
			m["configs_pushed_total"],
			m["report_queue_dropped"],
		)
	})

	healthSrv := &http.Server{
		Addr:              healthAddr,
		Handler:           mux,
		ReadHeaderTimeout: 5 * time.Second,
	}
	go func() {
		if err := healthSrv.ListenAndServe(); err != nil && err != http.ErrServerClosed {
			logger.Error("health server error", "error", err)
		}
	}()

	sigCh := make(chan os.Signal, 1)
	signal.Notify(sigCh, syscall.SIGINT, syscall.SIGTERM)
	<-sigCh

	logger.Info("shutting down pulsetrace-opamp-server")
	shutdownCtx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	_ = healthSrv.Shutdown(shutdownCtx)
	if err := gateway.Shutdown(shutdownCtx); err != nil {
		logger.Error("graceful shutdown error", "error", err)
	}
}

func envOrDefault(key, def string) string {
	if v := os.Getenv(key); v != "" {
		return v
	}
	return def
}

func envIntOrDefault(key string, def int) int {
	if v := os.Getenv(key); v != "" {
		if n, err := strconv.Atoi(v); err == nil {
			return n
		}
	}
	return def
}
