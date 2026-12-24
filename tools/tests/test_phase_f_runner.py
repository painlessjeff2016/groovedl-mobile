"""Invalid fixture modes must fail before source inspection or service/emulator setup."""
from pathlib import Path
import subprocess
import sys
import unittest

ROOT=Path(__file__).resolve().parents[2]
class PhaseFRunnerSafetyTests(unittest.TestCase):
    def rejected(self,extra,message):
        command=[sys.executable,str(ROOT/'tools/phase_e_integration.py'),'--server-source','/missing-phase-f-fixture','--sdk','/missing-sdk','--jdk','/missing-jdk','--avdmanager','/missing-avdmanager','--serial','emulator-5582','--avd','phase_e_integration','--confirm-fixture-only',*extra]
        result=subprocess.run(command,cwd=ROOT,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,timeout=10,text=True)
        self.assertNotEqual(result.returncode,0);self.assertIn(message,result.stdout)
        self.assertNotIn('Private receipts:',result.stdout);self.assertNotIn('Fixture command failed',result.stdout)
    def test_development_mode_does_not_imply_product_scope(self):
        self.rejected(['--phase-f-only'],'--phase-f-only requires --phase-f')
    def test_filtered_method_cannot_be_reported_as_full_validation(self):
        self.rejected(['--phase-f','--phase-f-method','settingsComponentDrivesIdentityOwnershipPreviewDispatcherAndProjection'],'--phase-f-method requires --phase-f-only')
    def test_pilot_install_requires_full_explicit_product_scope(self):
        self.rejected(['--phase-f','--phase-f-only','--pilot-smoke'],'--pilot-smoke requires full --phase-f validation')
