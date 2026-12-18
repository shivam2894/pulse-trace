#!/usr/bin/env python3
"""Core verification, process-attributed eBPF correlation, sampling validation,
numeric iteration accounting, and strict OTLP assessment logic for Phase 13D-3.
"""

from __future__ import annotations

import errno
import http.client
import json
import math
import os
import re
import socket
import statistics
import threading
import time
from typing import Any, Callable, Dict, List, Optional, Set, Tuple

REQUIRED_CAPS = {
    "CAP_DAC_READ_SEARCH": 2,
    "CAP_NET_RAW": 13,
    "CAP_SYS_PTRACE": 19,
    "CAP_PERFMON": 38,
    "CAP_BPF": 39,
    "CAP_CHECKPOINT_RESTORE": 40,
}

GO_SERVICES = {"go_app"}
NODE_SERVICES = {"node_app", "node"}
DEFAULT_SAMPLE_INTERVAL_SEC = 0.5
DEFAULT_MIN_SAMPLES = 5
DEFAULT_MIN_DURATION_SEC = 2.0

FAILURE_CATEGORIES = (
    "http_4xx",
    "http_5xx",
    "connection_refused",
    "connection_reset",
    "ephemeral_port_exhaustion",
    "connect_timeout",
    "read_timeout",
    "dns_failure",
    "other_socket_error",
    "unexpected_exception",
)


def parse_cgroup_v2_path(proc_cgroup_text: str) -> Optional[str]:
    for line in proc_cgroup_text.splitlines():
        parts = line.strip().split(":", 2)
        if len(parts) == 3 and parts[0] == "0":
            return parts[2] or "/"
    return None


def resolve_container_cgroup_dir(
    cid: str,
    pid: Optional[int] = None,
    cgroup_root: str = "/sys/fs/cgroup",
    proc_root: str = "/proc",
) -> Optional[str]:
    candidates: List[str] = []
    if pid is not None and pid > 0:
        cg_file = os.path.join(proc_root, str(pid), "cgroup")
        try:
            with open(cg_file, encoding="utf-8") as fp:
                rel = parse_cgroup_v2_path(fp.read())
            if rel and rel != "/":
                candidates.append(os.path.join(cgroup_root, rel.lstrip("/")))
        except OSError:
            pass
    if cid:
        candidates.extend([
            os.path.join(cgroup_root, "system.slice", f"docker-{cid}.scope"),
            os.path.join(cgroup_root, "docker", cid),
        ])
    for cand in candidates:
        if os.path.isfile(os.path.join(cand, "cpu.stat")) and os.path.isfile(os.path.join(cand, "memory.current")):
            return cand
    return None


def read_cgroup_cpu_stat(cpu_stat_path: str) -> Dict[str, int]:
    data: Dict[str, int] = {}
    with open(cpu_stat_path, encoding="utf-8") as fp:
        for raw in fp:
            line = raw.strip()
            if not line:
                continue
            parts = line.split()
            if len(parts) != 2:
                raise ValueError(f"Malformed cpu.stat line: {line!r}")
            data[parts[0]] = int(parts[1])
    if "usage_usec" not in data:
        raise ValueError(f"Missing usage_usec in {cpu_stat_path}")
    return data


def read_cgroup_memory_current(mem_current_path: str) -> int:
    with open(mem_current_path, encoding="utf-8") as fp:
        raw = fp.read().strip()
    val = int(raw)
    if val < 0:
        raise ValueError(f"Negative memory.current: {val}")
    return val


def read_proc_pid_stat(pid: int, proc_root: str = "/proc") -> Dict[str, int]:
    stat_path = os.path.join(proc_root, str(pid), "stat")
    with open(stat_path, encoding="utf-8") as fp:
        raw = fp.read().strip()
    rparen = raw.rfind(")")
    if rparen == -1:
        raise ValueError(f"Malformed /proc/{pid}/stat")
    fields = raw[rparen + 2 :].split()
    if len(fields) < 13:
        raise ValueError(f"Truncated /proc/{pid}/stat")
    utime = int(fields[11])
    stime = int(fields[12])
    return {"utime_ticks": utime, "stime_ticks": stime, "total_ticks": utime + stime}


def compute_cpu_pct_from_usec(prev_usec: int, curr_usec: int, dt_sec: float) -> Optional[float]:
    if dt_sec <= 0 or curr_usec < prev_usec:
        return None
    return round(((curr_usec - prev_usec) / (dt_sec * 1_000_000.0)) * 100.0, 3)


class CgroupV2Sampler:
    """Direct non-blocking Linux cgroup v2 + /proc/<pid>/stat resource sampler."""

    def __init__(
        self,
        container_specs: Dict[str, Dict[str, Any]],
        cgroup_root: str = "/sys/fs/cgroup",
        proc_root: str = "/proc",
    ) -> None:
        self.container_specs = container_specs
        self.cgroup_root = cgroup_root
        self.proc_root = proc_root
        self.cgroup_dirs: Dict[str, str] = {}
        self.prev_usage_usec: Dict[str, int] = {}
        self.prev_mono: Optional[float] = None
        self.init_errors: List[str] = []
        self._initialize()

    def _initialize(self) -> None:
        for name, spec in self.container_specs.items():
            cg_dir = spec.get("cgroup_dir") or resolve_container_cgroup_dir(
                cid=spec.get("cid", ""),
                pid=spec.get("pid"),
                cgroup_root=self.cgroup_root,
                proc_root=self.proc_root,
            )
            if not cg_dir:
                self.init_errors.append(f"Missing cgroup v2 directory for {name}")
                continue
            try:
                cpu_stat = read_cgroup_cpu_stat(os.path.join(cg_dir, "cpu.stat"))
                self.cgroup_dirs[name] = cg_dir
                self.prev_usage_usec[name] = cpu_stat["usage_usec"]
            except Exception as exc:
                self.init_errors.append(f"Failed initial cpu.stat read for {name}: {exc}")
        self.prev_mono = time.monotonic()

    def sample(self) -> Dict[str, Any]:
        if self.init_errors:
            raise RuntimeError("; ".join(self.init_errors))
        now_mono = time.monotonic()
        dt_sec = (now_mono - self.prev_mono) if self.prev_mono is not None else 0.0
        if dt_sec <= 0:
            raise RuntimeError(f"Non-positive elapsed monotonic time dt_sec={dt_sec}")

        out: Dict[str, Any] = {}
        for name, cg_dir in self.cgroup_dirs.items():
            cpu_stat = read_cgroup_cpu_stat(os.path.join(cg_dir, "cpu.stat"))
            mem_bytes = read_cgroup_memory_current(os.path.join(cg_dir, "memory.current"))
            curr_usec = cpu_stat["usage_usec"]
            cpu_pct = compute_cpu_pct_from_usec(self.prev_usage_usec[name], curr_usec, dt_sec)
            if cpu_pct is None:
                raise RuntimeError(f"CPU counter reset or invalid dt for {name}: prev={self.prev_usage_usec[name]}, curr={curr_usec}, dt={dt_sec}")
            self.prev_usage_usec[name] = curr_usec

            entry: Dict[str, Any] = {
                "cpu_pct": cpu_pct,
                "mem_usage_mib": round(mem_bytes / (1024.0 * 1024.0), 2),
                "usage_usec": curr_usec,
            }
            pid = self.container_specs[name].get("pid")
            if isinstance(pid, int) and pid > 0:
                try:
                    entry["proc_stat"] = read_proc_pid_stat(pid, proc_root=self.proc_root)
                except Exception as exc:
                    entry["proc_stat_error"] = str(exc)
            out[name] = entry

        self.prev_mono = now_mono
        return out


