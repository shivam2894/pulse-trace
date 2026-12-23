#!/usr/bin/env python3
"""Phase 13D-4F: Benchmark correctness, JVM steady-state warmup detection,
interleaved paired statistics, tail-sampling flush verification, independent
RED metrics verification, and automated evidence gates.
"""

from __future__ import annotations

import json
import math
import os
import statistics
from typing import Any, Callable, Dict, List, Optional, Sequence, Tuple

REQUIRED_MIN_ITERATIONS = 5
CPU_OVERHEAD_THRESHOLD_PCT = 2.0
P95_OVERHEAD_THRESHOLD_PCT = 2.0

REQUIRED_RED_ROUTES = ("/api/orders", "/api/orders/slow", "/api/orders/error")
REQUIRED_ARTIFACTS = (
    "environment.json",
    "warmup.json",
    "measurement-plan.json",
    "measurements.json",
    "paired-results.json",
    "assessment.json",
    "tail-sampling-results.json",
    "red-metrics-results.json",
    "telemetry-validation.json",
    "benchmark-summary.md",
)


def _is_finite(v: Any) -> bool:
    return isinstance(v, (int, float)) and not isinstance(v, bool) and math.isfinite(v)


def _rel_spread_pct(values: Sequence[float]) -> Optional[float]:
    if not values or any(not _is_finite(v) for v in values):
        return None
    mean_v = statistics.mean(values)
    if mean_v <= 0:
        return None
    return round(((max(values) - min(values)) / mean_v) * 100.0, 2)


def evaluate_warmup_stability(
    windows: List[Dict[str, Any]],
    min_stable_windows: int = 3,
    max_rel_spread_pct: float = 12.0,
) -> Dict[str, Any]:
    """Check whether the last `min_stable_windows` warmup windows are stable."""
    if len(windows) < min_stable_windows:
        return {"stable": False, "reason": f"only {len(windows)} < {min_stable_windows} windows"}

    tail = windows[-min_stable_windows:]
    for idx, w in enumerate(tail):
        if not w.get("app_healthy", True) or not w.get("db_healthy", True):
            return {"stable": False, "reason": f"unhealthy window in tail[{idx}]"}
        if w.get("failed_requests", 0) > 0:
            return {"stable": False, "reason": f"failed_requests={w.get('failed_requests')} in warmup"}

    cpus = [w.get("app_cpu_pct") for w in tail]
    rps = [w.get("throughput_rps") for w in tail]
    p95s = [w.get("p95_ms") for w in tail]

    cpu_spread = _rel_spread_pct(cpus)
    rps_spread = _rel_spread_pct(rps)
    p95_spread = _rel_spread_pct(p95s)
    if cpu_spread is None or rps_spread is None or p95_spread is None:
        return {"stable": False, "reason": "non-finite or non-positive warmup metrics"}

    stable = (
        cpu_spread <= max_rel_spread_pct
        and rps_spread <= max_rel_spread_pct
        and p95_spread <= max_rel_spread_pct
    )
    return {
        "stable": stable,
        "cpu_rel_spread_pct": cpu_spread,
        "rps_rel_spread_pct": rps_spread,
        "p95_rel_spread_pct": p95_spread,
        "max_allowed_rel_spread_pct": max_rel_spread_pct,
        "reason": "STABLE" if stable else (
            f"spread exceeded {max_rel_spread_pct}%: cpu={cpu_spread}%, rps={rps_spread}%, p95={p95_spread}%"
        ),
    }


def run_warmup_until_stable(
    window_fn: Callable[[int], Dict[str, Any]],
    min_stable_windows: int = 3,
    max_windows: int = 12,
    max_rel_spread_pct: float = 12.0,
) -> Dict[str, Any]:
    """Execute warmup windows until `min_stable_windows` consecutive stable windows or timeout."""
    windows: List[Dict[str, Any]] = []
    last_eval: Dict[str, Any] = {"stable": False, "reason": "no windows executed"}
    for idx in range(1, max_windows + 1):
        w = dict(window_fn(idx))
        w["window_index"] = idx
        w["is_warmup"] = True
        windows.append(w)
        last_eval = evaluate_warmup_stability(
            windows, min_stable_windows=min_stable_windows, max_rel_spread_pct=max_rel_spread_pct
        )
        if last_eval["stable"]:
            return {
                "warmup_ok": True,
                "disposition": "STABLE",
                "windows_executed": len(windows),
                "min_stable_windows": min_stable_windows,
                "max_windows": max_windows,
                "stability": last_eval,
                "windows": windows,
            }
    return {
        "warmup_ok": False,
        "disposition": "TIMEOUT_UNSTABLE",
        "windows_executed": len(windows),
        "min_stable_windows": min_stable_windows,
        "max_windows": max_windows,
        "stability": last_eval,
        "windows": windows,
    }


