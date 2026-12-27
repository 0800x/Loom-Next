#!/usr/bin/env python3
"""Require every actual Android encrypted candidate reconciliation method, no skips/failures."""
import sys
from pathlib import Path
import xml.etree.ElementTree as ET
REQUIRED = {
    'candidateDigestReplayRestartAndUntrustedHintNeverAffectsOutboxOrReceipts',
    'authoritativeConversationWinsAndNoCandidateSynthesizesOrderOrTime',
    'migrationOfPriorAuthenticatedVaultAndRollbackWriterPreservesHistory',
    'candidateCapacityDoesNotEvictOrReserveClientIds',
    'candidateByteBoundAndUncertainVaultKeyFailureRefusesAnyReceipt',
}
files = sorted(Path(sys.argv[1]).rglob('TEST-*.xml'))
if not files:
    raise SystemExit('Missing Android reconciliation test XML')
observed = set()
for file in files:
    for case in ET.parse(file).iter('testcase'):
        name = case.get('name')
        if case.get('classname') != 'io.loom.next.session.EncryptedChatStoreLegacyTest' or name in observed or any(case.find(tag) is not None for tag in ('error','failure','skipped')):
            raise SystemExit('Unexpected, duplicate or non-passing Android test: ' + str(name))
        observed.add(name)
if REQUIRED != observed:
    raise SystemExit(f'Unexpected Android test inventory: {observed ^ REQUIRED}')
print('DTN_DIRECT_RECONCILIATION_ANDROID_PASS', len(observed))