def classify_http_status(status: int) -> Optional[str]:
    if 200 <= status < 300:
        return None
    if 400 <= status < 500:
        return "http_4xx"
    if 500 <= status < 600:
        return "http_5xx"
    return "unexpected_exception"


def classify_http_exception(exc: BaseException, phase: str = "request") -> str:
    if isinstance(exc, socket.gaierror):
        return "dns_failure"
    if isinstance(exc, (TimeoutError, socket.timeout)):
        return "connect_timeout" if phase == "connect" else "read_timeout"
    if isinstance(exc, http.client.RemoteDisconnected):
        return "connection_reset"
    if isinstance(exc, OSError):
        err_no = getattr(exc, "errno", None)
        if err_no == errno.ECONNREFUSED:
            return "connection_refused"
        if err_no in (errno.ECONNRESET, errno.EPIPE, errno.ECONNABORTED):
            return "connection_reset"
        if err_no in (errno.EADDRNOTAVAIL, errno.ENOBUFS):
            return "ephemeral_port_exhaustion"
        if err_no in (errno.ETIMEDOUT,):
            return "connect_timeout" if phase == "connect" else "read_timeout"
        return "other_socket_error"
    if isinstance(exc, http.client.HTTPException):
        return "other_socket_error"
    return "unexpected_exception"


def empty_failure_breakdown() -> Dict[str, int]:
    return {k: 0 for k in FAILURE_CATEGORIES}


def validate_failure_accounting(
    total_requests: int,
    successful_requests: int,
    failed_requests: int,
    failure_breakdown: Dict[str, Any],
) -> List[str]:
    errs: List[str] = []
    if not isinstance(failure_breakdown, dict):
        return ["failure_breakdown must be a dict"]
    if successful_requests + failed_requests != total_requests:
        errs.append(f"accounting mismatch: {successful_requests}+{failed_requests}!={total_requests}")
    total_cat = 0
    for k, v in failure_breakdown.items():
        if not _is_nonneg_int(v):
            errs.append(f"invalid failure_breakdown[{k}]={v!r}")
        else:
            total_cat += v
    if total_cat != failed_requests:
        errs.append(f"failure_breakdown sum {total_cat} != failed_requests {failed_requests}")
    return errs


class PooledHttpWorkerClient:
    """Thread-safe persistent HTTP/1.1 connection manager (one HTTPConnection per worker thread)."""

    def __init__(self, host: str, port: int, timeout_sec: float = 5.0) -> None:
        self.host = host
        self.port = port
        self.timeout_sec = timeout_sec
        self._tls = threading.local()
        self._lock = threading.Lock()
        self._all_conns: List[http.client.HTTPConnection] = []
        self.connect_count = 0
        self.reuse_count = 0
        self.reconnect_count = 0

    def _new_conn(self) -> http.client.HTTPConnection:
        conn = http.client.HTTPConnection(self.host, self.port, timeout=self.timeout_sec)
        with self._lock:
            self._all_conns.append(conn)
            self.connect_count += 1
        return conn

    def _close_thread_conn(self) -> None:
        conn = getattr(self._tls, "conn", None)
        if conn is not None:
            try:
                conn.close()
            except Exception:
                pass
            self._tls.conn = None

    def get(self, path: str) -> Tuple[bool, Optional[str], Optional[str]]:
        conn = getattr(self._tls, "conn", None)
        reused = conn is not None
        if conn is None:
            conn = self._new_conn()
            self._tls.conn = conn
        else:
            with self._lock:
                self.reuse_count += 1

        for attempt in range(2):
            phase = "connect" if conn.sock is None else "request"
            try:
                conn.request("GET", path, headers={"Connection": "keep-alive"})
                phase = "read"
                resp = conn.getresponse()
                resp.read()
                cat = classify_http_status(resp.status)
                if cat is None:
                    return True, None, None
                return False, cat, f"HTTP {resp.status}"
            except (http.client.RemoteDisconnected, BrokenPipeError, ConnectionResetError) as exc:
                self._close_thread_conn()
                if attempt == 0 and reused:
                    with self._lock:
                        self.reconnect_count += 1
                    conn = self._new_conn()
                    self._tls.conn = conn
                    reused = False
                    continue
                return False, classify_http_exception(exc, phase=phase), f"{type(exc).__name__}: {exc}"
            except Exception as exc:
                self._close_thread_conn()
                return False, classify_http_exception(exc, phase=phase), f"{type(exc).__name__}: {exc}"

        return False, "unexpected_exception", "Exhausted connection attempts"

    def stats(self) -> Dict[str, Any]:
        with self._lock:
            total = self.connect_count + self.reuse_count
            ratio = round(self.reuse_count / total, 4) if total > 0 else 0.0
            return {
                "connect_count": self.connect_count,
                "reuse_count": self.reuse_count,
                "reconnect_count": self.reconnect_count,
                "reuse_ratio": ratio,
            }

    def close_all(self) -> None:
        with self._lock:
            conns = list(self._all_conns)
            self._all_conns.clear()
        for conn in conns:
            try:
                conn.close()
            except Exception:
                pass


def parse_proc_net_tcp(text: str) -> Dict[str, int]:
    counts = {"total": 0, "established": 0, "time_wait": 0, "listen": 0, "other": 0}
    for line in text.splitlines()[1:]:
        parts = line.strip().split()
        if len(parts) < 4:
            continue
        counts["total"] += 1
        st = parts[3].upper()
        if st == "01":
            counts["established"] += 1
        elif st == "06":
            counts["time_wait"] += 1
        elif st == "0A":
            counts["listen"] += 1
        else:
            counts["other"] += 1
    return counts


