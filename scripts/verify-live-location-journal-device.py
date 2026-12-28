#!/usr/bin/env python3
"""Independent exact inventory: actual AndroidKeyStore durability, no sensor claim."""
from pathlib import Path
import sys
import xml.etree.ElementTree as ET
EXPECTED_CLASS = 'io.loom.next.session.ForegroundLiveLocationCustodyTest'
EXPECTED_METHOD = 'actualAndroidKeystoreRestoresStopLiabilityWithoutReplayingPoint'
def verify(directory):
    files = sorted(Path(directory).rglob('TEST-*.xml'))
    if not files:
        raise ValueError('Missing actual Android live journal XML')
    observed = []
    for file in files:
        tree = ET.parse(file)
        for suite in tree.iter('testsuite'):
            if any(int(suite.get(key, '0')) != 0 for key in ('failures','errors','skipped','disabled')):
                raise ValueError('Nonpassing Android live journal suite')
        for case in tree.iter('testcase'):
            if any(case.find(tag) is not None for tag in ('error','failure','skipped')):
                raise ValueError('Nonpassing Android live journal method')
            observed.append((case.get('classname'),case.get('name')))
    if observed != [(EXPECTED_CLASS,EXPECTED_METHOD)]:
        raise ValueError('Unexpected, duplicate or missing Android live journal inventory')
if __name__ == '__main__':
    if len(sys.argv)!=2: raise SystemExit('Usage: verify-live-location-journal-device.py RESULT_DIR')
    verify(sys.argv[1]); print('LIVE_LOCATION_ANDROID_DURABLE_OBLIGATION_PASS 1')