def build_interleaved_plan(
    obi_profiles: Sequence[str],
    iterations: int = REQUIRED_MIN_ITERATIONS,
) -> List[Dict[str, Any]]:
    """Build a balanced interleaved measurement plan pairing every OBI run with a block baseline."""
    plan: List[Dict[str, Any]] = []
    for block_idx in range(1, iterations + 1):
        # Alternate profile order across blocks to balance temporal drift
        ordered_profs = list(obi_profiles) if (block_idx % 2 == 1) else list(reversed(obi_profiles))
        if block_idx % 2 == 1:
            plan.append({"block": block_idx, "pair_id": f"block_{block_idx}", "profile": "baseline", "has_obi": False, "iteration": block_idx})
            for p in ordered_profs:
                plan.append({"block": block_idx, "pair_id": f"block_{block_idx}", "profile": p, "has_obi": True, "iteration": block_idx})
        else:
            for p in ordered_profs:
                plan.append({"block": block_idx, "pair_id": f"block_{block_idx}", "profile": p, "has_obi": True, "iteration": block_idx})
            plan.append({"block": block_idx, "pair_id": f"block_{block_idx}", "profile": "baseline", "has_obi": False, "iteration": block_idx})
    return plan


def validate_measurement_record(rec: Dict[str, Any], min_samples: int = 5) -> Tuple[bool, List[str]]:
    reasons: List[str] = []
    if rec.get("is_warmup") is True:
        reasons.append("warmup_contaminated")
    for req_field in ("profile", "iteration", "pair_id", "total_cpu_pct", "p95_ms", "throughput_rps"):
        if req_field not in rec or rec[req_field] is None:
            reasons.append(f"missing_{req_field}")
    if rec.get("failed_requests", 0) != 0:
        reasons.append(f"failed_requests={rec.get('failed_requests')}")
    if rec.get("sample_count", 0) < min_samples:
        reasons.append(f"sample_count={rec.get('sample_count', 0)} < {min_samples}")
    if rec.get("sampling_errors"):
        reasons.append(f"sampling_errors={len(rec['sampling_errors'])}")
    for num_k in ("total_cpu_pct", "p50_ms", "p95_ms", "p99_ms", "throughput_rps"):
        v = rec.get(num_k)
        if not _is_finite(v) or v <= 0:
            reasons.append(f"invalid_{num_k}={v!r}")
    return len(reasons) == 0, reasons


def _stats_summary(vals: List[float]) -> Dict[str, Any]:
    if not vals:
        return {"n": 0, "mean": None, "median": None, "stdev": None, "cv_pct": None, "min": None, "max": None, "ci95_half_width": None}
    mean_v = statistics.mean(vals)
    stdev_v = statistics.stdev(vals) if len(vals) > 1 else 0.0
    cv_v = round((stdev_v / abs(mean_v)) * 100.0, 2) if mean_v != 0 else None
    ci_hw = round(1.96 * (stdev_v / math.sqrt(len(vals))), 3) if len(vals) > 1 else None
    return {
        "n": len(vals),
        "mean": round(mean_v, 3),
        "median": round(statistics.median(vals), 3),
        "stdev": round(stdev_v, 3),
        "cv_pct": cv_v,
        "min": round(min(vals), 3),
        "max": round(max(vals), 3),
        "ci95_half_width": ci_hw,
    }