def read_linux_tcp_diagnostics(proc_root: str = "/proc") -> Dict[str, Any]:
    tcp_path = os.path.join(proc_root, "net", "tcp")
    tcp6_path = os.path.join(proc_root, "net", "tcp6")
    port_range_path = os.path.join(proc_root, "sys", "net", "ipv4", "ip_local_port_range")
    if not os.path.exists(tcp_path):
        return {"available": False, "reason": f"{tcp_path} missing"}

    res: Dict[str, Any] = {"available": True}
    try:
        with open(tcp_path, encoding="utf-8") as fp:
            res["tcp4"] = parse_proc_net_tcp(fp.read())
    except Exception as exc:
        res["tcp4_error"] = str(exc)

    if os.path.exists(tcp6_path):
        try:
            with open(tcp6_path, encoding="utf-8") as fp:
                res["tcp6"] = parse_proc_net_tcp(fp.read())
        except Exception as exc:
            res["tcp6_error"] = str(exc)

    if os.path.exists(port_range_path):
        try:
            with open(port_range_path, encoding="utf-8") as fp:
                res["ip_local_port_range"] = fp.read().strip()
        except Exception as exc:
            res["ip_local_port_range_error"] = str(exc)

    return res


def decode_caps_from_status_text(status_text: str) -> Dict[str, Any]:
    cap_eff_hex = None
    for line in status_text.splitlines():
        if line.startswith("CapEff:"):
            cap_eff_hex = line.split(":", 1)[1].strip()
            break
    if not cap_eff_hex:
        return {
            "ok": False,
            "error": "CapEff missing",
            "requested": list(REQUIRED_CAPS.keys()),
            "present": [],
            "missing": list(REQUIRED_CAPS.keys()),
        }
    mask = int(cap_eff_hex, 16)
    missing = [name for name, bit in REQUIRED_CAPS.items() if not ((mask >> bit) & 1)]
    present = [name for name, bit in REQUIRED_CAPS.items() if ((mask >> bit) & 1)]
    return {
        "ok": len(missing) == 0,
        "requested": list(REQUIRED_CAPS.keys()),
        "cap_eff_hex": cap_eff_hex,
        "present": present,
        "missing": missing,
    }


def _extract_net_prog_refs(obj: Any, found: List[Dict[str, Any]]) -> None:
    if isinstance(obj, dict):
        prog_id = obj.get("prog_id") if "prog_id" in obj else obj.get("id")
        if isinstance(prog_id, int) and ("prog_id" in obj or "attach_type" in obj or "kind" in obj or "devname" in obj):
            found.append({
                "mechanism": "net",
                "attachment_id": obj.get("id"),
                "prog_id": prog_id,
                "type": obj.get("attach_type") or obj.get("kind") or "net",
                "target": obj.get("devname") or obj.get("ifname") or "",
            })
        for v in obj.values():
            _extract_net_prog_refs(v, found)
    elif isinstance(obj, list):
        for item in obj:
            _extract_net_prog_refs(item, found)


def correlate_ebpf_attachment(
    before_progs: Any,
    after_progs: Any,
    before_links: Any,
    after_links: Any,
    before_perf: Any,
    after_perf: Any,
    before_net: Any,
    after_net: Any,
    obi_pids: Optional[Set[int]] = None,
    cmd_ok: bool = True,
    cmd_error: str = "",
) -> Dict[str, Any]:
    if not cmd_ok or not all(isinstance(x, list) for x in (before_progs, after_progs, before_links, after_links, before_perf, after_perf, before_net, after_net)):
        return {
            "classification": "UNVERIFIABLE",
            "programs_loaded": False,
            "ebpf_attached": False,
            "error": cmd_error or "bpftool inspection failed or returned non-list JSON",
            "obi_pids": sorted(obi_pids) if obi_pids else [],
            "obi_owned_program_ids": [],
            "attributed_attachments": [],
            "unattributed_attachments_count": 0,
        }

    if not obi_pids:
        return {
            "classification": "UNVERIFIABLE",
            "programs_loaded": False,
            "ebpf_attached": False,
            "error": "OBI host PID set is empty; process-level attribution impossible",
            "obi_pids": [],
            "obi_owned_program_ids": [],
            "attributed_attachments": [],
            "unattributed_attachments_count": 0,
        }

    before_prog_ids = {p["id"] for p in before_progs if isinstance(p, dict) and isinstance(p.get("id"), int)}
    new_progs = [p for p in after_progs if isinstance(p, dict) and isinstance(p.get("id"), int) and p["id"] not in before_prog_ids]
    new_prog_ids = {p["id"] for p in new_progs}

    before_link_ids = {l["id"] for l in before_links if isinstance(l, dict) and isinstance(l.get("id"), int)}
    new_links = [l for l in after_links if isinstance(l, dict) and l.get("id") not in before_link_ids]

    before_perf_keys = {json.dumps(x, sort_keys=True) for x in before_perf}
    new_perf = [x for x in after_perf if isinstance(x, dict) and json.dumps(x, sort_keys=True) not in before_perf_keys]

    # Process-level ownership: either bpftool prog.pids OR bpftool perf.pid matching obi_pids
    progs_with_pids_field = [p for p in new_progs if isinstance(p.get("pids"), list) and len(p["pids"]) > 0]
    perf_with_pid_field = [x for x in new_perf if isinstance(x.get("pid"), int) and isinstance(x.get("prog_id"), int)]

    obi_owned_prog_ids: Set[int] = set()
    for p in new_progs:
        pids_list = p.get("pids")
        if isinstance(pids_list, list) and any(
            isinstance(entry, dict) and entry.get("pid") in obi_pids for entry in pids_list
        ):
            obi_owned_prog_ids.add(p["id"])
    for perf in new_perf:
        if perf.get("pid") in obi_pids and isinstance(perf.get("prog_id"), int) and perf["prog_id"] in new_prog_ids:
            obi_owned_prog_ids.add(perf["prog_id"])

    obi_owned_progs = [p for p in new_progs if p["id"] in obi_owned_prog_ids]

    before_net_keys = {json.dumps(x, sort_keys=True) for x in before_net}
    new_net_items = [x for x in after_net if json.dumps(x, sort_keys=True) not in before_net_keys]
    new_net_refs: List[Dict[str, Any]] = []
    _extract_net_prog_refs(new_net_items, new_net_refs)

    attributed_attachments: List[Dict[str, Any]] = []
    unattributed_count = 0

    for link in new_links:
        pid = link.get("prog_id")
        if isinstance(pid, int) and pid in obi_owned_prog_ids:
            attributed_attachments.append({
                "mechanism": "bpf_link",
                "attachment_id": link.get("id"),
                "prog_id": pid,
                "type": link.get("type", "unknown"),
                "target": link.get("target_name") or link.get("tp_name") or "",
            })
        else:
            unattributed_count += 1

    for perf in new_perf:
        prog_id = perf.get("prog_id")
        proc_pid = perf.get("pid")
        # Require prog_id to be OBI-owned AND if perf entry exposes pid, it must also match obi_pids
        pid_ok = (proc_pid is None) or (proc_pid in obi_pids)
        if isinstance(prog_id, int) and prog_id in obi_owned_prog_ids and pid_ok:
            attributed_attachments.append({
                "mechanism": "perf_event",
                "attachment_id": f"{proc_pid}:{perf.get('fd')}",
                "prog_id": prog_id,
                "proc_pid": proc_pid,
                "type": perf.get("type", "perf"),
                "target": perf.get("func") or perf.get("file") or "",
            })
        else:
            unattributed_count += 1

    for ref in new_net_refs:
        if ref["prog_id"] in obi_owned_prog_ids:
            attributed_attachments.append(ref)
        else:
            unattributed_count += 1

    if new_progs and not progs_with_pids_field and not perf_with_pid_field:
        classification = "UNVERIFIABLE"
    elif len(obi_owned_prog_ids) == 0:
        classification = "NOT_ATTACHED"
    elif len(attributed_attachments) > 0:
        classification = "ATTACHED_AND_ATTRIBUTED"
    else:
        classification = "LOADED_ONLY"

    return {
        "classification": classification,
        "programs_loaded": len(obi_owned_prog_ids) > 0,
        "ebpf_attached": classification == "ATTACHED_AND_ATTRIBUTED",
        "obi_pids": sorted(obi_pids),
        "new_global_programs_count": len(new_progs),
        "obi_owned_programs_count": len(obi_owned_prog_ids),
        "obi_owned_program_ids": sorted(obi_owned_prog_ids),
        "obi_owned_programs_sample": [
            {"id": p["id"], "type": p.get("type"), "name": p.get("name", ""), "pids": p.get("pids", [])}
            for p in obi_owned_progs[:20]
        ],
        "attributed_attachments_count": len(attributed_attachments),
        "attributed_attachments": attributed_attachments[:30],
        "unattributed_attachments_count": unattributed_count,
    }


