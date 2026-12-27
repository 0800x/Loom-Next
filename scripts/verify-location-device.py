#!/usr/bin/env python3
"""Require actual Android location fold instrumentation; reject missing/skipped/failing tests."""
import sys
from pathlib import Path
import xml.etree.ElementTree as ET
REQUIRED = {
    'actualVerifiedHistoryStableOriginalAnchorLatestStopAndSenderIsolationAfterRestart',
    'trustedServerClockUnknownStaleExpiryAndLateStopNeverInventFix',
    'staleTerminalStopAndAmbiguousServerOrderFailClosedWithoutCrossConversationMutation',
}
files = sorted(Path(sys.argv[1]).rglob('TEST-*.xml'))
if not files:
    raise SystemExit('Missing Android location test XML')
observed = set()
for file in files:
    for case in ET.parse(file).iter('testcase'):
        name = case.get('name')
        if case.get('classname') != 'io.loom.next.session.LocationFoldTest' or name in observed or any(case.find(tag) is not None for tag in ('error','failure','skipped')):
            raise SystemExit('Unexpected, duplicate or non-passing Android test: ' + str(name))
        observed.add(name)
if REQUIRED != observed:
    raise SystemExit(f'Unexpected Android test inventory: {observed ^ REQUIRED}')
print('LOCATION_ANDROID_DURABLE_FOLD_PASS', len(observed))
