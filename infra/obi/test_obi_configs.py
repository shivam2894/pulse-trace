import json
import os
import subprocess
import unittest


REPO_ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))


class TestObiConfigurations(unittest.TestCase):
    def _load(self, rel_path):
        abs_path = os.path.join(REPO_ROOT, rel_path)
        raw = subprocess.check_output(
            ["ruby", "-ryaml", "-rjson", "-e", "puts JSON.generate(YAML.load_file(ARGV[0]))", abs_path],
            text=True,
        )
        return json.loads(raw)

    def test_canonical_configs_preserve_endpoints_and_100pct_traces(self):
        expected_endpoints = {
            "infra/obi/obi-config.yaml": "http://envoy:4317",
            "deploy/systemd/obi-config.yaml": "https://pulsetrace-envoy.example.internal:4317",
        }
        for rel, endpoint in expected_endpoints.items():
            cfg = self._load(rel)
            self.assertTrue(cfg["discovery"]["exclude_otel_instrumented_services"])
            self.assertFalse(cfg["discovery"].get("skip_go_specific_tracers", False))
            self.assertEqual(cfg["discovery"]["instrument"], [{"open_ports": "1-65535"}])
            self.assertEqual(cfg["ebpf"]["wakeup_len"], 500)
            self.assertEqual(cfg["ebpf"]["batch_length"], 100)
            self.assertEqual(cfg["ebpf"]["stats_wakeup_data_bytes"], 16384)
            self.assertTrue(cfg["ebpf"]["high_request_volume"])
            self.assertEqual(cfg["otel_traces_export"]["endpoint"], endpoint)
            self.assertNotIn("sampler", cfg["otel_traces_export"])
            self.assertEqual(cfg["otel_metrics_export"]["endpoint"], endpoint)
            self.assertEqual(cfg["otel_metrics_export"]["interval"], "2s")

    def test_high_throughput_profiles_are_opt_in_and_keep_red_metrics(self):
        expected_endpoints = {
            "infra/obi/obi-config.high-throughput.yaml": "http://envoy:4317",
            "deploy/systemd/obi-config.high-throughput.yaml": "https://pulsetrace-envoy.example.internal:4317",
        }
        for rel, endpoint in expected_endpoints.items():
            cfg = self._load(rel)
            self.assertTrue(cfg["discovery"]["skip_go_specific_tracers"])
            self.assertEqual(cfg["discovery"]["instrument"], [{"open_ports": "1-65535"}])
            self.assertEqual(cfg["ebpf"]["wakeup_len"], 500)
            self.assertEqual(cfg["ebpf"]["batch_length"], 100)
            self.assertEqual(cfg["ebpf"]["stats_wakeup_data_bytes"], 16384)
            self.assertTrue(cfg["ebpf"]["high_request_volume"])
            self.assertEqual(cfg["otel_traces_export"]["endpoint"], endpoint)
            self.assertEqual(cfg["otel_traces_export"]["sampler"], {"name": "parentbased_traceidratio", "arg": "0.05"})
            self.assertEqual(cfg["otel_metrics_export"]["interval"], "2s")

    def test_systemd_unit_uses_obi_config_file_default(self):
        unit_path = os.path.join(REPO_ROOT, "deploy/systemd/pulsetrace-obi.service")
        with open(unit_path, encoding="utf-8") as fp:
            txt = fp.read()
        self.assertIn("Environment=OBI_CONFIG_FILE=/etc/pulsetrace/obi-config.yaml", txt)
        self.assertIn("ExecStart=/usr/local/bin/obi -config ${OBI_CONFIG_FILE}", txt)


if __name__ == "__main__":
    unittest.main()