def validate_iteration_samples(
    samples: List[Dict[str, Any]],
    mode: str,
    elapsed_sec: float,
    window_start_ts: float,
    window_end_ts: float,
    sample_interval_sec: float = DEFAULT_SAMPLE_INTERVAL_SEC,
    min_samples: int = DEFAULT_MIN_SAMPLES,
    min_duration_sec: float = DEFAULT_MIN_DURATION_SEC,
    sampling_errors: Optional[List[str]] = None,
    sampler_stopped_cleanly: bool = True,
    fail_count: int = 0,
    total_requests: int = 0,
    successful_requests: int = 0,
    expected_requests: int = 0,
) -> Dict[str, Any]:
    sampling_errors = list(sampling_errors or [])
    expected_containers = ["pt-bench-go", "pt-bench-node"] + (["pt-bench-obi"] if mode == "obi" else [])
    forbidden_containers = ["pt-bench-obi"] if mode == "baseline" else []

    missing_samples = 0
    out_of_window_samples = 0
    valid_samples: List[Dict[str, Any]] = []
    timestamps: List[float] = []

    for s in samples:
        ts = s.get("ts")
        if not isinstance(ts, (int, float)) or not math.isfinite(ts):
            missing_samples += 1
            continue
        if ts < window_start_ts or ts > window_end_ts:
            out_of_window_samples += 1
            continue
        containers = s.get("containers")
        if not isinstance(containers, dict):
            missing_samples += 1
            continue
        if any(fc in containers for fc in forbidden_containers):
            sampling_errors.append(f"Forbidden container present in {mode} sample")
            missing_samples += 1
            continue
        missing_c = [c for c in expected_containers if c not in containers]
        if missing_c:
            missing_samples += 1
            continue
        valid = True
        for c in expected_containers:
            entry = containers[c]
            cpu = entry.get("cpu_pct")
            mem = entry.get("mem_usage_mib")
            if cpu is None or mem is None or not math.isfinite(cpu) or not math.isfinite(mem) or cpu < 0 or mem <= 0:
                valid = False
                break
        if not valid:
            missing_samples += 1
            continue
        valid_samples.append(s)
        timestamps.append(float(ts))

    timestamps.sort()
    intervals = [round(timestamps[i] - timestamps[i - 1], 3) for i in range(1, len(timestamps))]
    timestamp_span_sec = round(timestamps[-1] - timestamps[0], 3) if len(timestamps) >= 2 else 0.0
    min_required_span = round(min_duration_sec * 0.5, 3)
    max_allowed_gap = max(round(sample_interval_sec * 4.0, 3), 4.5)

    reasons = []
    if not sampler_stopped_cleanly:
        reasons.append("sampler thread did not stop within timeout")
    if out_of_window_samples > 0:
        reasons.append(f"out_of_window_samples={out_of_window_samples}")
    if len(valid_samples) < min_samples:
        reasons.append(f"valid_samples={len(valid_samples)} < min_required={min_samples}")
    if elapsed_sec < min_duration_sec:
        reasons.append(f"elapsed_sec={elapsed_sec} < min_duration={min_duration_sec}")
    if timestamp_span_sec < min_required_span:
        reasons.append(f"timestamp_span_sec={timestamp_span_sec} < min_required_span={min_required_span}")
    if intervals and max(intervals) > max_allowed_gap:
        reasons.append(f"max_sample_gap_sec={max(intervals)} > max_allowed_gap={max_allowed_gap}")
    if missing_samples > 0:
        reasons.append(f"missing_samples={missing_samples}")
    if len(sampling_errors) > 0:
        reasons.append(f"sampling_errors={len(sampling_errors)}")
    if fail_count > 0:
        reasons.append(f"failed_requests={fail_count}")
    if expected_requests > 0 and (total_requests != expected_requests or successful_requests + fail_count != total_requests):
        reasons.append(f"request_accounting_mismatch(total={total_requests}, ok={successful_requests}, fail={fail_count}, expected={expected_requests})")

    return {
        "measurement_valid": len(reasons) == 0,
        "invalid_reasons": reasons,
        "valid_sample_count": len(valid_samples),
        "missing_samples_count": missing_samples,
        "out_of_window_samples_count": out_of_window_samples,
        "timestamp_span_sec": timestamp_span_sec,
        "sample_timestamps": timestamps,
        "sample_intervals_sec": intervals,
        "valid_samples": valid_samples,
    }


def _count_metric_datapoints(metric_obj: Dict[str, Any]) -> int:
    for key in ("gauge", "sum", "histogram", "exponentialHistogram", "summary"):
        if key in metric_obj and isinstance(metric_obj[key], dict):
            dps = metric_obj[key].get("dataPoints", [])
            if isinstance(dps, list):
                return len(dps)
    return 0


