#!/usr/bin/env python3
import pathlib,tempfile,unittest,importlib.util
spec=importlib.util.spec_from_file_location('gate',pathlib.Path(__file__).with_name('verify-live-location-journal-device.py'));gate=importlib.util.module_from_spec(spec);spec.loader.exec_module(gate)
class GateTest(unittest.TestCase):
    def fixture(self,xml):
        with tempfile.TemporaryDirectory() as tmp:
            if xml is not None:pathlib.Path(tmp,'TEST-fixture.xml').write_text(xml)
            gate.verify(tmp)
    def row(self,body='',klass=gate.EXPECTED_CLASS,method=gate.EXPECTED_METHOD):return f'<testcase classname="{klass}" name="{method}">{body}</testcase>'
    def test_exact(self):self.fixture('<testsuite tests="1" failures="0" errors="0">'+self.row()+'</testsuite>')
    def test_missing(self):
        with self.assertRaises(ValueError):self.fixture(None)
    def test_skipped(self):
        with self.assertRaises(ValueError):self.fixture('<testsuite>'+self.row('<skipped/>')+'</testsuite>')
    def test_failure(self):
        with self.assertRaises(ValueError):self.fixture('<testsuite failures="1">'+self.row()+'</testsuite>')
    def test_wrong(self):
        with self.assertRaises(ValueError):self.fixture('<testsuite>'+self.row(method='wrong')+'</testsuite>')
    def test_duplicate(self):
        with self.assertRaises(ValueError):self.fixture('<testsuite>'+self.row()+self.row()+'</testsuite>')
if __name__=='__main__':unittest.main()
