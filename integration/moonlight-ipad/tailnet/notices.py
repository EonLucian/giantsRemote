"""Inventory the linked modules for this exact Apple build without local paths."""
from pathlib import Path
import re
import subprocess
import sys

def go(*args):
    return subprocess.check_output(['go', *args], text=True).strip()

modules = go('list', '-deps', '-f', '{{if .Module}}{{if not .Module.Main}}{{.Module.Path}}|{{.Module.Version}}|{{.Module.Dir}}{{end}}{{end}}', '.')
licenses = ['giantsRemote iPad network components', '', 'Go runtime and standard library',
            (Path(go('env', 'GOROOT')) / 'LICENSE').read_text(encoding='utf-8')]
for line in sorted(set(modules.splitlines())):
    if not line:
        continue
    name, version, directory = line.split('|')
    licenses.extend(['', name + ' ' + version])
    files = [p for p in Path(directory).iterdir() if p.is_file() and
             re.match(r'^(license|licence|copying|copyright|notice)([._-].*)?$', p.name, re.I)]
    if not files:
        raise ValueError('Missing license for ' + name)
    for path in sorted(files):
        licenses.extend([path.name, path.read_text(encoding='utf-8',errors='replace')])
Path(sys.argv[1]).write_text('\n'.join(licenses)+'\n', encoding='utf-8')