def verify_otlp_telemetry_file(tel_path: str) -> Dict[str, Any]:
    if not os.path.exists(tel_path):
        return {
            "telemetry_ok": False,
            "telemetry_file_exists": False,
            "malformed_json_lines": 0,
            "valid_span_records": 0,
            "total_spans": 0,
            "go_workload_spans": 0,
            "node_workload_spans": 0,
            "valid_metrics_records": 0,
            "metric_data_points": 0,
            "workload_metric_data_points": 0,
            "go_metric_data_points": 0,
            "node_metric_data_points": 0,
            "discovered_services": [],
            "discovered_metric_services": [],
            "unrelated_services": [],
            "reason": "Telemetry file missing",
        }

    valid_span_records = 0
    valid_metrics_records = 0
    total_spans = 0
    metric_data_points = 0
    workload_metric_data_points = 0
    go_metric_dps = 0
    node_metric_dps = 0
    go_spans = 0
    node_spans = 0
    malformed_lines = 0
    service_names: Set[str] = set()
    metric_service_names: Set[str] = set()
    unrelated_services: Set[str] = set()
    go_trace_ids: Set[str] = set()
    node_trace_ids: Set[str] = set()

    with open(tel_path, encoding="utf-8") as fp:
        for raw_line in fp:
            line = raw_line.strip()
            if not line:
                continue
            try:
                obj = json.loads(line)
            except Exception:
                malformed_lines += 1
                continue
            if not isinstance(obj, dict):
                malformed_lines += 1
                continue

            if isinstance(obj.get("resourceSpans"), list) and len(obj["resourceSpans"]) > 0:
                rec_spans = 0
                for rs in obj["resourceSpans"]:
                    svc = ""
                    for attr in rs.get("resource", {}).get("attributes", []):
                        if attr.get("key") == "service.name":
                            svc = attr.get("value", {}).get("stringValue", "")
                    if svc:
                        service_names.add(svc)
                    for ss in rs.get("scopeSpans", []):
                        spans = ss.get("spans", [])
                        if isinstance(spans, list) and len(spans) > 0:
                            rec_spans += len(spans)
                            if svc in GO_SERVICES:
                                go_spans += len(spans)
                                for sp in spans:
                                    if isinstance(sp, dict) and sp.get("traceId"):
                                        go_trace_ids.add(str(sp["traceId"]))
                            elif svc in NODE_SERVICES:
                                node_spans += len(spans)
                                for sp in spans:
                                    if isinstance(sp, dict) and sp.get("traceId"):
                                        node_trace_ids.add(str(sp["traceId"]))
                            elif svc:
                                unrelated_services.add(svc)
                if rec_spans > 0:
                    valid_span_records += 1
                    total_spans += rec_spans

            if isinstance(obj.get("resourceMetrics"), list) and len(obj["resourceMetrics"]) > 0:
                rec_dps = 0
                rec_workload_dps = 0
                for rm in obj["resourceMetrics"]:
                    svc = ""
                    for attr in rm.get("resource", {}).get("attributes", []):
                        if attr.get("key") == "service.name":
                            svc = attr.get("value", {}).get("stringValue", "")
                    if svc:
                        metric_service_names.add(svc)
                    for sm in rm.get("scopeMetrics", []):
                        for m in sm.get("metrics", []):
                            if isinstance(m, dict):
                                dps = _count_metric_datapoints(m)
                                rec_dps += dps
                                # Strict: only exact Go or Node resource service.name counts as workload metric evidence
                                if svc in GO_SERVICES:
                                    rec_workload_dps += dps
                                    go_metric_dps += dps
                                elif svc in NODE_SERVICES:
                                    rec_workload_dps += dps
                                    node_metric_dps += dps
                                elif svc:
                                    unrelated_services.add(svc)
                if rec_dps > 0:
                    valid_metrics_records += 1
                    metric_data_points += rec_dps
                    workload_metric_data_points += rec_workload_dps

    reasons = []
    if malformed_lines > 0:
        reasons.append(f"malformed_json_lines={malformed_lines}")
    if valid_span_records == 0 or total_spans == 0:
        reasons.append("no valid OTLP span records")
    if go_spans == 0:
        reasons.append("no Go workload spans")
    if node_spans == 0:
        reasons.append("no Node workload spans")
    if valid_metrics_records == 0 or workload_metric_data_points == 0:
        reasons.append("no valid Go/Node workload OTLP metric data points")

    return {
        "telemetry_ok": len(reasons) == 0,
        "telemetry_file_exists": True,
        "malformed_json_lines": malformed_lines,
        "valid_span_records": valid_span_records,
        "total_spans": total_spans,
        "go_workload_spans": go_spans,
        "node_workload_spans": node_spans,
        "shared_trace_ids": len(go_trace_ids & node_trace_ids),
        "valid_metrics_records": valid_metrics_records,
        "metric_data_points": metric_data_points,
        "workload_metric_data_points": workload_metric_data_points,
        "go_metric_data_points": go_metric_dps,
        "node_metric_data_points": node_metric_dps,
        "discovered_services": sorted(service_names),
        "discovered_metric_services": sorted(metric_service_names),
        "unrelated_services": sorted(unrelated_services),
        "reason": "; ".join(reasons) if reasons else "OK",
    }


def _is_finite_num(v: Any) -> bool:
    return isinstance(v, (int, float)) and not isinstance(v, bool) and math.isfinite(v)


def _is_nonneg_int(v: Any) -> bool:
    return isinstance(v, int) and not isinstance(v, bool) and v >= 0


def validate_iteration_numerics(r: Dict[str, Any], label: str, mode: str) -> List[str]:
    errors: List[str] = []

    def check_field(field: str, strictly_positive: bool, optional: bool = False) -> None:
        if field not in r:
            if not optional:
                errors.append(f"{label}.{field} missing (mandatory)")
            return
        val = r[field]
        if not _is_finite_num(val):
            errors.append(f"{label}.{field}={val!r} invalid (must be finite number)")
            return
        if strictly_positive and val <= 0:
            errors.append(f"{label}.{field}={val} invalid (must be > 0)")
        elif not strictly_positive and val < 0:
            errors.append(f"{label}.{field}={val} invalid (must be >= 0)")

    check_field("app_avg_cpu_pct", strictly_positive=(mode == "baseline"))
    check_field("total_avg_cpu_pct", strictly_positive=False)
    check_field("obi_avg_cpu_pct", strictly_positive=False)
    check_field("app_peak_cpu_pct", strictly_positive=False, optional=True)
    check_field("obi_peak_cpu_pct", strictly_positive=False, optional=True)
    check_field("total_peak_cpu_pct", strictly_positive=False, optional=True)

    check_field("p50_ms", strictly_positive=True)
    check_field("p95_ms", strictly_positive=True)
    check_field("p99_ms", strictly_positive=True)
    check_field("throughput_rps", strictly_positive=True)

    check_field("app_avg_mem_mib", strictly_positive=True)
    check_field("app_peak_mem_mib", strictly_positive=True, optional=True)
    check_field("obi_avg_mem_mib", strictly_positive=(mode == "obi"))
    check_field("obi_peak_mem_mib", strictly_positive=(mode == "obi"), optional=True)
    return errors