def compute_paired_overhead(
    measurements: List[Dict[str, Any]],
    obi_profiles: Sequence[str],
    min_valid_pairs: int = REQUIRED_MIN_ITERATIONS,
    min_samples: int = 5,
) -> Dict[str, Any]:
    """Compute paired overhead strictly per `pair_id` within matching hardware."""
    baselines_by_pair: Dict[str, Dict[str, Any]] = {}
    rejected_records: List[Dict[str, Any]] = []

    for m in measurements:
        if m.get("profile") == "baseline":
            ok, reasons = validate_measurement_record(m, min_samples=min_samples)
            if ok:
                baselines_by_pair[m["pair_id"]] = m
            else:
                rejected_records.append({"profile": "baseline", "pair_id": m.get("pair_id"), "reasons": reasons})

    paired_by_profile: Dict[str, Any] = {}
    for prof in obi_profiles:
        valid_pairs: List[Dict[str, Any]] = []
        prof_rejected: List[Dict[str, Any]] = []
        prof_runs = [m for m in measurements if m.get("profile") == prof]
        for m in prof_runs:
            ok, reasons = validate_measurement_record(m, min_samples=min_samples)
            pid = m.get("pair_id")
            if not ok:
                prof_rejected.append({"pair_id": pid, "reasons": reasons})
                continue
            base = baselines_by_pair.get(pid)
            if not base:
                prof_rejected.append({"pair_id": pid, "reasons": [f"missing_valid_baseline_for_{pid}"]})
                continue
            if m.get("runner_id") and base.get("runner_id") and m["runner_id"] != base["runner_id"]:
                prof_rejected.append({"pair_id": pid, "reasons": ["hardware_mismatch"]})
                continue
            cpu_ov = round(((m["total_cpu_pct"] - base["total_cpu_pct"]) / base["total_cpu_pct"]) * 100.0, 2)
            p50_ov = round(((m["p50_ms"] - base["p50_ms"]) / base["p50_ms"]) * 100.0, 2)
            p95_ov = round(((m["p95_ms"] - base["p95_ms"]) / base["p95_ms"]) * 100.0, 2)
            p99_ov = round(((m["p99_ms"] - base["p99_ms"]) / base["p99_ms"]) * 100.0, 2)
            rps_dt = round(((m["throughput_rps"] - base["throughput_rps"]) / base["throughput_rps"]) * 100.0, 2)
            valid_pairs.append({
                "pair_id": pid,
                "baseline_cpu_pct": base["total_cpu_pct"],
                "obi_total_cpu_pct": m["total_cpu_pct"],
                "obi_only_cpu_pct": m.get("obi_cpu_pct", 0.0),
                "cpu_overhead_pct": cpu_ov,
                "baseline_p95_ms": base["p95_ms"],
                "obi_p95_ms": m["p95_ms"],
                "p50_overhead_pct": p50_ov,
                "p95_overhead_pct": p95_ov,
                "p99_overhead_pct": p99_ov,
                "throughput_delta_pct": rps_dt,
            })

        sufficient = len(valid_pairs) >= min_valid_pairs
        paired_by_profile[prof] = {
            "valid_pairs_count": len(valid_pairs),
            "rejected_pairs_count": len(prof_rejected),
            "min_required_pairs": min_valid_pairs,
            "sufficient_pairs": sufficient,
            "rejected_pairs": prof_rejected,
            "pairs": valid_pairs,
            "cpu_overhead_pct": _stats_summary([p["cpu_overhead_pct"] for p in valid_pairs]) if sufficient else _stats_summary([]),
            "p50_overhead_pct": _stats_summary([p["p50_overhead_pct"] for p in valid_pairs]) if sufficient else _stats_summary([]),
            "p95_overhead_pct": _stats_summary([p["p95_overhead_pct"] for p in valid_pairs]) if sufficient else _stats_summary([]),
            "p99_overhead_pct": _stats_summary([p["p99_overhead_pct"] for p in valid_pairs]) if sufficient else _stats_summary([]),
            "throughput_delta_pct": _stats_summary([p["throughput_delta_pct"] for p in valid_pairs]) if sufficient else _stats_summary([]),
        }

    return {"rejected_baselines": rejected_records, "profiles": paired_by_profile}


