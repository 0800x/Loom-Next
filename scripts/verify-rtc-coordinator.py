#!/usr/bin/env python3
"""Require exact actual Node + native coordinator instrumentation, no skipped test."""
import argparse
import pathlib
import xml.etree.ElementTree as ET
p = argparse.ArgumentParser()
p.add_argument('--results', type=pathlib.Path, required=True)
a = p.parse_args()
cases = []
for f in a.results.rglob('*.xml'):
    for node in ET.parse(f).iter('testcase'):
        if node.get('classname') == 'io.loom.next.session.DirectCallCoordinatorNodeInstrumentedTest' and node.get('name') == 'actualSignedNodeDirectCallsAndDrain':
            cases.append(node)
if len(cases) != 1 or any(cases[0].find(k) is not None for k in ('failure','error','skipped')):
    raise SystemExit('Exact real Node/native coordinator test missing, duplicate, skipped or failed')
print('Actual real Node + native coordinator instrumentation passed')