def run_sampling_window(
    work_fn: Callable[[], Any],
    sample_fn: Callable[[], Dict[str, Any]],
    expected_containers: List[str],
    sample_interval: float = DEFAULT_SAMPLE_INTERVAL_SEC,
    join_timeout: float = 5.0,
) -> Dict[str, Any]:
    samples: List[Dict[str, Any]] = []
    sampling_errors: List[str] = []
    start_event = threading.Event()
    stop_event = threading.Event()

    def sampler() -> None:
        if not start_event.wait(timeout=30.0):
            return
        while not stop_event.is_set():
            try:
                st = sample_fn()
                t_s = time.time()
                if stop_event.is_set():
                    break
                missing = [c for c in expected_containers if c not in st]
                if missing:
                    sampling_errors.append(f"ts={round(t_s, 3)} missing containers: {missing}")
                else:
                    samples.append({"ts": round(t_s, 6), "containers": st})
            except Exception as exc:
                t_s = time.time()
                sampling_errors.append(f"ts={round(t_s, 3)} error: {exc}")
            stop_event.wait(sample_interval)

    sampler_thread = threading.Thread(target=sampler, daemon=True)
    sampler_thread.start()

    window_start_ts = time.time()
    start_event.set()
    t_start = time.perf_counter()
    try:
        work_result = work_fn()
    finally:
        elapsed_sec = time.perf_counter() - t_start
        window_end_ts = time.time()
        stop_event.set()

    sampler_thread.join(timeout=join_timeout)
    sampler_stopped_cleanly = not sampler_thread.is_alive()

    return {
        "work_result": work_result,
        "elapsed_sec": round(elapsed_sec, 3),
        "window_start_ts": window_start_ts,
        "window_end_ts": window_end_ts,
        "samples": samples,
        "sampling_errors": sampling_errors,
        "sampler_stopped_cleanly": sampler_stopped_cleanly,
    }


def _agg(runs: List[Dict[str, Any]], key: str) -> Dict[str, Any]:
    vals = [r.get(key) for r in runs]
    if not vals or any(not _is_finite_num(v) for v in vals):
        return {"mean": None, "median": None, "stdev": None, "cv_pct": None, "values": vals, "n": len(vals)}
    mean_v = statistics.mean(vals)
    stdev_v = statistics.stdev(vals) if len(vals) > 1 else 0.0
    cv_pct = round((stdev_v / mean_v) * 100.0, 2) if mean_v > 0 else None
    return {
        "mean": round(mean_v, 3),
        "median": round(statistics.median(vals), 3),
        "stdev": round(stdev_v, 3),
        "cv_pct": cv_pct,
        "values": vals,
        "n": len(vals),
    }


def _collect_sorted_iteration_files(out_dir: str, mode: str) -> Tuple[Dict[int, str], List[str]]:
    pattern = re.compile(rf"^{re.escape(mode)}_iter_(\d+)\.json$")
    by_iter: Dict[int, str] = {}
    errors: List[str] = []
    for name in os.listdir(out_dir):
        m = pattern.match(name)
        if not m:
            continue
        num = int(m.group(1))
        if num in by_iter:
            errors.append(f"Duplicate {mode} iteration number {num}: {name} vs {os.path.basename(by_iter[num])}")
        else:
            by_iter[num] = os.path.join(out_dir, name)
    return dict(sorted(by_iter.items(), key=lambda kv: kv[0])), errors


def _validate_request_accounting(r: Dict[str, Any], label: str, expected_requests: int) -> Tuple[bool, List[str]]:
    errs = []
    for field in ("total_requests", "successful_requests", "failed_requests"):
        if field not in r:
            errs.append(f"{label} missing {field}")
        elif not _is_nonneg_int(r[field]):
            errs.append(f"{label} invalid {field}={r[field]}")
    if errs:
        return False, errs
    if r["successful_requests"] + r["failed_requests"] != r["total_requests"]:
        errs.append(f"{label} accounting mismatch: {r['successful_requests']}+{r['failed_requests']}!={r['total_requests']}")
    if r["total_requests"] != expected_requests:
        errs.append(f"{label} total_requests={r['total_requests']} != expected={expected_requests}")
    if "failure_breakdown" in r:
        fb_errs = validate_failure_accounting(
            r["total_requests"], r["successful_requests"], r["failed_requests"], r["failure_breakdown"]
        )
        for e in fb_errs:
            errs.append(f"{label} {e}")
    if r["failed_requests"] > 0:
        errs.append(f"{label} had {r['failed_requests']} failed_requests")
    return len(errs) == 0, errs


