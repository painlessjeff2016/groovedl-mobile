#!/usr/bin/env python3
"""Export only the accepted server into a NEW private local build context. No daemon mutation."""
import argparse,hashlib,json,os,subprocess,tempfile,tarfile,io
from pathlib import Path
PIN='fe5ed58d7b0b38e69e45e6a6bfd42eaeb43c11bb'
ROOT=Path(__file__).resolve().parents[2]
def main():
 p=argparse.ArgumentParser();p.add_argument('--server-source',type=Path,required=True);a=p.parse_args()
 def git(*args):return subprocess.check_output(['git','-C',str(a.server_source),*args])
 assert git('rev-parse','HEAD').decode().strip()==PIN and not git('status','--porcelain').strip()
 os.umask(0o077);root=Path(tempfile.mkdtemp(prefix='phase-g-image-',dir=ROOT/'.local-build'))
 with tarfile.open(fileobj=io.BytesIO(git('archive',PIN))) as t:t.extractall(root,filter='data')
 lock=(ROOT/'tools/phase_e/Cargo.lock').read_bytes();(root/'Cargo.lock').write_bytes(lock)
 original=(root/'Dockerfile').read_text()
 pins=json.loads((ROOT/'tools/phase_g/dependencies.json').read_text())
 assert pins['server_commit']==PIN and hashlib.sha256(lock).hexdigest()==pins['lock_sha256']
 # Explicit reviewed build overlay: retain exact source, use accepted lock instead of fresh resolution.
 overlay=original.replace('COPY Cargo.toml ./','COPY Cargo.toml Cargo.lock ./').replace('RUN cargo generate-lockfile && cargo test --locked -- --test-threads=1','RUN CARGO_BUILD_JOBS=2 cargo test --locked -- --test-threads=1').replace('RUN cargo build --release --locked','RUN CARGO_BUILD_JOBS=2 cargo build --release --locked')
 assert overlay!=original and 'generate-lockfile' not in overlay
 overlay=overlay.replace('FROM rust:1-bookworm AS builder','FROM '+pins['rust']+' AS builder').replace('FROM debian:bookworm-slim','FROM '+pins['debian'])
 (root/'Dockerfile').write_text(overlay)
 (root/'provenance.json').write_text(json.dumps({'server_commit':PIN,'lock_sha256':hashlib.sha256(lock).hexdigest(),'dockerfile_overlay_sha256':hashlib.sha256(overlay.encode()).hexdigest(),'base_images':{k:pins[k] for k in ['rust','debian']},'production_access':False},indent=2))
 print(root)
if __name__=='__main__':main()
