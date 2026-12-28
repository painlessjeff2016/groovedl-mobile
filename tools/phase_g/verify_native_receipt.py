#!/usr/bin/env python3
"""Fail-closed acceptance of the complete disposable A–G native run receipt."""
import argparse
import json
import re
from pathlib import Path

PIN = 'fe5ed58d7b0b38e69e45e6a6bfd42eaeb43c11bb'
EXPECTED = {
    'rust_tests': 47,
    'schema_reference_commands': 4,
    'native_method_executions': 112,
    'phase_f_product_methods': 13,
    'phase_f_process_verifiers': 1,
    'phase_g_recovery_methods': 4,
    'phase_e_process_verifiers': 7,
    'ad_app_methods': 79,
    'ad_foundation_methods': 18,
    'ad_process_verifiers': 10,
    'ad_held_seeds': 6,
    'held_seeds': 8,
    'gated_pilot_cold_launches': 2,
    'g_disposable_upgrade_checks': 4,
    'g_disposable_run_as_transfer': 1,
    'g_main_session_preservation_checks': 2,
    'g_main_session_fixture_seeds': 1,
    'g_positive_uid_inventory_checks': 6,
    'g_bootstrap_initialization_checks': 1,
}
NORMAL = 'org.groovedl.android'
TARGET = NORMAL + '.physicalpilot'
TEST = TARGET + '.test'
UID_STAGES = [('before-install', set()), ('after-baseline', {TARGET}),
              ('after-test', {TARGET, TEST}), ('before-upgrade', {TARGET, TEST}),
              ('after-upgrade', {TARGET, TEST}), ('after-reopen', {TARGET, TEST})]
LOCK = 'd79d517f05b50f42767532cce0ceca99c3dd795c5c4d4d3b705c19d1f3f9d0e1'

def need(value, label):
    if not value:
        raise ValueError('Native receipt rejected: ' + label)

def digest(value):
    return isinstance(value, str) and bool(re.fullmatch('[a-f0-9]{64}', value))

def verify(receipt, android_commit):
    need(bool(re.fullmatch('[a-f0-9]{40}', android_commit)), 'expected Android SHA')
    need(receipt.get('android_commit') == android_commit and receipt.get('server_commit') == PIN, 'exact source pins')
    need(receipt.get('tracked_source_dirty') is False and receipt.get('development_only') is False and receipt.get('development_method') is None, 'clean full source')
    need(receipt.get('result') == 'passed' and receipt.get('cleanup') is True, 'result and cleanup')
    need(receipt.get('physical_device') == 'NOT_RUN' and receipt.get('fixture_device', {}).get('fresh_avd') == 'phase_e_integration', 'disposable emulator only')
    need(receipt.get('dependency_lock_sha256') == LOCK and digest(receipt.get('schema_lock_sha256')) and digest(receipt.get('binary_sha256')), 'locked build provenance')
    need(not receipt.get('failed_native_suites'), 'failed native suites')
    for key in ('credential_domain_violations', 'fixture_control_errors', 'proxy_errors'):
        need(key in receipt and not receipt[key], key)
    counts = receipt.get('categories', {})
    for key, expected in EXPECTED.items():
        need(type(counts.get(key)) is int and counts[key] == expected, key)
    need(type(counts.get('network_schema_validated')) is int and counts['network_schema_validated'] > 0, 'actual network schemas')
    for name in ('rust-http.jsonl', 'network.jsonl'):
        evidence = receipt.get(name, {})
        need(evidence.get('retained') is False and digest(evidence.get('sha256')) and type(evidence.get('records')) is int and evidence['records'] > 0, name)
    need(len(receipt.get('apk_sha256', {})) == 3 and all(digest(v) for v in receipt['apk_sha256'].values()), 'APK provenance')
    need(len(receipt.get('g_upgrade_artifact_sha256', [])) == 3 and all(digest(v) for v in receipt['g_upgrade_artifact_sha256']), 'upgrade provenance')
    inventories = receipt.get('g_uid_inventory')
    need(isinstance(inventories, list) and len(inventories) == len(UID_STAGES), 'complete UID inventories')
    stable = {}
    for row, (stage, pilots) in zip(inventories, UID_STAGES):
        need(isinstance(row, dict) and set(row) == {'stage', 'uids'} and row['stage'] == stage, 'UID stage')
        values = row['uids']
        need(isinstance(values, dict) and set(values) == pilots | {NORMAL}, 'positive installed UID evidence')
        need(all(type(uid) is int and 10000 <= uid <= 19999 for uid in values.values()), 'application UID evidence')
        need(len(set(values.values())) == len(values), 'pairwise UID separation')
        for package, uid in values.items():
            need(stable.get(package, uid) == uid, 'UID changed during upgrade')
            stable[package] = uid
    return {'native_methods_and_verifiers': counts['native_method_executions'] + counts['ad_foundation_methods'] + counts['ad_process_verifiers'] + counts['g_disposable_upgrade_checks'] + counts['g_main_session_preservation_checks'] + counts['g_bootstrap_initialization_checks'], 'uid_inventory_checks': len(inventories), 'additional_fixture_seeds_excluded': counts['g_main_session_fixture_seeds'], 'held_seeds_excluded': counts['held_seeds'] + counts['ad_held_seeds'], 'network_schema_validated': counts['network_schema_validated'], 'physical': 'NOT_RUN'}

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('receipt', type=Path)
    parser.add_argument('--android-commit', required=True)
    args = parser.parse_args()
    need(not (args.receipt.parent / 'private').exists(), 'private fixture must be removed')
    print(json.dumps(verify(json.loads(args.receipt.read_text()), args.android_commit), sort_keys=True))

if __name__ == '__main__':
    main()