def assess_benchmark(out_dir: str, expected_iterations: int, expected_requests: int, exec_order: List[str]) -> Tuple[Dict[str, Any], int]:
    base_by_idx, base_file_errs = _collect_sorted_iteration_files(out_dir, "baseline")
    obi_by_idx, obi_file_errs = _collect_sorted_iteration_files(out_dir, "obi")

    completeness_errors: List[str] = []
    completeness_errors.extend(base_file_errs)
    completeness_errors.extend(obi_file_errs)

    expected_indices = list(range(1, expected_iterations + 1))
    if list(base_by_idx.keys()) != expected_indices:
        completeness_errors.append(f"Baseline iterations mismatch: expected {expected_indices}, found {list(base_by_idx.keys())}")
    if list(obi_by_idx.keys()) != expected_indices:
        completeness_errors.append(f"OBI iterations mismatch: expected {expected_indices}, found {list(obi_by_idx.keys())}")

    base_runs: List[Dict[str, Any]] = []
    obi_runs: List[Dict[str, Any]] = []

    for idx in expected_indices:
        if idx in base_by_idx:
            path = base_by_idx[idx]
            try:
                with open(path, encoding="utf-8") as fp:
                    r = json.load(fp)
            except Exception as exc:
                completeness_errors.append(f"Malformed baseline_iter_{idx}.json: {exc}")
                continue
            if r.get("mode") != "baseline" or r.get("iteration") != idx:
                completeness_errors.append(f"Identity mismatch in {os.path.basename(path)}: mode={r.get('mode')}, iter={r.get('iteration')}")
            acct_ok, acct_errs = _validate_request_accounting(r, f"baseline_{idx}", expected_requests)
            if not acct_ok:
                completeness_errors.extend(acct_errs)
            if r.get("measurement_valid") is not True:
                completeness_errors.append(f"Invalid measurement in baseline_{idx}: {r.get('invalid_reasons')}")
            completeness_errors.extend(validate_iteration_numerics(r, f"baseline_{idx}", "baseline"))
            base_runs.append(r)

        if idx in obi_by_idx:
            path = obi_by_idx[idx]
            try:
                with open(path, encoding="utf-8") as fp:
                    r = json.load(fp)
            except Exception as exc:
                completeness_errors.append(f"Malformed obi_iter_{idx}.json: {exc}")
                continue
            if r.get("mode") != "obi" or r.get("iteration") != idx:
                completeness_errors.append(f"Identity mismatch in {os.path.basename(path)}: mode={r.get('mode')}, iter={r.get('iteration')}")
            acct_ok, acct_errs = _validate_request_accounting(r, f"obi_{idx}", expected_requests)
            if not acct_ok:
                completeness_errors.extend(acct_errs)
            if r.get("measurement_valid") is not True:
                completeness_errors.append(f"Invalid measurement in obi_{idx}: {r.get('invalid_reasons')}")
            completeness_errors.extend(validate_iteration_numerics(r, f"obi_{idx}", "obi"))
            obi_runs.append(r)

    ebpf_errors = []
    for idx in expected_indices:
        att_path = os.path.join(out_dir, f"iter-{idx}_ebpf_attachment.json")
        if not os.path.exists(att_path):
            ebpf_errors.append(f"Missing {os.path.basename(att_path)}")
        else:
            with open(att_path, encoding="utf-8") as fp:
                att = json.load(fp)
            if att.get("classification") != "ATTACHED_AND_ATTRIBUTED":
                ebpf_errors.append(f"iter-{idx} eBPF classification={att.get('classification')}")

    telemetry_report = verify_otlp_telemetry_file(os.path.join(out_dir, "otelcol-out", "telemetry.json"))
    iterations_complete = (len(completeness_errors) == 0 and len(base_runs) == expected_iterations and len(obi_runs) == expected_iterations)

    b_cpu = _agg(base_runs, "app_avg_cpu_pct") if iterations_complete else {"mean": None, "median": None, "stdev": None, "cv_pct": None, "values": [], "n": len(base_runs)}
    o_cpu = _agg(obi_runs, "total_avg_cpu_pct") if iterations_complete else {"mean": None, "median": None, "stdev": None, "cv_pct": None, "values": [], "n": len(obi_runs)}
    o_obi_only_cpu = _agg(obi_runs, "obi_avg_cpu_pct") if iterations_complete else {"mean": None, "median": None, "stdev": None, "cv_pct": None, "values": [], "n": len(obi_runs)}
    b_p50 = _agg(base_runs, "p50_ms") if iterations_complete else {"mean": None, "median": None, "stdev": None, "cv_pct": None, "values": [], "n": len(base_runs)}
    o_p50 = _agg(obi_runs, "p50_ms") if iterations_complete else {"mean": None, "median": None, "stdev": None, "cv_pct": None, "values": [], "n": len(obi_runs)}
    b_p95 = _agg(base_runs, "p95_ms") if iterations_complete else {"mean": None, "median": None, "stdev": None, "cv_pct": None, "values": [], "n": len(base_runs)}
    o_p95 = _agg(obi_runs, "p95_ms") if iterations_complete else {"mean": None, "median": None, "stdev": None, "cv_pct": None, "values": [], "n": len(obi_runs)}
    b_p99 = _agg(base_runs, "p99_ms") if iterations_complete else {"mean": None, "median": None, "stdev": None, "cv_pct": None, "values": [], "n": len(base_runs)}
    o_p99 = _agg(obi_runs, "p99_ms") if iterations_complete else {"mean": None, "median": None, "stdev": None, "cv_pct": None, "values": [], "n": len(obi_runs)}
    b_rps = _agg(base_runs, "throughput_rps") if iterations_complete else {"mean": None, "median": None, "stdev": None, "cv_pct": None, "values": [], "n": len(base_runs)}
    o_rps = _agg(obi_runs, "throughput_rps") if iterations_complete else {"mean": None, "median": None, "stdev": None, "cv_pct": None, "values": [], "n": len(obi_runs)}
    b_mem = _agg(base_runs, "app_avg_mem_mib") if iterations_complete else {"mean": None, "median": None, "stdev": None, "cv_pct": None, "values": [], "n": len(base_runs)}
    o_mem = _agg(obi_runs, "obi_avg_mem_mib") if iterations_complete else {"mean": None, "median": None, "stdev": None, "cv_pct": None, "values": [], "n": len(obi_runs)}

    total_failures = sum(r["failed_requests"] for r in base_runs + obi_runs if _is_nonneg_int(r.get("failed_requests")))
    total_sampling_errors = sum(len(r.get("sampling_errors", [])) for r in base_runs + obi_runs)
    failure_totals = empty_failure_breakdown()
    for r in base_runs + obi_runs:
        fb = r.get("failure_breakdown")
        if isinstance(fb, dict):
            for k in FAILURE_CATEGORIES:
                v = fb.get(k, 0)
                if _is_nonneg_int(v):
                    failure_totals[k] += v

    sample_sources = {r.get("cpu_source") for r in base_runs + obi_runs if r.get("cpu_source")}
    if sample_sources == {"cgroup_v2_usage_usec"}:
        cpu_basis = "Direct Linux cgroup v2 cpu.stat (usage_usec delta) + /proc/<pid>/stat + /proc/stat host CPU%"
        mem_basis = "Direct Linux cgroup v2 memory.current (MiB)"
    else:
        cpu_basis = "Periodic ~0.5s docker stats CPU% (across host vCPUs; 100% = 1 vCPU) + /proc/stat host CPU% + cgroup v2 throttling"
        mem_basis = "docker stats container memory usage (MiB; NOT process VmRSS)"

    numeric_errors = []
    if iterations_complete:
        if not _is_finite_num(b_cpu["mean"]) or b_cpu["mean"] <= 0:
            numeric_errors.append(f"Baseline CPU mean invalid: {b_cpu['mean']}")
        if not _is_finite_num(o_cpu["mean"]) or o_cpu["mean"] < 0:
            numeric_errors.append(f"OBI total CPU mean invalid: {o_cpu['mean']}")
        for label, agg_obj in (("b_p50", b_p50), ("o_p50", o_p50), ("b_p95", b_p95), ("o_p95", o_p95), ("b_p99", b_p99), ("o_p99", o_p99), ("b_rps", b_rps), ("o_rps", o_rps)):
            if not _is_finite_num(agg_obj["mean"]) or agg_obj["mean"] <= 0:
                numeric_errors.append(f"{label} mean invalid (must be > 0): {agg_obj['mean']}")

    cpu_overhead_pct = None
    p95_overhead_pct = None
    p50_overhead_pct = None
    p99_overhead_pct = None
    rps_change_pct = None
    variance_note = "Shared GitHub-hosted VM environment; results are not bare-metal dedicated hardware."

    if ebpf_errors:
        status = "BLOCKED"
        exit_code = 2
        reason = "eBPF process-level attachment verification failed: " + "; ".join(ebpf_errors)
    elif not telemetry_report["telemetry_ok"]:
        status = "BLOCKED"
        exit_code = 2
        reason = "Strict OTLP telemetry verification failed: " + telemetry_report["reason"]
    elif not iterations_complete:
        status = "FAIL"
        exit_code = 1
        reason = "Iteration completeness or request accounting failed: " + "; ".join(completeness_errors)
    elif numeric_errors:
        status = "FAIL"
        exit_code = 1
        reason = "Numerical validation failed: " + "; ".join(numeric_errors)
    else:
        cpu_overhead_pct = round(((o_cpu["mean"] - b_cpu["mean"]) / b_cpu["mean"]) * 100.0, 2)
        p95_overhead_pct = round(((o_p95["mean"] - b_p95["mean"]) / b_p95["mean"]) * 100.0, 2)
        p50_overhead_pct = round(((o_p50["mean"] - b_p50["mean"]) / b_p50["mean"]) * 100.0, 2)
        p99_overhead_pct = round(((o_p99["mean"] - b_p99["mean"]) / b_p99["mean"]) * 100.0, 2)
        rps_change_pct = round(((o_rps["mean"] - b_rps["mean"]) / b_rps["mean"]) * 100.0, 2)

        high_variance = (
            (b_cpu["cv_pct"] is not None and b_cpu["cv_pct"] > 10.0)
            or (o_cpu["cv_pct"] is not None and o_cpu["cv_pct"] > 10.0)
            or (b_p95["cv_pct"] is not None and b_p95["cv_pct"] > 10.0)
            or (o_p95["cv_pct"] is not None and o_p95["cv_pct"] > 10.0)
        )
        if high_variance:
            variance_note = "HIGH_VARIANCE_QUALIFICATION: Shared runner CV > 10% observed; arithmetic mean below 2% should be interpreted with runner variance in mind."

        if cpu_overhead_pct < 2.0 and p95_overhead_pct < 2.0 and total_failures == 0:
            status = "PASS"
            exit_code = 0
            reason = "CPU overhead < 2%, p95 latency overhead < 2%, 0 failed requests, complete iterations, process-attributed eBPF attachment, and Go/Node OTLP spans & metrics verified."
        else:
            status = "FAIL"
            exit_code = 1
            reason = f"Acceptance threshold exceeded or failures observed: cpu_overhead={cpu_overhead_pct}%, p95_overhead={p95_overhead_pct}%, failures={total_failures}."

    assessment = {
        "status": status,
        "reason": reason,
        "variance_qualification": variance_note,
        "execution_order": exec_order,
        "iteration_completeness": {
            "expected_iterations": expected_iterations,
            "baseline_found": len(base_runs),
            "obi_found": len(obi_runs),
            "complete": iterations_complete,
            "errors": completeness_errors,
        },
        "cpu_measurement_basis": cpu_basis,
        "memory_measurement_basis": mem_basis,
        "telemetry_verification": telemetry_report,
        "baseline": {"cpu_pct": b_cpu, "p50_ms": b_p50, "p95_ms": b_p95, "p99_ms": b_p99, "throughput_rps": b_rps, "app_container_mem_mib": b_mem},
        "obi": {"total_cpu_pct": o_cpu, "obi_only_cpu_pct": o_obi_only_cpu, "p50_ms": o_p50, "p95_ms": o_p95, "p99_ms": o_p99, "throughput_rps": o_rps, "obi_container_mem_mib": o_mem},
        "overhead": {
            "cpu_overhead_pct": cpu_overhead_pct,
            "p50_overhead_pct": p50_overhead_pct,
            "p95_overhead_pct": p95_overhead_pct,
            "p99_overhead_pct": p99_overhead_pct,
            "throughput_change_pct": rps_change_pct,
            "total_failed_requests": total_failures,
            "failure_breakdown_totals": failure_totals,
            "total_sampling_errors": total_sampling_errors,
            "numeric_errors": numeric_errors,
        },
    }
    return assessment, exit_code


