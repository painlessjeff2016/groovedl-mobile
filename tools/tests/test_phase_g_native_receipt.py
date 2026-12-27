"""Receipt guard tests use synthetic metadata, never a device or runtime."""
import copy
import importlib.util
import unittest
from pathlib import Path
spec = importlib.util.spec_from_file_location('native_receipt', Path(__file__).resolve().parents[1] / 'phase_g/verify_native_receipt.py')
v = importlib.util.module_from_spec(spec)
spec.loader.exec_module(v)
SHA = 'a' * 40
HASH = 'b' * 64

def fixture():
    return {'android_commit': SHA, 'server_commit': v.PIN, 'tracked_source_dirty': False,
            'development_only': False, 'development_method': None, 'result': 'passed', 'cleanup': True,
            'physical_device': 'NOT_RUN', 'fixture_device': {'fresh_avd': 'phase_e_integration'},
            'dependency_lock_sha256': v.LOCK, 'schema_lock_sha256': HASH, 'binary_sha256': HASH,
            'credential_domain_violations': 0, 'fixture_control_errors': 0, 'proxy_errors': [],
            'categories': dict(v.EXPECTED, network_schema_validated=2671),
            'g_uid_inventory': [{'stage': stage, 'uids': {p: {v.NORMAL:10001,v.TARGET:10002,v.TEST:10003}[p] for p in pilots|{v.NORMAL}}} for stage,pilots in v.UID_STAGES],
            'rust-http.jsonl': {'retained': False, 'sha256': HASH, 'records': 1},
            'network.jsonl': {'retained': False, 'sha256': HASH, 'records': 2671},
            'apk_sha256': {str(i): HASH for i in range(3)}, 'g_upgrade_artifact_sha256': [HASH] * 3}

class ReceiptTests(unittest.TestCase):
    def test_full_receipt_counts_exclude_held_seeds(self):
        self.assertEqual(v.verify(fixture(), SHA)['native_methods_and_verifiers'], 146)
        self.assertEqual(v.verify(fixture(), SHA)['held_seeds_excluded'], 14)
        self.assertEqual(v.verify(fixture(), SHA)['uid_inventory_checks'], 6)
    def test_wrong_pin_partial_run_failure_or_unclean_state_rejected(self):
        for key, value in [('server_commit', 'c' * 40), ('android_commit', 'c' * 40), ('development_only', True), ('cleanup', False), ('tracked_source_dirty', True), ('physical_device', 'PASS'), ('credential_domain_violations', 1), ('failed_native_suites', ['failure'])]:
            with self.subTest(key=key):
                receipt = fixture()
                receipt[key] = value
                with self.assertRaises(ValueError):
                    v.verify(receipt, SHA)
    def test_skips_or_missing_category_rejected(self):
        for key in v.EXPECTED:
            with self.subTest(key=key):
                receipt = fixture()
                del receipt['categories'][key]
                with self.assertRaises(ValueError):
                    v.verify(receipt, SHA)
        receipt = fixture()
        receipt['categories']['native_method_executions'] -= 1
        with self.assertRaises(ValueError):
            v.verify(receipt, SHA)

    def test_incomplete_invalid_colliding_or_unstable_uid_evidence_rejected(self):
        bad = []
        r = fixture(); del r['g_uid_inventory']; bad.append(r)
        r = fixture(); r['g_uid_inventory'].pop(); bad.append(r)
        r = fixture(); r['g_uid_inventory'][0]['stage']='after-test'; bad.append(r)
        r = fixture(); r['g_uid_inventory'][2]['uids'].pop(v.TEST); bad.append(r)
        r = fixture(); r['g_uid_inventory'][2]['uids'][v.TEST]=10002; bad.append(r)
        for uid in [None,True,9999,20000,110003]:
            r = fixture(); r['g_uid_inventory'][2]['uids'][v.TEST]=uid; bad.append(r)
        r = fixture(); r['g_uid_inventory'][-1]['uids'][v.NORMAL]=10004; bad.append(r)
        r = fixture(); r['g_uid_inventory'][-1]['uids'][v.TARGET]=10004; bad.append(r)
        for r in bad:
            with self.assertRaises(ValueError): v.verify(r, SHA)
