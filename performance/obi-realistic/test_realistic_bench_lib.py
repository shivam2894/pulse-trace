import json
import os
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import realistic_bench_lib


def _make_meas(profile, idx, cpu, p95, rps, p50=2.0, p99=8.0, **extra):
    d = {
        "profile": profile,
        "iteration": idx,
        "pair_id": f"block_{idx}",
        "block": idx,
        "runner_id": "runner-1:x86_64:4",
        "is_warmup": False,
        "total_cpu_pct": cpu,
        "obi_cpu_pct": 15.0 if profile != "baseline" else 0.0,
        "p50_ms": p50,
        "p95_ms": p95,
        "p99_ms": p99,
        "throughput_rps": rps,
        "failed_requests": 0,
        "sample_count": 6,
        "sampling_errors": [],
    }
    d.update(extra)
    return d


def _write_telemetry_jsonl(path, include_error=True, include_slow=True, include_red=True, include_5xx_metric=True):
    lines = []
    spans = [
        {"traceId": "t-norm", "spanId": "s1", "name": "GET /api/orders", "startTimeUnixNano": "1000000000", "endTimeUnixNano": "1005000000", "status": {"code": 1}, "attributes": [{"key": "http.response.status_code", "value": {"intValue": 200}}]},
        {"traceId": "t-norm", "spanId": "s2", "parentSpanId": "s1", "name": "SELECT bench_orders", "startTimeUnixNano": "1001000000", "endTimeUnixNano": "1003000000", "status": {"code": 1}},
    ]
    if include_error:
        spans.append({"traceId": "t-err", "spanId": "s3", "name": "GET /api/orders/error", "startTimeUnixNano": "2000000000", "endTimeUnixNano": "2005000000", "status": {"code": 2}, "attributes": [{"key": "http.response.status_code", "value": {"intValue": 500}}]})
    if include_slow:
        spans.append({"traceId": "t-slow", "spanId": "s4", "name": "GET /api/orders/slow", "startTimeUnixNano": "3000000000", "endTimeUnixNano": "3560000000", "status": {"code": 1}, "attributes": [{"key": "http.response.status_code", "value": {"intValue": 200}}]})
    lines.append(json.dumps({"resourceSpans": [{"resource": {"attributes": [{"key": "service.name", "value": {"stringValue": "pulsetrace-realistic-app"}}]}, "scopeSpans": [{"spans": spans}]}]}))

    if include_red:
        dps = [
            {"attributes": [{"key": "http.route", "value": {"stringValue": "/api/orders"}}, {"key": "http.request.method", "value": {"stringValue": "GET"}}, {"key": "http.response.status_code", "value": {"intValue": 200}}]},
            {"attributes": [{"key": "http.route", "value": {"stringValue": "/api/orders/slow"}}, {"key": "http.request.method", "value": {"stringValue": "GET"}}, {"key": "http.response.status_code", "value": {"intValue": 200}}]},
        ]
        if include_5xx_metric:
            dps.append({"attributes": [{"key": "http.route", "value": {"stringValue": "/api/orders/error"}}, {"key": "http.request.method", "value": {"stringValue": "GET"}}, {"key": "http.response.status_code", "value": {"intValue": 500}}]})
        lines.append(json.dumps({"resourceMetrics": [{"resource": {"attributes": [{"key": "service.name", "value": {"stringValue": "pulsetrace-realistic-app"}}]}, "scopeMetrics": [{"metrics": [{"name": "http.server.request.duration", "histogram": {"dataPoints": dps}}]}]}]}))

    with open(path, "w", encoding="utf-8") as fp:
        for l in lines:
            fp.write(l + "\n")