def write_summary_md(assessment: Dict[str, Any], path: str) -> None:
    ic = assessment["iteration_completeness"]
    tv = assessment["telemetry_verification"]
    ov = assessment["overhead"]
    with open(path, "w", encoding="utf-8") as fp:
        fp.write("# Phase 13D-3 Native Linux OBI Benchmark Summary\n\n")
        fp.write(f"- **Status:** {assessment['status']}\n")
        fp.write(f"- **Reason:** {assessment['reason']}\n")
        fp.write(f"- **Variance Qualification:** {assessment['variance_qualification']}\n")
        fp.write(f"- **Iteration Completeness:** {ic['baseline_found']}/{ic['expected_iterations']} baseline, {ic['obi_found']}/{ic['expected_iterations']} OBI (complete={ic['complete']})\n")
        fp.write(f"- **Execution Order:** `{', '.join(assessment['execution_order'])}`\n")
        fp.write(f"- **Discovered OTLP Services:** `{tv['discovered_services']}` (go_spans={tv['go_workload_spans']}, node_spans={tv['node_workload_spans']}, shared_trace_ids={tv.get('shared_trace_ids', 0)}, valid_metrics_records={tv['valid_metrics_records']}, go_dps={tv['go_metric_data_points']}, node_dps={tv['node_metric_data_points']})\n")
        fp.write(f"- **CPU Overhead:** {ov['cpu_overhead_pct']}% (Target: < 2.0%)\n")
        fp.write(f"- **p95 Latency Overhead:** {ov['p95_overhead_pct']}% (Target: < 2.0%)\n")
        fp.write(f"- **p50 / p99 Overhead:** {ov['p50_overhead_pct']}% / {ov['p99_overhead_pct']}%\n")
        fp.write(f"- **Throughput Change:** {ov['throughput_change_pct']}%\n")
        fp.write(f"- **OBI Container Memory Mean (docker stats):** {assessment['obi']['obi_container_mem_mib']['mean']} MiB\n")
        fp.write(f"- **Failed Requests / Sampling Errors:** {ov['total_failed_requests']} / {ov['total_sampling_errors']}\n")
