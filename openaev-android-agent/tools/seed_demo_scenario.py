#!/usr/bin/env python3
"""Seed the "OTP Thief" ATT&CK Mobile demo scenario in an OpenAEV tenant.

The attack patterns and the 9 mobile payloads are seeded by the backend datapacks
(V20261202_Mobile_attack_patterns, V20261203_Mobile_payloads) once ANDROID_AGENT is on.
This script builds the *scenario* on top of them, because a scenario targets assets (an
Android endpoint that does not exist at boot) and so does not belong in a datapack.

    python3 seed_demo_scenario.py --url http://127.0.0.1:8080 \
        --token <admin-or-installer-token> --tenant <tenant-id>

It is idempotent-ish: re-running creates another scenario. Delete the old one first if needed.
"""
import argparse
import json
import sys
import urllib.request

# (payload name as seeded, offset seconds) — the ordered kill chain.
CHAIN = [
    ("Android - Sandbox / Emulator Evasion", 0),
    ("Android - System Information Discovery", 30),
    ("Android - Software Discovery (installed packages)", 60),
    ("Android - Accessibility Services Recon", 90),
    ("Android - Notification Listeners Recon", 120),
    ("Android - Contacts Access (capability proof)", 150),
    ("Android - SMS Access (capability proof)", 180),
    ("Android - Notification Access (capability proof)", 210),
]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--url", default="http://127.0.0.1:8080")
    ap.add_argument("--token", required=True)
    ap.add_argument("--tenant", required=True)
    args = ap.parse_args()

    headers = {
        "Authorization": "Bearer " + args.token,
        "X-Tenant-Ids": args.tenant,
        "Content-Type": "application/json",
    }

    def call(path, body, method="POST"):
        req = urllib.request.Request(
            args.url + path, data=json.dumps(body).encode(), headers=headers, method=method
        )
        return json.load(urllib.request.urlopen(req, timeout=30))

    # Resolve the mobile payloads' injector contracts by label.
    contracts = {}
    for c in call("/api/injector_contracts/search", {"page": 0, "size": 100, "textSearch": "Android -"}).get("content", []):
        label = (c.get("injector_contract_labels") or {}).get("en")
        if label:
            contracts[label] = c.get("injector_contract_id")
    missing = [name for name, _ in CHAIN if name not in contracts]
    if missing:
        sys.exit("Missing payloads (seed them via the datapack first): " + ", ".join(missing))

    # Target any enrolled Android endpoint; the scenario still seeds with no target otherwise.
    endpoints = call(
        "/api/endpoints/search",
        {"page": 0, "size": 50, "filterGroup": {"mode": "and", "filters": [
            {"key": "endpoint_platform", "mode": "and", "operator": "eq", "values": ["Android"]}]}},
    ).get("content", [])
    assets = [e["asset_id"] for e in endpoints]
    print("Android endpoints targeted:", len(assets))

    scenario = call("/api/scenarios", {
        "scenario_name": "Mobile — OTP Thief (ATT&CK Mobile demo)",
        "scenario_description": "Simulated mobile malware kill chain on an Android endpoint: evade "
        "analysis, fingerprint the device, enumerate the abuse surface, then exercise access to "
        "contacts, SMS and notifications. Each step is tagged ATT&CK Mobile so the MTD/MDM can be "
        "checked for detection.",
        "scenario_severity": "high",
        "scenario_category": "attack-scenario",
    })
    sid = scenario["scenario_id"]
    print("scenario:", sid)

    for i, (name, offset) in enumerate(CHAIN, 1):
        call("/api/scenarios/%s/injects" % sid, {
            "inject_title": "%d. %s" % (i, name),
            "inject_injector_contract": contracts[name],
            "inject_depends_duration": offset,
            "inject_assets": assets,
            "inject_content": {"obfuscator": "plain-text"},
        })
        print("  +%4ds  %s" % (offset, name))

    print("Done. Open the scenario in OpenAEV and launch it against the Android endpoint.")


if __name__ == "__main__":
    main()