class TestRealisticBenchCorrectness(unittest.TestCase):
    def test_01_02_03_warmup_stability_timeout_and_exclusion(self):
        # 1 & 3: Unstable windows 1-2 followed by 3 stable windows -> STABLE, all marked is_warmup=True
        seq = [
            {"app_cpu_pct": 320.0, "throughput_rps": 2000.0, "p95_ms": 9.8, "failed_requests": 0},
            {"app_cpu_pct": 140.0, "throughput_rps": 3900.0, "p95_ms": 5.5, "failed_requests": 0},
            {"app_cpu_pct": 80.0, "throughput_rps": 4400.0, "p95_ms": 4.7, "failed_requests": 0},
            {"app_cpu_pct": 81.0, "throughput_rps": 4450.0, "p95_ms": 4.75, "failed_requests": 0},
            {"app_cpu_pct": 79.5, "throughput_rps": 4420.0, "p95_ms": 4.72, "failed_requests": 0},
        ]
        res = realistic_bench_lib.run_warmup_until_stable(lambda i: seq[i - 1], min_stable_windows=3, max_windows=6, max_rel_spread_pct=10.0)
        self.assertTrue(res["warmup_ok"])
        self.assertEqual(res["disposition"], "STABLE")
        self.assertEqual(res["windows_executed"], 5)
        self.assertTrue(all(w["is_warmup"] for w in res["windows"]))

        # Warmup record rejected if accidentally passed into measured set
        ok, reasons = realistic_bench_lib.validate_measurement_record(_make_meas("baseline", 1, 80.0, 4.7, 4400.0, is_warmup=True))
        self.assertFalse(ok)
        self.assertIn("warmup_contaminated", reasons)

        # 2: Timeout when never stable
        unstable = realistic_bench_lib.run_warmup_until_stable(
            lambda i: {"app_cpu_pct": 100.0 * (i % 2 + 1), "throughput_rps": 3000.0, "p95_ms": 5.0, "failed_requests": 0},
            min_stable_windows=3, max_windows=4, max_rel_spread_pct=5.0,
        )
        self.assertFalse(unstable["warmup_ok"])
        self.assertEqual(unstable["disposition"], "TIMEOUT_UNSTABLE")

    def test_04_05_interleaved_ordering_and_pairing(self):
        plan = realistic_bench_lib.build_interleaved_plan(["canonical", "high-throughput"], iterations=5)
        self.assertEqual(len(plan), 15)
        # Odd blocks start with baseline, even blocks end with baseline
        self.assertEqual(plan[0]["profile"], "baseline")
        self.assertEqual(plan[5]["profile"], "baseline")  # end of block 2
        self.assertTrue(all(x["pair_id"] == f"block_{x['block']}" for x in plan))

    def test_06_07_08_09_10_paired_calculations_rejection_and_min_iters(self):
        meas = []
        for i in range(1, 6):
            meas.append(_make_meas("baseline", i, 100.0, 5.0, 4000.0))
            meas.append(_make_meas("canonical", i, 120.0, 5.5, 3800.0))
        paired = realistic_bench_lib.compute_paired_overhead(meas, ["canonical"], min_valid_pairs=5)
        c = paired["profiles"]["canonical"]
        self.assertTrue(c["sufficient_pairs"])
        self.assertEqual(c["cpu_overhead_pct"]["mean"], 20.0)
        self.assertEqual(c["p95_overhead_pct"]["mean"], 10.0)
        self.assertEqual(c["throughput_delta_pct"]["mean"], -5.0)

        # Invalid iteration rejection & minimum 5-pair enforcement
        meas_bad = [m for m in meas if not (m["profile"] == "canonical" and m["iteration"] == 5)]
        meas_bad.append(_make_meas("canonical", 5, 120.0, 5.5, 3800.0, failed_requests=1))
        paired_bad = realistic_bench_lib.compute_paired_overhead(meas_bad, ["canonical"], min_valid_pairs=5)
        self.assertFalse(paired_bad["profiles"]["canonical"]["sufficient_pairs"])
        self.assertEqual(paired_bad["profiles"]["canonical"]["valid_pairs_count"], 4)
        self.assertEqual(paired_bad["profiles"]["canonical"]["rejected_pairs_count"], 1)

    def test_11_12_13_14_15_16_tail_sampling_red_and_assessment(self):
        with tempfile.TemporaryDirectory() as td:
            tel_ok = os.path.join(td, "ok.json")
            _write_telemetry_jsonl(tel_ok, include_error=True, include_slow=True, include_red=True, include_5xx_metric=True)
            ts_ok = realistic_bench_lib.validate_tail_sampling_telemetry(tel_ok)
            self.assertTrue(ts_ok["tail_sampling_ok"])
            self.assertEqual(ts_ok["error_spans"], 1)
            self.assertEqual(ts_ok["slow_spans"], 1)
            self.assertEqual(ts_ok["parented_spans"], 1)
            red_ok = realistic_bench_lib.validate_red_metrics(tel_ok)
            self.assertTrue(red_ok["red_metrics_ok"])

            # Missing error/slow traces & missing RED 5xx
            tel_missing = os.path.join(td, "miss.json")
            _write_telemetry_jsonl(tel_missing, include_error=False, include_slow=False, include_red=True, include_5xx_metric=False)
            self.assertFalse(realistic_bench_lib.validate_tail_sampling_telemetry(tel_missing)["tail_sampling_ok"])
            self.assertFalse(realistic_bench_lib.validate_red_metrics(tel_missing)["red_metrics_ok"])

            # Assessment FAIL when valid but >= 2% overhead; BLOCKED when evidence invalid
            meas = []
            for i in range(1, 6):
                meas.append(_make_meas("baseline", i, 100.0, 5.0, 4000.0))
                meas.append(_make_meas("canonical", i, 120.0, 5.5, 3800.0))
            paired = realistic_bench_lib.compute_paired_overhead(meas, ["canonical"], min_valid_pairs=5)
            ass_fail = realistic_bench_lib.assess_realistic_benchmark(
                {"warmup_ok": True, "disposition": "STABLE"}, paired, {"canonical": ts_ok}, {"canonical": red_ok}
            )
            self.assertTrue(ass_fail["evidence_valid"])
            self.assertEqual(ass_fail["status"], "FAIL")

            ass_blocked = realistic_bench_lib.assess_realistic_benchmark(
                {"warmup_ok": False, "disposition": "TIMEOUT_UNSTABLE"}, paired, {"canonical": ts_ok}, {"canonical": red_ok}
            )
            self.assertFalse(ass_blocked["evidence_valid"])
            self.assertEqual(ass_blocked["status"], "BLOCKED")


if __name__ == "__main__":
    unittest.main()
