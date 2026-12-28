#!/usr/bin/env python3
"""Actual unmodified original Loom bootstrap tested through a byte pipe.
The narrow test-only adapters export real protocol types and exact original
opportunity/signer interfaces; no cryptographic/routing implementation mocked.
"""
import argparse,json,os,pathlib,shutil,subprocess,tempfile
PINS={"0cc390fb33183b5c303e112efc2277dc07cd3a54","f8e6fe326bc33d8ec6da04e8b7a6225cd6849825"}
p=argparse.ArgumentParser()
p.add_argument("--original",required=True,type=pathlib.Path)
p.add_argument("--classpath",required=True)
p.add_argument("--dart",default="dart")
args=p.parse_args()
root=args.original.resolve()
sha=subprocess.check_output(["git","-C",str(root),"rev-parse","HEAD"],text=True).strip()
if sha not in PINS:raise SystemExit("Expected exact original Loom reference pin")
tools=pathlib.Path(__file__).resolve().parent
with tempfile.TemporaryDirectory(prefix="loom-dtn-reference-") as directory:
    h=pathlib.Path(directory)
    for path in ["lib","loom_dtn/lib","loom_protocol/lib"]: (h/path).mkdir(parents=True)
    (h/"pubspec.yaml").write_text("name: loom_dtn_interop\nenvironment:\n  sdk: '>=3.4.0 <4.0.0'\ndependencies:\n  cryptography: 2.9.0\n")
    subprocess.run([args.dart,"pub","get"],cwd=h,check=True)
    for name in ["nearby_dtn_peer_bootstrap.dart","nearby_transport.dart","nearby_recipient_probe.dart"]:
        shutil.copyfile(root/"packages/loom_transport/lib/src"/name,h/"lib"/name)
    shutil.copyfile(tools/"nearby-original-interop.dart",h/"lib/interop.dart")
    shutil.copyfile(tools/"nearby-original-recipient-interop.dart",h/"lib/recipient-interop.dart")
    (h/"loom_protocol/lib/src").symlink_to(root/"packages/loom_protocol/lib/src",target_is_directory=True)
    (h/"loom_protocol/lib/loom_protocol.dart").write_text("export 'src/envelope_v2.dart';\nexport 'src/envelope_v2_codec.dart';\nexport 'src/dtn_peer_frame_v2.dart';\n")
    original=(root/"packages/loom_dtn/lib/src/router.dart").read_text()
    model=original[original.index("enum LoomGatewayClaimState"):original.index("/// One proposed next-hop transfer.")]
    (h/"loom_dtn/lib/loom_dtn.dart").write_text("import 'package:loom_protocol/loom_protocol.dart';\n"+model)
    original=(root/"packages/loom_transport/lib/src/direct_node_delivery.dart").read_text()
    interface=original[original.index("abstract interface class LoomDirectTransportSigner"):original.index("final class LoomDirectNodeTarget")]
    (h/"lib/direct_node_delivery.dart").write_text("import 'dart:typed_data';\n"+interface)
    config=h/".dart_tool/package_config.json"
    cfg=json.loads(config.read_text())
    for name in ("loom_dtn","loom_protocol"):
        cfg["packages"].append(dict(name=name,rootUri=(h/name).as_uri(),packageUri="lib/",languageVersion="3.4"))
    config.write_text(json.dumps(cfg))
    for java_class,dart_source,label in (
        ("DtnNearbyInterop","interop.dart","authenticated DTN exchange"),
        ("DtnRecipientProbeInterop","recipient-interop.dart","advisory recipient probe"),
    ):
        for role in ("initiator","responder"):
            a_r,a_w=os.pipe();b_r,b_w=os.pipe()
            j=subprocess.Popen(["java","-cp",args.classpath,"io.loom.next.dtn."+java_class,role],stdin=b_r,stdout=a_w,stderr=subprocess.PIPE,close_fds=True)
            d=subprocess.Popen([args.dart,"--packages="+str(config),str(h/"lib"/dart_source),"responder" if role=="initiator" else "initiator"],stdin=a_r,stdout=b_w,stderr=subprocess.PIPE,close_fds=True)
            for fd in (a_r,a_w,b_r,b_w):os.close(fd)
            try:
                _,je=j.communicate(timeout=45);_,de=d.communicate(timeout=45)
                if j.returncode or d.returncode:raise RuntimeError("Cross-language protected DTN exchange failed: "+je.decode(errors="replace")[-2000:]+" "+de.decode(errors="replace")[-2000:])
                print(sha,role,"Java↔unchanged Dart",label,"PASS")
            finally:
                for proc in (j,d):
                    if proc.poll() is None:proc.kill();proc.wait(timeout=2)
