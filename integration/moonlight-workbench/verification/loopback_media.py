"""Exercise a disposable loopback-only, watch-only 2K stream. No desktop images or clipboard are saved."""
from pathlib import Path
import argparse, os, subprocess, tempfile, time, re, shutil

root = Path(__file__).resolve().parents[3]
parser = argparse.ArgumentParser()
parser.add_argument('executable', type=Path)
parser.add_argument('--ms', type=int, default=45000)
parser.add_argument('--true-color', action='store_true', help='Request full chroma and report the actual decoded format')
parser.add_argument('--windows-net', action='store_true', help='Use the two app relays in the Windows network test')
parser.add_argument('--tsnet', action='store_true', help='Only with the isolated Go transport fixture and a verification client')
parser.add_argument('--stage', type=Path, default=root/'tools/sunshine-jrc-stage-recovery')
parser.add_argument('--responsive', action='store_true', help='Require negotiated feedback, bounded FEC and real rate changes')
parser.add_argument('--require-nvenc', action='store_true', help='Require NVENC reconfiguration without an encoder replacement')
parser.add_argument('--max-gap-ms', type=int, help='Fail if successive distinct video frames at the Qt window exceed this interval')
parser.add_argument('--start-format', choices=('720p30','720p60','1080p30','1080p60','1440p30','1440p60'),
                    default='1440p60', help='Initial negotiated mode for live changes')
mode = parser.add_mutually_exclusive_group()
mode.add_argument('--live-format', action='store_true', help='Exercise 720p/1080p/1440p and FPS changes on one session')
mode.add_argument('--packet-loss', action='store_true', help='Drop ten bursts of incoming loopback video, using real transport feedback')
mode.add_argument('--clean', action='store_true', help='Real loopback with neither synthetic feedback nor injected loss')
layout = parser.add_mutually_exclusive_group()
layout.add_argument('--dual', action='store_true', help='Capture two physical displays with temporary colour markers')
layout.add_argument('--wide', action='store_true', help='Use a 5120x1440 encoder target for a single real source')
args = parser.parse_args()
if args.max_gap_ms is not None and args.max_gap_ms <= 0:
    parser.error('--max-gap-ms must be positive')
if args.require_nvenc:
    assert args.packet_loss and args.responsive
if args.responsive:
    assert args.clean or args.packet_loss
client = args.executable.resolve()
assert 30000 <= args.ms <= 600000 and client.is_file()
assert args.live_format or args.start_format=='1440p60'
assert '"verification":true' in re.sub(r'\s+', '', (client.parent/'jrc-client-build.json').read_text(encoding="utf-8-sig"))
work = Path(tempfile.mkdtemp(prefix='JavaRemote-workbench-qa-stream-'))
print('Isolated media fixture', work, flush=True)
(work/'portable.dat').touch()
(work/'local').mkdir()
env = dict(os.environ, JRC_WORKBENCH_VERIFY_DIR=str(work), JRC_WORKBENCH_VERIFY_LOOPBACK='1',
           JRC_WORKBENCH_VERIFY_QUALITY=args.start_format, JRC_WORKBENCH_SOAK_MS=str(args.ms),
           JRC_WORKBENCH_VERIFY_MBPS='32', LOCALAPPDATA=str(work/'local'),
           APPDATA=str(work/'local'), QT_MEDIA_BACKEND='windows')
for mode in ('CLEAN','PACKET_LOSS','LIVE_FORMAT','WIDE','DUAL','TSNET','WINDOWS_NET'):
    env.pop('JRC_WORKBENCH_VERIFY_'+mode,None)
if args.windows_net:
    assert args.clean and not args.tsnet and os.environ.get('GR_WINDOWS_MEDIA') == '1'
    env['JRC_WORKBENCH_VERIFY_WINDOWS_NET']='1'
if args.tsnet:
    assert args.clean and os.environ.get('GR_PRIVATE_MEDIA') == '1'
    env['JRC_WORKBENCH_VERIFY_TSNET']='1'
if args.clean or args.packet_loss:
    assert not args.wide and not args.dual
    if args.packet_loss: assert args.ms >= 90000, 'Allow time to recover after the final burst'
    env['JRC_WORKBENCH_VERIFY_'+('CLEAN' if args.clean else 'PACKET_LOSS')]='1'
if args.wide: env['JRC_WORKBENCH_VERIFY_WIDE']='1'
env.pop('JRC_WORKBENCH_VERIFY_FULL_CHROMA',None)
if args.true_color:
    assert args.clean and not args.live_format
    env['JRC_WORKBENCH_VERIFY_FULL_CHROMA']='1'
if args.live_format:
    assert not args.wide and not args.dual and args.ms >= 45000
    env['JRC_WORKBENCH_VERIFY_LIVE_FORMAT']='1'
fixture = ['java', '-Dsun.java2d.uiScale=1.0', '-Dfile.encoding=UTF-8', '-cp', os.pathsep.join(str(root/d) for d in ('build/classes','build/test-classes')),
           'localremote.LocalStreamFixture', str(args.stage.resolve()/'jrc-managed-build.json'), str(work)]
if args.dual:
    env['JRC_WORKBENCH_VERIFY_DUAL']='1'
    fixture.append('--dual')
