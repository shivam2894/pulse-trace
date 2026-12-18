import json
import math
import os
import subprocess
import sys
import tempfile
import time
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import benchmark_lib


def _make_sample(ts, include_obi=False, mem=25.0, cpu=12.0):
    containers = {
        "pt-bench-go": {"cpu_pct": cpu, "mem_usage_mib": mem},
        "pt-bench-node": {"cpu_pct": cpu / 2.0, "mem_usage_mib": mem},
    }
    if include_obi:
        containers["pt-bench-obi"] = {"cpu_pct": 0.1, "mem_usage_mib": 120.0}
    return {"ts": ts, "containers": containers}


def _make_valid_telemetry(fp):
    records = [
        {"resourceSpans": [{"resource": {"attributes": [{"key": "service.name", "value": {"stringValue": "go_app"}}]}, "scopeSpans": [{"spans": [{"name": "GET /api/work", "traceId": "trace-shared-1"}]}]}]},
        {"resourceSpans": [{"resource": {"attributes": [{"key": "service.name", "value": {"stringValue": "node_app"}}]}, "scopeSpans": [{"spans": [{"name": "GET /work", "traceId": "trace-shared-1"}]}]}]},
        {"resourceMetrics": [{"resource": {"attributes": [{"key": "service.name", "value": {"stringValue": "go_app"}}]}, "scopeMetrics": [{"metrics": [{"name": "http.server.request.duration", "histogram": {"dataPoints": [{"count": "10"}]}}]}]}]},
    ]
    for r in records:
        fp.write(json.dumps(r) + "\n")


def _write_complete_fixture(tmp_dir, iters=3, reqs=3000, obi_cpu=18.1, obi_p95=5.02, attach_class="ATTACHED_AND_ATTRIBUTED"):
    os.makedirs(os.path.join(tmp_dir, "otelcol-out"), exist_ok=True)
    with open(os.path.join(tmp_dir, "otelcol-out", "telemetry.json"), "w") as fp:
        _make_valid_telemetry(fp)

    for i in range(1, iters + 1):
        with open(os.path.join(tmp_dir, f"iter-{i}_ebpf_attachment.json"), "w") as fp:
            json.dump({"classification": attach_class}, fp)
        with open(os.path.join(tmp_dir, f"baseline_iter_{i}.json"), "w") as fp:
            json.dump({
                "mode": "baseline", "iteration": i, "measurement_valid": True,
                "total_requests": reqs, "successful_requests": reqs, "failed_requests": 0,
                "app_avg_cpu_pct": 18.0, "total_avg_cpu_pct": 18.0, "obi_avg_cpu_pct": 0.0,
                "p50_ms": 2.5, "p95_ms": 5.0, "p99_ms": 7.5, "throughput_rps": 800.0,
                "app_avg_mem_mib": 50.0, "obi_avg_mem_mib": 0.0, "sampling_errors": [],
            }, fp)
        with open(os.path.join(tmp_dir, f"obi_iter_{i}.json"), "w") as fp:
            json.dump({
                "mode": "obi", "iteration": i, "measurement_valid": True,
                "total_requests": reqs, "successful_requests": reqs, "failed_requests": 0,
                "app_avg_cpu_pct": 18.0, "total_avg_cpu_pct": obi_cpu, "obi_avg_cpu_pct": round(obi_cpu - 18.0, 3),
                "p50_ms": 2.52, "p95_ms": obi_p95, "p99_ms": 7.6, "throughput_rps": 795.0,
                "app_avg_mem_mib": 50.0, "obi_avg_mem_mib": 120.0, "sampling_errors": [],
            }, fp)


