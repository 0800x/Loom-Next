#!/usr/bin/env python3
"""Source-only Cargo checksum/notice provenance. No build, network or license inference."""
import argparse, csv, hashlib, pathlib, re, tarfile, tomllib
p=argparse.ArgumentParser()
p.add_argument('--repo',type=pathlib.Path,required=True)
p.add_argument('--cargo-cache',type=pathlib.Path,required=True,help='Directory containing locked .crate archives')
p.add_argument('--output',type=pathlib.Path,required=True)
a=p.parse_args()
lock=a.repo/'native/loom_mls/Cargo.lock'
j=tomllib.loads(lock.read_text())
storage=a.output/'third_party/provenance-notices/mls-crates'
storage.mkdir(parents=True,exist_ok=True)
rows=[]
def sha(data):return hashlib.sha256(data).hexdigest()
def save(data):
    digest=sha(data);target=storage/(digest+'.txt')
    if target.exists() and target.read_bytes()!=data:raise RuntimeError('notice hash collision')
    target.write_bytes(data);return str(target.relative_to(a.output)),digest
pattern=re.compile(r'^(?:license(?:[-_.].*)?|copying(?:[-_.].*)?|notice(?:[-_.].*)?|copyright(?:[-_.].*)?|patents(?:[-_.].*)?|unlicense(?:[-_.].*)?)$',re.I)
for package in j['package']:
    name,version=package['name'],package['version']
    if not package.get('source','').startswith('registry+'):continue
    crate=a.cargo_cache/f'{name}-{version}.crate'
    data=crate.read_bytes();digest=sha(data)
    if digest!=package['checksum']:raise RuntimeError(f'locked archive checksum mismatch: {name} {version}')
    prefix=f'{name}-{version}/';found=[];declared='';license_file=''
    with tarfile.open(crate,'r:gz') as archive:
        manifest=archive.extractfile(prefix+'Cargo.toml')
        if manifest is None:raise RuntimeError(f'Missing exact manifest: {name}')
        m=tomllib.loads(manifest.read().decode())['package']
        declared=m.get('license','');license_file=m.get('license-file','')
        for member in archive.getmembers():
            if not member.isfile() or not member.name.startswith(prefix):continue
            rel=member.name[len(prefix):]
            parts=pathlib.PurePosixPath(rel).parts
            if not pattern.match(parts[-1]) and not any(part.upper() in ('LICENSE','LICENSES','COPYING','NOTICES') for part in parts[:-1]) and not parts[-1].upper().endswith('.LICENSE') and rel!=license_file:continue
            if member.size>2*1024*1024:continue
            f=archive.extractfile(member);b=f.read() if f else b''
            if not b or b'\x00' in b[:512]:continue
            dst,h=save(b);found.append((rel,dst,h))
    rows.append([name,version,package['source'],digest,declared,license_file,'FOUND_NOTICE' if found else 'UNRESOLVED_NOTICE',
                 '; '.join(x[0] for x in found),'; '.join(x[1] for x in found),'; '.join(x[2] for x in found)])
# Local path dependencies and unused vendored patch have explicit preserved project notices.
paths={'hax-lib-macros':'third_party/hax-lib-macros','loom_mls':'native/loom_mls',
       'openmls_basic_credential':'third_party/openmls-basic-credential','openmls_rust_crypto':'third_party/openmls-rust-crypto',
       'hpke-rs-libcrux':'third_party/hpke-rs-libcrux'}
local=[x for x in j['package'] if not x.get('source')]+j.get('patch',{}).get('unused',[])
for package in local:
    name,version=package['name'],package['version'];relroot=pathlib.Path(paths[name]);directory=a.repo/relroot
    m=tomllib.loads((directory/'Cargo.toml').read_text())['package'];declared=m.get('license','')
    if name=='loom_mls':declared='GPL-3.0-only (project COPYRIGHT; Cargo field undeclared)'
    found=[]
    for f in directory.iterdir():
        if f.is_file() and pattern.match(f.name):
            dst,h=save(f.read_bytes());found.append((str(relroot/f.name),dst,h))
    rows.append([name,version,'unused path patch' if package in j.get('patch',{}).get('unused',[]) else 'local path',sha((directory/'Cargo.toml').read_bytes()),declared,m.get('license-file',''),'FOUND_NOTICE' if found else 'UNRESOLVED_NOTICE','; '.join(x[0] for x in found),'; '.join(x[1] for x in found),'; '.join(x[2] for x in found)])
rows.sort(key=lambda r:(r[0],r[1]))
docs=a.output/'docs';docs.mkdir(exist_ok=True)
with (docs/'mls-crate-provenance.tsv').open('w',newline='') as f:
    w=csv.writer(f,delimiter='\t',lineterminator='\n');w.writerow(['package','version','source','archive_or_path_manifest_sha256','declared_license','declared_license_file','notice_status','original_notice_paths','preserved_paths','notice_sha256']);w.writerows(rows)
print('Registry archives verified:',sum(r[2].startswith('registry+') for r in rows))
print('Path rows including unused patch:',sum(not r[2].startswith('registry+') for r in rows))
print('Unique preserved text files:',len(list(storage.glob('*.txt'))))
print('Unresolved notice rows:',[(r[0],r[1],r[4]) for r in rows if r[6]!='FOUND_NOTICE'])