def validate_tail_sampling_telemetry(
    tel_path: str,
    expect_error_traces: bool = True,
    expect_slow_traces: bool = True,
    slow_threshold_ns: int = 450_000_000,
    is_head_sampled: bool = False,
) -> Dict[str, Any]:
    """Verify Collector tail-sampling delivery, error/slow trace retention, and parent/child integrity."""
    if not os.path.exists(tel_path):
        return {"tail_sampling_ok": False, "reason": f"Missing telemetry file {tel_path}", "total_spans": 0}

    malformed = 0
    total_spans = 0
    error_spans = 0
    slow_spans = 0
    normal_spans = 0
    parented_spans = 0
    trace_ids = set()
    error_trace_ids = set()
    slow_trace_ids = set()
    services = set()

    with open(tel_path, encoding="utf-8") as fp:
        for raw in fp:
            line = raw.strip()
            if not line:
                continue
            try:
                obj = json.loads(line)
            except Exception:
                malformed += 1
                continue
            for rs in obj.get("resourceSpans", []):
                svc = next(
                    (a.get("value", {}).get("stringValue", "") for a in rs.get("resource", {}).get("attributes", []) if a.get("key") == "service.name"),
                    "",
                )
                if svc:
                    services.add(svc)
                for ss in rs.get("scopeSpans", []):
                    for sp in ss.get("spans", []):
                        total_spans += 1
                        tid = sp.get("traceId", "")
                        if tid:
                            trace_ids.add(tid)
                        if sp.get("parentSpanId"):
                            parented_spans += 1
                        is_err = sp.get("status", {}).get("code") == 2
                        for attr in sp.get("attributes", []):
                            if attr.get("key") == "http.response.status_code":
                                sc = attr.get("value", {}).get("intValue") or attr.get("value", {}).get("stringValue")
                                if sc is not None and int(sc) >= 500:
                                    is_err = True
                        dur = int(sp.get("endTimeUnixNano", 0)) - int(sp.get("startTimeUnixNano", 0))
                        is_slow = dur >= slow_threshold_ns
                        if is_err:
                            error_spans += 1
                            if tid:
                                error_trace_ids.add(tid)
                        if is_slow:
                            slow_spans += 1
                            if tid:
                                slow_trace_ids.add(tid)
                        if not is_err and not is_slow:
                            normal_spans += 1

    reasons: List[str] = []
    if malformed > 0:
        reasons.append(f"malformed_json_lines={malformed}")
    if total_spans == 0:
        reasons.append("zero_spans_retained")
    if expect_error_traces and not is_head_sampled and error_spans == 0:
        reasons.append("missing_error_traces")
    if expect_slow_traces and not is_head_sampled and slow_spans == 0:
        reasons.append("missing_slow_traces")

    return {
        "tail_sampling_ok": len(reasons) == 0,
        "is_head_sampled": is_head_sampled,
        "malformed_json_lines": malformed,
        "total_spans": total_spans,
        "unique_trace_ids": len(trace_ids),
        "error_spans": error_spans,
        "error_trace_ids": len(error_trace_ids),
        "slow_spans": slow_spans,
        "slow_trace_ids": len(slow_trace_ids),
        "normal_spans": normal_spans,
        "parented_spans": parented_spans,
        "services": sorted(services),
        "reason": "OK" if not reasons else "; ".join(reasons),
    }


def validate_red_metrics(
    tel_path: str,
    required_routes: Sequence[str] = REQUIRED_RED_ROUTES,
    require_error_status: bool = True,
) -> Dict[str, Any]:
    """Validate RED metrics (Rate, Errors, Duration) and dimensions independently of trace sampling."""
    if not os.path.exists(tel_path):
        return {"red_metrics_ok": False, "reason": f"Missing telemetry file {tel_path}"}

    malformed = 0
    metric_records = 0
    data_points = 0
    seen_metrics = set()
    seen_routes = set()
    seen_methods = set()
    seen_statuses = set()
    services = set()

    with open(tel_path, encoding="utf-8") as fp:
        for raw in fp:
            line = raw.strip()
            if not line:
                continue
            try:
                obj = json.loads(line)
            except Exception:
                malformed += 1
                continue
            for rm in obj.get("resourceMetrics", []):
                svc = next(
                    (a.get("value", {}).get("stringValue", "") for a in rm.get("resource", {}).get("attributes", []) if a.get("key") == "service.name"),
                    "",
                )
                if svc:
                    services.add(svc)
                for sm in rm.get("scopeMetrics", []):
                    for m in sm.get("metrics", []):
                        metric_records += 1
                        mname = m.get("name", "")
                        if mname:
                            seen_metrics.add(mname)
                        for kind in ("histogram", "sum", "gauge", "exponentialHistogram", "summary"):
                            if kind in m and isinstance(m[kind], dict):
                                dps = m[kind].get("dataPoints", [])
                                data_points += len(dps)
                                for dp in dps:
                                    for attr in dp.get("attributes", []):
                                        k = attr.get("key")
                                        val = attr.get("value", {}).get("stringValue")
                                        if val is None and "intValue" in attr.get("value", {}):
                                            val = str(attr["value"]["intValue"])
                                        if k == "http.route" and val:
                                            seen_routes.add(val)
                                        elif k == "http.request.method" and val:
                                            seen_methods.add(val)
                                        elif k == "http.response.status_code" and val:
                                            seen_statuses.add(int(val))

    reasons: List[str] = []
    if malformed > 0:
        reasons.append(f"malformed_json_lines={malformed}")
    if "http.server.request.duration" not in seen_metrics:
        reasons.append("missing http.server.request.duration")
    if data_points == 0:
        reasons.append("zero_metric_datapoints")
    missing_routes = [r for r in required_routes if r not in seen_routes]
    if missing_routes:
        reasons.append(f"missing_routes={missing_routes}")
    if require_error_status and not any(s >= 500 for s in seen_statuses):
        reasons.append("missing_5xx_status_dimension")

    return {
        "red_metrics_ok": len(reasons) == 0,
        "malformed_json_lines": malformed,
        "metric_records": metric_records,
        "data_points": data_points,
        "metric_series": sorted(seen_metrics),
        "services": sorted(services),
        "observed_routes": sorted(seen_routes),
        "observed_methods": sorted(seen_methods),
        "observed_statuses": sorted(seen_statuses),
        "missing_routes": missing_routes,
        "reason": "OK" if not reasons else "; ".join(reasons),
    }