class TestBenchmarkAudit(unittest.TestCase):
    def test_a_process_level_ebpf_attribution(self):
        obi_pids = {4500}
        # 1. OBI-owned attached program passes -> ATTACHED_AND_ATTRIBUTED
        res_ok = benchmark_lib.correlate_ebpf_attachment(
            before_progs=[],
            after_progs=[{"id": 10, "type": "kprobe", "name": "obi_kprobe", "pids": [{"pid": 4500, "comm": "ebpf-instrument"}]}],
            before_links=[],
            after_links=[{"id": 50, "type": "kprobe_multi", "prog_id": 10}],
            before_perf=[], after_perf=[], before_net=[], after_net=[],
            obi_pids=obi_pids, cmd_ok=True,
        )
        self.assertEqual(res_ok["classification"], "ATTACHED_AND_ATTRIBUTED")
        self.assertTrue(res_ok["ebpf_attached"])

        # 2. Unrelated process's attached program (pid=9999) does NOT pass -> NOT_ATTACHED
        res_other_proc = benchmark_lib.correlate_ebpf_attachment(
            before_progs=[],
            after_progs=[{"id": 11, "type": "kprobe", "name": "other_prog", "pids": [{"pid": 9999, "comm": "other-agent"}]}],
            before_links=[],
            after_links=[{"id": 51, "type": "kprobe_multi", "prog_id": 11}],
            before_perf=[], after_perf=[], before_net=[], after_net=[],
            obi_pids=obi_pids, cmd_ok=True,
        )
        self.assertEqual(res_other_proc["classification"], "NOT_ATTACHED")
        self.assertFalse(res_other_proc["ebpf_attached"])

        # 3. OBI-owned newly loaded program without attachment -> LOADED_ONLY
        res_loaded = benchmark_lib.correlate_ebpf_attachment(
            before_progs=[],
            after_progs=[{"id": 12, "type": "kprobe", "pids": [{"pid": 4500, "comm": "ebpf-instrument"}]}],
            before_links=[], after_links=[], before_perf=[], after_perf=[], before_net=[], after_net=[],
            obi_pids=obi_pids, cmd_ok=True,
        )
        self.assertEqual(res_loaded["classification"], "LOADED_ONLY")
        self.assertFalse(res_loaded["ebpf_attached"])

        # 4. Missing pids ownership metadata or empty obi_pids -> UNVERIFIABLE (BLOCKED)
        res_no_pids_meta = benchmark_lib.correlate_ebpf_attachment(
            before_progs=[], after_progs=[{"id": 13, "type": "kprobe"}],
            before_links=[], after_links=[{"id": 52, "prog_id": 13}],
            before_perf=[], after_perf=[], before_net=[], after_net=[],
            obi_pids=obi_pids, cmd_ok=True,
        )
        self.assertEqual(res_no_pids_meta["classification"], "UNVERIFIABLE")
        self.assertEqual(
            benchmark_lib.correlate_ebpf_attachment([], [], [], [], [], [], [], [], obi_pids=set(), cmd_ok=True)["classification"],
            "UNVERIFIABLE",
        )

    def test_b_ten_iteration_numeric_ordering_and_pairing(self):
        with tempfile.TemporaryDirectory() as td:
            _write_complete_fixture(td, iters=10, reqs=3000, obi_cpu=18.1, obi_p95=5.02)
            ass, rc = benchmark_lib.assess_benchmark(td, 10, 3000, [f"baseline_{i}" for i in range(1, 11)])
            self.assertEqual(ass["status"], "PASS")
            self.assertEqual(rc, 0)
            self.assertEqual(ass["iteration_completeness"]["baseline_found"], 10)
            self.assertEqual(ass["iteration_completeness"]["obi_found"], 10)
            self.assertTrue(ass["iteration_completeness"]["complete"])

            # Mismatched iteration identity inside obi_iter_10.json -> FAIL
            p10 = os.path.join(td, "obi_iter_10.json")
            with open(p10) as fp:
                d10 = json.load(fp)
            d10["iteration"] = 9
            with open(p10, "w") as fp:
                json.dump(d10, fp)
            ass_bad, rc_bad = benchmark_lib.assess_benchmark(td, 10, 3000, [])
            self.assertEqual(ass_bad["status"], "FAIL")
            self.assertEqual(rc_bad, 1)

    def test_c_mandatory_request_accounting(self):
        for mutator in [
            lambda d: d.pop("failed_requests"),
            lambda d: d.update({"failed_requests": -1}),
            lambda d: d.update({"successful_requests": 2999, "failed_requests": 0}),
            lambda d: d.update({"total_requests": "3000"}),
            lambda d: d.update({"successful_requests": 2999, "failed_requests": 1}),
        ]:
            with tempfile.TemporaryDirectory() as td:
                _write_complete_fixture(td, iters=3, reqs=3000)
                p = os.path.join(td, "obi_iter_2.json")
                with open(p) as fp:
                    d = json.load(fp)
                mutator(d)
                with open(p, "w") as fp:
                    json.dump(d, fp)
                ass, rc = benchmark_lib.assess_benchmark(td, 3, 3000, [])
                self.assertEqual(ass["status"], "FAIL")
                self.assertEqual(rc, 1)

    def test_d_sampling_coverage_window_gaps_and_thread_stop(self):
        w0, w1 = 1000.0, 1002.6
        # 1. Valid samples covering complete measurement window
        good = [_make_sample(1000.2 + i * 0.5, include_obi=True) for i in range(5)]
        self.assertTrue(benchmark_lib.validate_iteration_samples(good, "obi", 2.6, w0, w1, 0.5, 5, 2.0, [], True, 0, 3000, 3000, 3000)["measurement_valid"])

        # 2. Five samples compressed into a few milliseconds (span=0.04s < 1.0s)
        compressed = [_make_sample(1000.2 + i * 0.01, include_obi=True) for i in range(5)]
        self.assertFalse(benchmark_lib.validate_iteration_samples(compressed, "obi", 2.6, w0, w1, 0.5, 5, 2.0, [], True, 0, 3000, 3000, 3000)["measurement_valid"])

        # 3. Samples outside measurement window
        outside = [_make_sample(997.0 + i * 0.5, include_obi=True) for i in range(5)]
        res_out = benchmark_lib.validate_iteration_samples(outside, "obi", 2.6, w0, w1, 0.5, 5, 2.0, [], True, 0, 3000, 3000, 3000)
        self.assertFalse(res_out["measurement_valid"])
        self.assertEqual(res_out["out_of_window_samples_count"], 5)

        # 4. Excessive sampling gap (gap=4.6s > max_allowed_gap=4.5s)
        gapped = [_make_sample(1000.1, True), _make_sample(1000.2, True), _make_sample(1004.8, True), _make_sample(1004.9, True), _make_sample(1005.0, True)]
        self.assertFalse(benchmark_lib.validate_iteration_samples(gapped, "obi", 5.0, 1000.0, 1005.2, 0.5, 5, 2.0, [], True, 0, 3000, 3000, 3000)["measurement_valid"])

        # 5. Missing containers / sampling errors / sampler did not stop cleanly
        missing_obi = [_make_sample(1000.2 + i * 0.5, include_obi=False) for i in range(5)]
        self.assertFalse(benchmark_lib.validate_iteration_samples(missing_obi, "obi", 2.6, w0, w1, 0.5, 5, 2.0, [], True, 0, 3000, 3000, 3000)["measurement_valid"])
        self.assertFalse(benchmark_lib.validate_iteration_samples(good, "obi", 2.6, w0, w1, 0.5, 5, 2.0, ["timeout"], True, 0, 3000, 3000, 3000)["measurement_valid"])
        self.assertFalse(benchmark_lib.validate_iteration_samples(good, "obi", 2.6, w0, w1, 0.5, 5, 2.0, [], False, 0, 3000, 3000, 3000)["measurement_valid"])

    def test_e_strict_otlp_metric_identity_rejects_unrelated_http_fake_metric(self):
        with tempfile.TemporaryDirectory() as td:
            tel = os.path.join(td, "telemetry.json")
            with open(tel, "w") as fp:
                fp.write(json.dumps({"resourceSpans": [{"resource": {"attributes": [{"key": "service.name", "value": {"stringValue": "go_app"}}]}, "scopeSpans": [{"spans": [{"name": "s1"}]}]}]}) + "\n")
                fp.write(json.dumps({"resourceSpans": [{"resource": {"attributes": [{"key": "service.name", "value": {"stringValue": "node_app"}}]}, "scopeSpans": [{"spans": [{"name": "s2"}]}]}]}) + "\n")
                fp.write(json.dumps({"resourceMetrics": [{"resource": {"attributes": [{"key": "service.name", "value": {"stringValue": "unrelated-service"}}]}, "scopeMetrics": [{"metrics": [{"name": "http.fake.metric", "sum": {"dataPoints": [{"asInt": "42"}]}}]}]}]}) + "\n")
            res = benchmark_lib.verify_otlp_telemetry_file(tel)
            self.assertFalse(res["telemetry_ok"])
            self.assertEqual(res["workload_metric_data_points"], 0)
            self.assertIn("unrelated-service", res["unrelated_services"])

            with open(tel, "w") as fp:
                _make_valid_telemetry(fp)
            res_valid = benchmark_lib.verify_otlp_telemetry_file(tel)
            self.assertTrue(res_valid["telemetry_ok"])
            self.assertEqual(res_valid["shared_trace_ids"], 1)

    def test_numerical_integrity_and_variance_qualification(self):
        with tempfile.TemporaryDirectory() as td:
            _write_complete_fixture(td, iters=3, reqs=3000)
            # NaN in p99_ms -> FAIL
            p = os.path.join(td, "obi_iter_1.json")
            with open(p) as fp:
                d = json.load(fp)
            d["p99_ms"] = None
            with open(p, "w") as fp:
                json.dump(d, fp)
            ass, rc = benchmark_lib.assess_benchmark(td, 3, 3000, [])
            self.assertEqual(ass["status"], "FAIL")
            self.assertEqual(rc, 1)

    def test_correction_a_per_iteration_validation_before_aggregation(self):
        # 1. Negative CPU in one OBI iteration while others keep mean positive -> MUST FAIL
        with tempfile.TemporaryDirectory() as td:
            _write_complete_fixture(td, iters=3, reqs=3000, obi_cpu=18.1, obi_p95=5.02)
            p1 = os.path.join(td, "obi_iter_1.json")
            with open(p1) as fp:
                d = json.load(fp)
            d["total_avg_cpu_pct"] = -5.0
            with open(p1, "w") as fp:
                json.dump(d, fp)
            ass, rc = benchmark_lib.assess_benchmark(td, 3, 3000, [])
            self.assertEqual(ass["status"], "FAIL")
            self.assertEqual(rc, 1)
            self.assertIn("obi_1.total_avg_cpu_pct", ass["reason"])

        # 2. Negative p95 in one iteration while aggregate mean remains positive -> MUST FAIL
        with tempfile.TemporaryDirectory() as td:
            _write_complete_fixture(td, iters=3, reqs=3000, obi_cpu=18.1, obi_p95=5.02)
            p1 = os.path.join(td, "obi_iter_1.json")
            with open(p1) as fp:
                d = json.load(fp)
            d["p95_ms"] = -1.0
            with open(p1, "w") as fp:
                json.dump(d, fp)
            ass, rc = benchmark_lib.assess_benchmark(td, 3, 3000, [])
            self.assertEqual(ass["status"], "FAIL")
            self.assertEqual(rc, 1)
            self.assertIn("obi_1.p95_ms", ass["reason"])

        # 3. Zero p50, p95, p99, or throughput -> MUST FAIL
        for zero_field in ("p50_ms", "p95_ms", "p99_ms", "throughput_rps"):
            with tempfile.TemporaryDirectory() as td:
                _write_complete_fixture(td, iters=3, reqs=3000)
                p2 = os.path.join(td, "baseline_iter_2.json")
                with open(p2) as fp:
                    d = json.load(fp)
                d[zero_field] = 0.0
                with open(p2, "w") as fp:
                    json.dump(d, fp)
                ass, rc = benchmark_lib.assess_benchmark(td, 3, 3000, [])
                self.assertEqual(ass["status"], "FAIL")
                self.assertEqual(rc, 1)

        # 4. NaN, Infinity, and missing mandatory numerical fields -> MUST FAIL
        self.assertTrue(any("finite" in e for e in benchmark_lib.validate_iteration_numerics({
            "app_avg_cpu_pct": float("nan"), "total_avg_cpu_pct": 10.0, "obi_avg_cpu_pct": 0.0,
            "p50_ms": 1.0, "p95_ms": 2.0, "p99_ms": 3.0, "throughput_rps": 100.0,
            "app_avg_mem_mib": 10.0, "obi_avg_mem_mib": 0.0,
        }, "baseline_1", "baseline")))
        self.assertTrue(any("finite" in e for e in benchmark_lib.validate_iteration_numerics({
            "app_avg_cpu_pct": 10.0, "total_avg_cpu_pct": float("inf"), "obi_avg_cpu_pct": 0.0,
            "p50_ms": 1.0, "p95_ms": 2.0, "p99_ms": 3.0, "throughput_rps": 100.0,
            "app_avg_mem_mib": 10.0, "obi_avg_mem_mib": 0.0,
        }, "obi_1", "obi")))
        with tempfile.TemporaryDirectory() as td:
            _write_complete_fixture(td, iters=3, reqs=3000)
            p1 = os.path.join(td, "obi_iter_1.json")
            with open(p1) as fp:
                d = json.load(fp)
            d.pop("app_avg_mem_mib")
            with open(p1, "w") as fp:
                json.dump(d, fp)
            ass, rc = benchmark_lib.assess_benchmark(td, 3, 3000, [])
            self.assertEqual(ass["status"], "FAIL")
            self.assertEqual(rc, 1)

        # 5. Legitimate baseline OBI-only zero CPU/memory values remain accepted
        self.assertEqual(benchmark_lib.validate_iteration_numerics({
            "app_avg_cpu_pct": 18.0, "total_avg_cpu_pct": 18.0, "obi_avg_cpu_pct": 0.0,
            "p50_ms": 2.5, "p95_ms": 5.0, "p99_ms": 7.5, "throughput_rps": 800.0,
            "app_avg_mem_mib": 50.0, "obi_avg_mem_mib": 0.0, "obi_peak_mem_mib": 0.0,
        }, "baseline_1", "baseline"), [])

    def test_correction_b_sampling_window_boundaries_and_coordination(self):
        # 1. Controlled workload with 0.05s sampling interval produces valid in-window samples
        expected = ["pt-bench-go", "pt-bench-node"]
        win = benchmark_lib.run_sampling_window(
            work_fn=lambda: time.sleep(0.35),
            sample_fn=lambda: {"pt-bench-go": {"cpu_pct": 10.0, "mem_usage_mib": 20.0}, "pt-bench-node": {"cpu_pct": 5.0, "mem_usage_mib": 20.0}},
            expected_containers=expected,
            sample_interval=0.05,
            join_timeout=2.0,
        )
        self.assertTrue(win["sampler_stopped_cleanly"])
        self.assertGreaterEqual(len(win["samples"]), 3)
        for s in win["samples"]:
            self.assertGreaterEqual(s["ts"], win["window_start_ts"] - 0.01)
            self.assertLessEqual(s["ts"], win["window_end_ts"] + 0.01)

        # 2. Pre-workload and post-workload samples excluded by validate_iteration_samples
        w0, w1 = 1000.0, 1002.6
        mixed = [_make_sample(999.5, True)] + [_make_sample(1000.2 + i * 0.5, True) for i in range(5)] + [_make_sample(1003.0, True)]
        res_mixed = benchmark_lib.validate_iteration_samples(mixed, "obi", 2.6, w0, w1, 0.5, 5, 2.0, [], True, 0, 3000, 3000, 3000)
        self.assertFalse(res_mixed["measurement_valid"])
        self.assertEqual(res_mixed["out_of_window_samples_count"], 2)

        # 3. Sampler shutdown delay does NOT extend window_end_ts or include post-workload samples
        def slow_sampler():
            time.sleep(0.25)
            return {"pt-bench-go": {"cpu_pct": 10.0, "mem_usage_mib": 20.0}, "pt-bench-node": {"cpu_pct": 5.0, "mem_usage_mib": 20.0}}

        win_short = benchmark_lib.run_sampling_window(
            work_fn=lambda: time.sleep(0.1),
            sample_fn=slow_sampler,
            expected_containers=expected,
            sample_interval=0.05,
            join_timeout=1.0,
        )
        self.assertLess(win_short["elapsed_sec"], 0.25)
        self.assertEqual(len(win_short["samples"]), 0)

        # 4. Insufficient in-window samples fails validation
        res_insuff = benchmark_lib.validate_iteration_samples(
            win_short["samples"], "baseline", win_short["elapsed_sec"],
            win_short["window_start_ts"], win_short["window_end_ts"],
            0.05, 5, 2.0, win_short["sampling_errors"], win_short["sampler_stopped_cleanly"],
            0, 3000, 3000, 3000,
        )
        self.assertFalse(res_insuff["measurement_valid"])

    def test_local_script_execution_blocks_honestly_on_macos(self):
        if sys.platform != "darwin":
            self.skipTest("macOS preflight test")
        with tempfile.TemporaryDirectory() as td:
            env = os.environ.copy()
            env["BENCH_OUT_DIR"] = td
            proc = subprocess.run(
                ["bash", os.path.join(os.path.dirname(__file__), "run-linux-benchmark.sh")],
                env=env, capture_output=True, text=True,
            )
            self.assertEqual(proc.returncode, 2)
            with open(os.path.join(td, "assessment.json")) as fp:
                ass = json.load(fp)
            self.assertEqual(ass["status"], "BLOCKED")
            self.assertTrue(os.path.exists(os.path.join(td, "preflight.txt")))
            self.assertTrue(os.path.exists(os.path.join(td, "summary.md")))

    def test_f_cgroup_v2_sampling_and_edge_cases(self):
        # 1. CPU delta calculation & protection against reset / zero dt
        self.assertEqual(benchmark_lib.compute_cpu_pct_from_usec(1_000_000, 1_500_000, 0.5), 100.0)
        self.assertIsNone(benchmark_lib.compute_cpu_pct_from_usec(1_500_000, 1_000_000, 0.5))
        self.assertIsNone(benchmark_lib.compute_cpu_pct_from_usec(1_000_000, 1_500_000, 0.0))

        # 2. CgroupV2Sampler with synthetic cgroup v2 + /proc/<pid>/stat
        with tempfile.TemporaryDirectory() as td:
            cg_root = os.path.join(td, "cgroup")
            proc_root = os.path.join(td, "proc")
            cg_go = os.path.join(cg_root, "system.slice", "docker-go123.scope")
            cg_node = os.path.join(cg_root, "docker", "node456")
            os.makedirs(cg_go)
            os.makedirs(cg_node)
            os.makedirs(os.path.join(proc_root, "101"))
            with open(os.path.join(proc_root, "101", "cgroup"), "w") as fp:
                fp.write("0::/system.slice/docker-go123.scope\n")
            with open(os.path.join(proc_root, "101", "stat"), "w") as fp:
                fp.write("101 (go app) S 1 101 101 0 -1 4194304 10 0 0 0 120 30 0 0 20 0 1 0 100\n")
            with open(os.path.join(cg_go, "cpu.stat"), "w") as fp:
                fp.write("usage_usec 1000000\nuser_usec 800000\nsystem_usec 200000\nnr_throttled 0\nthrottled_usec 0\n")
            with open(os.path.join(cg_go, "memory.current"), "w") as fp:
                fp.write(str(32 * 1024 * 1024) + "\n")
            with open(os.path.join(cg_node, "cpu.stat"), "w") as fp:
                fp.write("usage_usec 500000\n")
            with open(os.path.join(cg_node, "memory.current"), "w") as fp:
                fp.write(str(48 * 1024 * 1024) + "\n")

            sampler = benchmark_lib.CgroupV2Sampler(
                {"pt-bench-go": {"cid": "go123", "pid": 101}, "pt-bench-node": {"cid": "node456", "pid": 999}},
                cgroup_root=cg_root, proc_root=proc_root,
            )
            self.assertEqual(sampler.init_errors, [])
            time.sleep(0.05)
            with open(os.path.join(cg_go, "cpu.stat"), "w") as fp:
                fp.write("usage_usec 1050000\n")
            with open(os.path.join(cg_node, "cpu.stat"), "w") as fp:
                fp.write("usage_usec 520000\n")
            sample = sampler.sample()
            self.assertGreater(sample["pt-bench-go"]["cpu_pct"], 0.0)
            self.assertEqual(sample["pt-bench-go"]["mem_usage_mib"], 32.0)
            self.assertEqual(sample["pt-bench-go"]["proc_stat"]["total_ticks"], 150)
            self.assertIn("proc_stat_error", sample["pt-bench-node"])

            # Decreasing counter raises explicitly instead of faking 0
            with open(os.path.join(cg_go, "cpu.stat"), "w") as fp:
                fp.write("usage_usec 100\n")
            with self.assertRaises(RuntimeError):
                sampler.sample()

            # Malformed cpu.stat / missing cgroup dir
            with open(os.path.join(cg_go, "cpu.stat"), "w") as fp:
                fp.write("bad_line\n")
            with self.assertRaises(ValueError):
                benchmark_lib.read_cgroup_cpu_stat(os.path.join(cg_go, "cpu.stat"))
            bad_sampler = benchmark_lib.CgroupV2Sampler(
                {"pt-bench-go": {"cid": "missing"}}, cgroup_root=cg_root, proc_root=proc_root
            )
            self.assertTrue(len(bad_sampler.init_errors) > 0)

    def test_g_http_failure_classification_and_pooling(self):
        import errno as _errno
        import http.server
        import socket as _socket

        self.assertEqual(benchmark_lib.classify_http_status(200), None)
        self.assertEqual(benchmark_lib.classify_http_status(404), "http_4xx")
        self.assertEqual(benchmark_lib.classify_http_status(502), "http_5xx")
        self.assertEqual(benchmark_lib.classify_http_exception(OSError(_errno.ECONNREFUSED, "refused")), "connection_refused")
        self.assertEqual(benchmark_lib.classify_http_exception(OSError(_errno.ECONNRESET, "reset")), "connection_reset")
        self.assertEqual(benchmark_lib.classify_http_exception(OSError(_errno.EADDRNOTAVAIL, "no ports")), "ephemeral_port_exhaustion")
        self.assertEqual(benchmark_lib.classify_http_exception(TimeoutError("timed out"), phase="connect"), "connect_timeout")
        self.assertEqual(benchmark_lib.classify_http_exception(TimeoutError("timed out"), phase="read"), "read_timeout")
        self.assertEqual(benchmark_lib.classify_http_exception(_socket.gaierror("dns")), "dns_failure")
        self.assertEqual(benchmark_lib.classify_http_exception(RuntimeError("boom")), "unexpected_exception")

        # Accounting invariant check
        fb = benchmark_lib.empty_failure_breakdown()
        fb["http_5xx"] = 2
        self.assertEqual(benchmark_lib.validate_failure_accounting(10, 8, 2, fb), [])
        self.assertTrue(len(benchmark_lib.validate_failure_accounting(10, 8, 1, fb)) > 0)

        # Real HTTP keep-alive connection reuse against local ThreadingHTTPServer
        class Handler(http.server.BaseHTTPRequestHandler):
            protocol_version = "HTTP/1.1"
            def do_GET(self):
                body = b'{"ok":true}'
                self.send_response(200 if self.path == "/ok" else 502)
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)
            def log_message(self, *args):
                pass

        srv = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        t = __import__("threading").Thread(target=srv.serve_forever, daemon=True)
        t.start()
        port = srv.server_address[1]
        client = benchmark_lib.PooledHttpWorkerClient("127.0.0.1", port, timeout_sec=2.0)
        try:
            for _ in range(10):
                ok, cat, _ = client.get("/ok")
                self.assertTrue(ok)
                self.assertIsNone(cat)
            ok502, cat502, _ = client.get("/err")
            self.assertFalse(ok502)
            self.assertEqual(cat502, "http_5xx")
            st = client.stats()
            self.assertEqual(st["connect_count"], 1)
            self.assertEqual(st["reuse_count"], 10)
            self.assertGreater(st["reuse_ratio"], 0.9)
        finally:
            client.close_all()
            srv.shutdown()
            srv.server_close()

    def test_h_tcp_diagnostics_parsing(self):
        sample_tcp = (
            "  sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode\n"
            "   0: 0100007F:1F91 00000000:0000 0A 00000000:00000000 00:00000000 00000000     0        0 100\n"
            "   1: 0100007F:9000 0100007F:1F91 01 00000000:00000000 00:00000000 00000000     0        0 101\n"
            "   2: 0100007F:9001 0100007F:1F91 06 00000000:00000000 00:00000000 00000000     0        0 102\n"
            "   3: 0100007F:9002 0100007F:1F91 06 00000000:00000000 00:00000000 00000000     0        0 103\n"
        )
        counts = benchmark_lib.parse_proc_net_tcp(sample_tcp)
        self.assertEqual(counts, {"total": 4, "established": 1, "time_wait": 2, "listen": 1, "other": 0})
        missing = benchmark_lib.read_linux_tcp_diagnostics("/nonexistent-proc-dir")
        self.assertFalse(missing["available"])


if __name__ == "__main__":
    unittest.main()
