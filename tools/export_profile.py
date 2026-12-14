#!/usr/bin/env python3
"""Export a user-requested private GrooveDL setup. Never print authentication data."""
import argparse
import json
import os
from pathlib import Path
from urllib.parse import urlsplit

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--output', type=Path, required=True)
parser.add_argument('--config-dir', type=Path, default=Path(os.environ.get('XDG_CONFIG_HOME', Path.home()/'.config'))/'eclipsebridge')
args = parser.parse_args()
try:
    registry = json.loads((args.config_dir/'providers.json').read_text())
    session = json.loads((args.config_dir/'eclipse-session.json').read_text())['token']
    if not isinstance(session, str) or not session or any(c.isspace() for c in session): raise ValueError()
    providers = [p for p in registry['providers'] if p.get('enabled', True) and 'tido' in (p.get('name','')+' '+p.get('base_url','')).lower()]
    if len(providers) != 1: raise ValueError('Expected exactly one enabled Tido provider.')
    provider = providers[0]; url = provider['base_url']; parsed = urlsplit(url)
    if parsed.scheme != 'https' or not parsed.hostname or parsed.username or parsed.password or parsed.query or parsed.fragment: raise ValueError('Invalid Tido URL.')
    payload = {'schema':1,'accountToken':session,'addonUrl':url,'quality':provider.get('settings',{}).get('quality','LOSSLESS'),'settings':provider.get('settings',{})}
    # Exclusive creation protects existing user files. Do not place this file in a repository.
    fd = os.open(args.output, os.O_WRONLY|os.O_CREAT|os.O_EXCL, 0o600)
    with os.fdopen(fd,'w',encoding='utf-8') as output: json.dump(payload,output); output.write('\n')
    print('Private setup written. Transfer it securely, import on the phone, then delete the transferred copy. Do not share or commit it.')
except (OSError, ValueError, KeyError, TypeError):
    parser.exit(1,'Could not export the private setup. Check your GrooveDL login/provider and choose a new output filename.\n')