hostlog = work/'host.log'
clientlog = work/'client.log'
intent = work/'pair.test'
def report():
    if not hostlog.exists(): return ''
    return hostlog.read_text(encoding='utf-8', errors='replace')
def safe_client_lines():
    for line in clientlog.read_text(encoding='utf8',errors='replace').splitlines():
        if re.search(r'Qt (?:Info|Critical): (?:Loopback |Fixture )',line) and '://' not in line:
            yield line[:190]
with hostlog.open('wb') as log, clientlog.open('wb') as out:
    host = subprocess.Popen(fixture, cwd=work, env=env, stdin=subprocess.PIPE, stdout=log, stderr=log)
    player = None
    try:
        start = time.monotonic()
        while 'READY private' not in report():
            if host.poll() is not None or time.monotonic()-start > 90:
                raise RuntimeError('Host startup failed: '+report()[-700:])
            time.sleep(.25)
        # The viewer never receives focus or appears in its own capture,
        # including during prolonged high-bandwidth and packet-loss runs.
        from isolated_player import PrivatePlayer
        player = PrivatePlayer(client,work,env,out)
        print('Watch-only client started', flush=True)
        start = time.monotonic()
        approved = False
        while player.poll() is None:
            if time.monotonic()-start > args.ms/1000+105: raise TimeoutError('Loopback session timed out')
            if not approved and intent.is_file():
                data = intent.read_bytes()
                assert re.fullmatch(b'[0-9a-f]{64}[0-9]{4}', data)
                host.stdin.write(b'intent '+data+b'\n')
                host.stdin.flush()
                time.sleep(1)
                if 'PAIRED confirmed' in report():
                    print('Native pairing and certificate readback passed',flush=True)
                    approved = True
                    intent.unlink()
            time.sleep(.25)
        print('Client exit',player.returncode,flush=True)
        print('\n'.join(safe_client_lines())[-4200:],flush=True)
        if not approved or player.returncode: raise RuntimeError('Watch-only verification failed')
    finally:
        intent.unlink(missing_ok=True)
        if player and player.poll() is None:
            player.terminate()
            player.wait(10)
        if host.poll() is None:
            host.stdin.close()
            host.wait(40)
        # Filter out upstream diagnostic URLs, temporary pairing material and host identities.
        counters = []
        if args.responsive:
            for path in (work/'host').rglob('sunshine.log'):
                for line in path.read_text(encoding='utf8',errors='replace').splitlines():
                    metric = re.search(r'Responsive video (?:auto|manual) seq=\d+ target=\d+ fec=-?\d+ rtt=\d+|'
                                       r'Responsive NVENC in-place \d+ Kbps|Live encoder \d+x\d+ @ \d+ fps, \d+ Kbps',line)
                    if metric:
                        counters.append(metric.group())
        safe_client = list(safe_client_lines())
        safe_host = [line.split(' at ')[0] for line in report().splitlines()
                     if line.startswith(('READY private','PAIRED confirmed','REJECTED identity'))]
        safe_host.extend(counters)
        # Keep only diagnostic logs. All credential files belong to this unique disposable directory.
        if work.resolve().parent==Path(tempfile.gettempdir()).resolve() and work.name.startswith('JavaRemote-workbench-qa-stream-'):
            for p in work.iterdir():
                if p in (hostlog,clientlog): continue
                if p.is_dir() and not p.is_symlink(): shutil.rmtree(p)
                else: p.unlink()
            if player and player.poll() is not None and host.poll() is not None:
                for stream, lines in [(out,safe_client),(log,safe_host)]:
                    stream.seek(0)
                    stream.truncate()
                    stream.write(("\n".join(lines)+"\n").encode("utf-8"))
if args.responsive:
    reports = [list(map(int,re.findall(r'-?\d+',line))) for line in counters if line.startswith('Responsive video auto')]
    reconfigs = sum(s.startswith('Responsive NVENC') for s in counters)
    replacements = sum(s.startswith('Live encoder') for s in counters)
    assert reports, 'No encrypted feedback was received'
    fec = {row[2] for row in reports if row[2]>=0}
    print('Responsive auto feedback last change sequence',reports[-1][0], 'FEC settings', sorted(fec),
          'in-place',reconfigs,'replacements',replacements,flush=True)
    assert len(fec)>=2 and min(fec)>=0 and max(fec)<=20
    if args.packet_loss:
        minimum = min(row[1] for row in reports)
        assert 500<=minimum<=800 and reports[-1][1]>=900, 'Unexpected repeated cuts or failed recovery'
        first = next(row[0] for row in reports if row[1]<1000)
        # The ten video blackouts start at 8 s. Distinguish the fast signal
        # from waiting for a later three-second status report.
        print('First drop at feedback sequence',first,flush=True)
        assert first<=92
    if args.require_nvenc:
        assert reconfigs>=2 and replacements==0
if args.max_gap_ms is not None:
    summary = re.search(r'Loopback new-frame swaps (\d+) max gap us (\d+)', '\n'.join(safe_client))
    assert summary, 'Missing Qt frame-swap measurements. Rebuild the verification client'
    swaps, longest = map(int, summary.groups())
    assert swaps >= 2 and longest > 0, 'No distinct video frame intervals observed'
    assert longest <= args.max_gap_ms * 1000, f'Longest new-frame gap {longest / 1000:.1f} ms exceeds {args.max_gap_ms} ms'