def assess_realistic_benchmark(
    warmup: Dict[str, Any],
    paired_results: Dict[str, Any],
    tail_sampling_results: Dict[str, Any],
    red_metrics_results: Dict[str, Any],
) -> Dict[str, Any]:
    """Produce separate evidence-validity and performance-acceptance dispositions."""
    evidence_errors: List[str] = []
    if not warmup.get("warmup_ok"):
        evidence_errors.append(f"Warmup failed: {warmup.get('disposition')}")
    for prof, pdata in paired_results.get("profiles", {}).items():
        if not pdata.get("sufficient_pairs"):
            evidence_errors.append(f"{prof}: valid_pairs={pdata.get('valid_pairs_count')} < {pdata.get('min_required_pairs')}")
    for prof, tres in tail_sampling_results.items():
        if not tres.get("tail_sampling_ok"):
            evidence_errors.append(f"tail_sampling[{prof}]: {tres.get('reason')}")
    for prof, rres in red_metrics_results.items():
        if not rres.get("red_metrics_ok"):
            evidence_errors.append(f"red_metrics[{prof}]: {rres.get('reason')}")

    evidence_valid = len(evidence_errors) == 0
    profile_acceptance: Dict[str, Any] = {}
    overall_perf_pass = evidence_valid

    for prof, pdata in paired_results.get("profiles", {}).items():
        if not evidence_valid or not pdata.get("sufficient_pairs"):
            profile_acceptance[prof] = "BLOCKED"
            overall_perf_pass = False
        else:
            cpu_m = pdata["cpu_overhead_pct"]["mean"]
            p95_m = pdata["p95_overhead_pct"]["mean"]
            if cpu_m is not None and p95_m is not None and cpu_m < CPU_OVERHEAD_THRESHOLD_PCT and p95_m < P95_OVERHEAD_THRESHOLD_PCT:
                profile_acceptance[prof] = "PASS"
            else:
                profile_acceptance[prof] = "FAIL"
                overall_perf_pass = False

    if not evidence_valid:
        status = "BLOCKED"
        reason = "Evidence validation failed: " + "; ".join(evidence_errors)
    elif overall_perf_pass:
        status = "PASS"
        reason = "All profiles valid and within <2% CPU and <2% P95 overhead targets."
    else:
        status = "FAIL"
        reason = "FAIL — PERFORMANCE ACCEPTANCE TARGETS NOT MET (<2% CPU / <2% P95)."

    return {
        "status": status,
        "evidence_valid": evidence_valid,
        "evidence_errors": evidence_errors,
        "profile_acceptance": profile_acceptance,
        "acceptance_thresholds": {
            "cpu_overhead_pct": CPU_OVERHEAD_THRESHOLD_PCT,
            "p95_overhead_pct": P95_OVERHEAD_THRESHOLD_PCT,
        },
        "reason": reason,
    }
