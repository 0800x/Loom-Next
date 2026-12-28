#!/usr/bin/env python3
"""Check exact reviewed source pointers and preserved notice bytes. No build,
dependency-resolution, network or legal certification. A successful check is
NOT proof of final APK notice closure or compatibility."""
import argparse, csv, hashlib, json, pathlib, subprocess
p=argparse.ArgumentParser()
p.add_argument('--repo',type=pathlib.Path,default=pathlib.Path('.'))
p.add_argument('--inventory-root',type=pathlib.Path,default=pathlib.Path('.'))
p.add_argument('--tree-json',type=pathlib.Path,help='Optional supplied immutable GitHub tree fixture for offline reproducibility; CI should use actual git HEAD.')
a=p.parse_args()
r=a.inventory_root
baseline=json.loads((r/'docs/source-provenance-baseline.json').read_text())
if a.tree_json:
    x=json.loads(a.tree_json.read_text())
    if x.get('truncated'):raise SystemExit('Incomplete fixture tree')
    tree={e['path']: (e['mode'],e['sha']) for e in x['tree']}
else:
    raw=subprocess.check_output(['git','-C',str(a.repo),'ls-tree','-r','-z','HEAD'])
    tree={}
    for record in raw.split(b'\0'):
        if not record:continue
        info,path=record.split(b'\t',1);mode,kind,oid=info.decode().split()
        tree[path.decode()]=(mode,oid)
errors=[]
for path,entry in baseline['immutable_review_sources'].items():
    if tree.get(path)!=(entry['mode'],entry['git_blob_or_gitlink']):
        errors.append('review changed/missing immutable source pointer: '+path)
for row in baseline['original_mls_blob_manifest']:
    if tree.get(row['path'],('',None))[1]!=row['original_git_blob']:
        errors.append('original MLS source changed; review provenance: '+row['path'])
for item in json.loads((r/'docs/source-provenance-notice-manifest.json').read_text())['files']:
    file=r/item['path']
    if not file.is_file() or hashlib.sha256(file.read_bytes()).hexdigest()!=item['sha256']:
        errors.append('preserved notice missing/modified: '+item['path'])
if errors:raise SystemExit('\n'.join(errors))
mods=list(csv.DictReader((r/'docs/telegram-submodule-provenance.tsv').open(),delimiter='\t'))
missing=[v['path'] for v in mods if v['notice_status']!='FOUND_ROOT_NOTICE']
print('Reviewed immutable pointers:',len(baseline['immutable_review_sources']))
print('Original MLS source blobs:',len(baseline['original_mls_blob_manifest']))
print('Known unresolved/alternative-only submodule notice scope:',missing)
print('Integrity verified only. Final APK attribution, transitive closure, source correspondence and license review remain separate unresolved gates.')
