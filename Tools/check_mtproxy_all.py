#!/usr/bin/env python3
from pathlib import Path

import zasto_sources  # reads the files together with what was moved out of them
import subprocess
import sys


ROOT = Path(__file__).resolve().parents[1]

CHECKS = [
    "check_direct_transport_isolation.py",
    "check_connection_socket_state_machine_rewrite.py",
    "check_tgnet_network_type_access.py",
    "check_mtproxy_module_boundary.py",
    "build_mtproxy_host.py",
    "check_mtproxy_options_contract.py",
    "check_mtproxy_jni_bridge_contract.py",
    "check_mtproxy_policy_extraction.py",
    "check_mtproxy_faketls_path.py",
    "check_mtproxy_tls_profile_ui.py",
    "check_mtproxy_clienthello_fragmentation.py",
    "check_mtproxy_connection_pattern_modes.py",
    "check_mtproxy_global_handshake_budget.py",
    "check_mtproxy_media_startup_fanout.py",
    "check_mtproxy_startup_cover.py",
    "check_mtproxy_data_layers.py",
    "check_mtproxy_endpoint_resilience_layers.py",
    "check_mtproxy_plain_dd_lifecycle.py",
    "check_mtproxy_datapath_failure.py",
    "check_mtproxy_phase_contract.py",
    "check_mtproxy_phase_classification.py",
    "check_mtproxy_compatibility_ladder_broad.py",
    "check_mtproxy_compatibility_recipe.py",
    "check_mtproxy_resilience_contract.py",
    "check_mtproxy_rotation_and_soft_mux.py",
    "check_mtproxy_transport_state.py",
    "check_mtproxy_runtime_log_contract.py",
    "check_mtproxy_ui_stage_backpressure.py",
    "check_proxy_connection_live_stages.py",
    "check_proxy_control_plane_policy.py",
    "check_proxy_lifecycle_ownership.py",
    "check_proxy_usable_success_hold.py",
    "check_proxy_dns_visible_debounce.py",
    "check_dns_resolver_fallback.py",
    "check_mtproto_partial_packet_log.py",
    "check_debug_parser_unmapped_logs.py",
    "check_buffer_pool_pressure.py",
    "check_log_event_atomicity.py",
    "check_mtproxy_tlparse_upload_context.py",
    "check_proxy_rotation_engine.py",
    "check_proxy_rotation_behavior.py",
    "check_proxy_check_diagnostics.py",
    "check_proxy_ui_messages.py",
    "check_proxy_check_scheduler.py",
    "check_proxy_check_lifecycle.py",
    "check_mtproxy_control_plane_one_pass.py",
    "check_mtproxy_faketls_budget.py",
    "check_mtproxy_probe_coordinator.py",
    "check_mtproxy_verdict_reducer.py",
    "check_mtproxy_analyzer.py",
    "check_web_proxy_isolation.py",
    "check_pathtest_stealth_gate.py",
]

STAGE1_FREEZE_CHECKS = {
    "check_mtproxy_compatibility_recipe.py",
    "check_mtproxy_probe_coordinator.py",
    "check_proxy_control_plane_policy.py",
    "check_proxy_rotation_behavior.py",
}

STAGE1_EXTRACTION_CHECKS = {
    "check_mtproxy_faketls_path.py",
}

STAGE1_RUNTIME_EXTRACTION_CHECKS = {
    "check_mtproxy_control_plane_one_pass.py",
    "check_proxy_rotation_behavior.py",
    "check_proxy_usable_success_hold.py",
}


def validate_check_list() -> None:
    expected = {
        path.name
        for path in (ROOT / "Tools").glob("check_mtproxy_*.py")
        if path.name != "check_mtproxy_all.py"
    }
    configured = set(CHECKS)
    missing = sorted(expected - configured)
    stale = sorted(
        check
        for check in configured
        if check.startswith("check_mtproxy_") and not (ROOT / "Tools" / check).exists()
    )
    if missing or stale:
        if missing:
            print("Missing MTProxy checks in check_mtproxy_all.py:", file=sys.stderr)
            for check in missing:
                print(f" - {check}", file=sys.stderr)
        if stale:
            print("Stale MTProxy checks in check_mtproxy_all.py:", file=sys.stderr)
            for check in stale:
                print(f" - {check}", file=sys.stderr)
        raise SystemExit(1)
    missing_freeze = sorted(STAGE1_FREEZE_CHECKS - configured)
    if missing_freeze:
        print("Missing Stage 1 freeze checks in check_mtproxy_all.py:", file=sys.stderr)
        for check in missing_freeze:
            print(f" - {check}", file=sys.stderr)
        raise SystemExit(1)
    missing_extraction = sorted(STAGE1_EXTRACTION_CHECKS - configured)
    if missing_extraction:
        print("Missing Stage 1 extraction checks in check_mtproxy_all.py:", file=sys.stderr)
        for check in missing_extraction:
            print(f" - {check}", file=sys.stderr)
        raise SystemExit(1)
    missing_runtime_extraction = sorted(STAGE1_RUNTIME_EXTRACTION_CHECKS - configured)
    if missing_runtime_extraction:
        print("Missing Stage 1 runtime extraction checks in check_mtproxy_all.py:", file=sys.stderr)
        for check in missing_runtime_extraction:
            print(f" - {check}", file=sys.stderr)
        raise SystemExit(1)


def main() -> int:
    validate_check_list()
    failed = []
    for check in CHECKS:
        path = ROOT / "Tools" / check
        print(f"==> {check}", flush=True)
        result = subprocess.run([sys.executable, str(path)], cwd=ROOT)
        if result.returncode != 0:
            failed.append((check, result.returncode))
    if failed:
        print("\nMTProxy guard suite failed:", file=sys.stderr)
        for check, code in failed:
            print(f" - {check}: exit {code}", file=sys.stderr)
        return 1
    print("\nMTProxy guard suite passed.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
