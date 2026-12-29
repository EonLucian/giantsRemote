"""One explicitly selected LAN or Tailscale interface, paired by pinned TLS."""
import datetime as dt
import hashlib
import hmac
import http.server
import io
import ipaddress
import json
import os
import plistlib
import re
import secrets
import ssl
import tempfile
import threading
import time
import zipfile
from dataclasses import dataclass, field
from pathlib import Path

from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec

PORT = 17885
CHUNK = 512 * 1024
MAX_SIZE = 96 * 1024 * 1024
APP = "Payload/giantsRemote.app/"
BUNDLE = "io.javaremote.ipad.preview"
NETWORKS = tuple(ipaddress.ip_network(net) for net in (
    "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "100.64.0.0/10"))


def is_tailnet(ip):
    try:
        return ipaddress.IPv4Address(ip) in NETWORKS[-1]
    except ValueError:
        return False


def local(ip):
    try:
        addr = ipaddress.IPv4Address(ip)
        return any(addr in net for net in NETWORKS)
    except ValueError:
        return False


def paired_identity(path=None, renew=False):
    """DPAPI protects the persistent desktop identity. Tests use volatile keys."""
    protect = None
    if path is not None:
        import win32crypt
        protect = win32crypt.CryptProtectData
    if path is not None and path.exists() and not renew:
        clear = win32crypt.CryptUnprotectData(path.read_bytes(), None, None, None, 1)[1]
        identity = json.loads(clear)
    else:
        key = ec.generate_private_key(ec.SECP256R1())
        name = x509.Name([x509.NameAttribute(x509.oid.NameOID.COMMON_NAME, "giantsRemote iPad")])
        now = dt.datetime.now(dt.timezone.utc)
        cert = (x509.CertificateBuilder().subject_name(name).issuer_name(name)
                .public_key(key.public_key()).serial_number(x509.random_serial_number())
                .not_valid_before(now-dt.timedelta(days=1)).not_valid_after(now+dt.timedelta(days=365))
                .add_extension(x509.ExtendedKeyUsage([x509.oid.ExtendedKeyUsageOID.SERVER_AUTH]), False)
                .sign(key, hashes.SHA256()))
        secret = secrets.token_hex(32)
        identity = dict(token=secret, cert=cert.public_bytes(serialization.Encoding.PEM).decode(),
                        key=key.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8,
                                              serialization.NoEncryption()).decode())
        if path is not None:
            path.parent.mkdir(exist_ok=True, parents=True)
            data = protect(json.dumps(identity).encode(), "giantsRemote iPad", None, None, None, 1)
            with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as tmp:
                tmp.write(data)
            os.replace(tmp.name, path)
    cert = x509.load_pem_x509_certificate(identity['cert'].encode())
    if cert.not_valid_after_utc < dt.datetime.now(dt.timezone.utc):
        raise ValueError("配对证书已到期，请重置配对。")
    pin = cert.fingerprint(hashes.SHA256()).hex()
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.minimum_version = ssl.TLSVersion.TLSv1_2
    with tempfile.TemporaryDirectory(prefix="gr-pad-tls-") as folder:
        pem = Path(folder) / "tls"
        password = secrets.token_bytes(24).hex().encode()
        key = serialization.load_pem_private_key(identity['key'].encode(), None)
        pem.write_bytes(identity["cert"].encode() + key.private_bytes(
            serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8,
            serialization.BestAvailableEncryption(password)))
        context.load_cert_chain(pem, password=password)
    return context, pin, identity['token']


@dataclass(frozen=True)
class Package:
    data: bytes = field(repr=False)
    digest: str
    build: str
    bundle: str
    provisioned: bool

    @classmethod
    def read(cls, path):
        with path.open("rb") as source:
            raw = source.read(MAX_SIZE + 1)
        if not 0 < len(raw) <= MAX_SIZE:
            raise ValueError("安装包大小异常。")
        with zipfile.ZipFile(io.BytesIO(raw)) as z:
            names = z.namelist()
            if (len(names) > 6000 or len(set(n.casefold() for n in names)) != len(names) or
                sum(x.file_size for x in z.infolist()) > 256 * 1024 * 1024 or
                any('..' in n.split('/') or '\\' in n or n.startswith('/') or
                    (n.startswith('Payload/') and n != 'Payload/' and not n.startswith(APP)) for n in names) or
                any((x.external_attr >> 16) & 0o170000 == 0o120000 for x in z.infolist())):
                raise ValueError("安装包目录无效。")
            if z.getinfo(APP+"Info.plist").file_size > 256*1024:
                raise ValueError("应用信息异常。")
            meta = plistlib.loads(z.read(APP+"Info.plist"))
            build, bundle = meta.get("GRBuild"), meta.get("CFBundleIdentifier")
            if (not isinstance(build, str) or not re.fullmatch("[0-9]{14}", build) or
                not isinstance(bundle, str) or not re.fullmatch(re.escape(BUNDLE)+r"(?:[.-][a-zA-Z0-9.-]{1,80})?", bundle) or
                meta.get("CFBundleExecutable") != "giantsRemote" or meta.get("UIDeviceFamily") != [2] or
                meta.get("CFBundleSupportedPlatforms") != ["iPhoneOS"] or
                b"JRPadLink" not in z.read(APP+"giantsRemote") or z.testzip() is not None):
                raise ValueError("请使用带更新功能的 giantsRemote iPad 真机包。")
            profile = APP+"embedded.mobileprovision" in names
            signature = APP+"_CodeSignature/CodeResources" in names
            if profile != signature or (not profile and any(n.endswith(".mobileprovision") for n in names)):
                raise ValueError("签名文件不完整，请重新导出。")
        return cls(raw, hashlib.sha256(raw).hexdigest(), build, bundle, profile)


class Companion:
    """Ephemeral one-frame mailbox. Nothing is written to disk or replayed."""
    def __init__(self, token):
        self.token = token
        self.lock = threading.RLock()
        self.package = self.pending = self.frame = self.command = None
        self.installing = False
        self.usb_request = None
        self.online = 0
        self.last_request = -100.0
        self.closed = False

    def clear(self):
        with self.lock:
            self.closed = True
            self.pending = self.package = self.command = self.frame = None
            self.usb_request = None

    def take_usb(self):
        with self.lock:
            req, self.usb_request = self.usb_request, None
            if not self.closed and req and time.monotonic()<req[1]:
                return req[0]
        return None

    def select(self, package):
        with self.lock:
            if self.installing or self.closed:
                raise ValueError("请等待本次安装结束。")
            self.package = package
            self.pending = None

    def take_install(self):
        with self.lock:
            req, self.pending = self.pending, None
            if req and req[0] is self.package and time.monotonic() < req[1] and not self.closed:
                self.installing = True
                return req[0]
        return None

    def current_frame(self):
        with self.lock:
            if self.frame and time.monotonic() - self.frame[2] > 4:
                self.frame = self.command = None
            return self.frame

    def send(self, session, seq, cmd, x=0, y=0):
        with self.lock:
            f = self.current_frame()
            if (not f or f[0] != session or seq > f[1] or seq < f[1]-1 or
                cmd not in ("tap","up","down","save","cancel","stop") or not (0<=x<1 and 0<=y<1)):
                return False
            self.command = (time.monotonic(), dict(cmd=cmd, x=x, y=y))
            return True

    def dispatch(self, method, path, build, bundle, data):
        with self.lock:
            if self.closed or not re.fullmatch(r'[0-9]{14}', build):
                return None
            pkg, now = self.package, time.monotonic()
            self.online = now
            if method == 'GET' and path == '/v1/info':
                if not pkg:
                    return {"protocol":1}
                return dict(protocol=1, build=pkg.build, size=len(pkg.data), sha256=pkg.digest,
                            install=pkg.provisioned and pkg.bundle == bundle and not self.installing,
                            download=not pkg.provisioned)
            if (method=='POST' and path=='/v1/usb' and not data and not self.current_frame() and
                not self.installing and not self.pending and now-self.last_request>5 and
                re.fullmatch(re.escape(BUNDLE)+r"(?:[.-][a-zA-Z0-9.-]{1,80})?",bundle)):
                self.usb_request=(bundle,now+60)
                self.last_request=now
                return {"queued":True}
            if method == 'POST' and path.startswith('/v1/assist/'):
                if self.usb_request or self.installing or self.pending:
                    return None
                m = re.fullmatch(r'/v1/assist/([A-Fa-f0-9-]{36})/([1-9][0-9]{0,6})',path)
                if not m or not data.startswith(b'\xff\xd8') or not data.endswith(b'\xff\xd9'):
                    return None
                session, seq = m[1], int(m[2])
                prev = self.current_frame()
                if prev and (session != prev[0] or seq!=prev[1]+1):
                    return None
                if not prev and seq!=1:
                    return None
                self.frame = session, seq, now, data
                action, self.command = self.command, None
                if prev and action and now-action[0]<1:
                    if action[1]['cmd']=='stop':
                        self.frame=None
                    return dict(seq=seq, **action[1])
                return dict(seq=seq)
            if not pkg or pkg.build <= build:
                return None
            if method=='GET' and not pkg.provisioned:
                match=re.fullmatch(r'/v1/archive/([a-f0-9]{64})/([0-9]{1,9})',path)
                if match and match[1]==pkg.digest:
                    offset=int(match[2])
                    if offset%CHUNK==0 and offset<len(pkg.data):
                        return pkg.data[offset:offset+CHUNK]
            if (method=='POST' and not data and path=='/v1/install/'+pkg.digest and pkg.provisioned and
                bundle==pkg.bundle and not self.installing and self.pending is None and
                not self.current_frame() and now-self.last_request>5):
                self.last_request=now
                self.pending=(pkg,now+60)
                return {"queued":True}
            return None


class Handler(http.server.BaseHTTPRequestHandler):
    def log_message(self,*args):
        pass

    def do_GET(self):
        self.serve()

    def do_POST(self):
        self.serve()

    def serve(self):
        state=self.server.state
        auth=self.headers.get('Authorization','').encode('latin1')
        if not hmac.compare_digest(auth, b'Bearer '+state.token.encode()):
            self.send_error(403)
            return
        count=self.headers.get('Content-Length','0')
        if ('Transfer-Encoding' in self.headers or len(self.headers.get_all('Content-Length',[]))>1 or
                not re.fullmatch('[0-9]{1,7}',count) or int(count)>768*1024 or
                (int(count)>0 and not(self.command=='POST' and self.path.startswith('/v1/assist/')))):
            self.send_error(400)
            return
        data=self.rfile.read(int(count))
        if len(data)!=int(count):
            return
        result=state.dispatch(self.command,self.path,self.headers.get("X-GR-Build",""),
                              self.headers.get("X-GR-Bundle",""), data)
        if result is None:
            self.send_error(409)
            return
        binary=isinstance(result,bytes)
        body=result if binary else json.dumps(result).encode()
        self.send_response(200)
        self.send_header("Content-Type","application/octet-stream" if binary else "application/json")
        self.send_header("Cache-Control","no-store")
        self.send_header("Content-Length",str(len(body)))
        self.end_headers()
        self.wfile.write(body)


class Server(http.server.ThreadingHTTPServer):
    allow_reuse_address=False
    def __init__(self,ip,state,context,*,test=False):
        if not local(ip) and not (test and ip=="127.0.0.1"):
            raise ValueError("请选择局域网或 Tailscale IPv4。")
        self.ssl_context, self.state=context,state
        self.slots=threading.BoundedSemaphore(8)
        self.testing=test
        super().__init__((ip,0 if test else PORT),Handler)

    def process_request(self,request,address):
        if not (local(address[0]) or (self.testing and address[0]=="127.0.0.1")) or not self.slots.acquire(False):
            self.shutdown_request(request)
            return
        super().process_request(request,address)

    def process_request_thread(self,request,client_address):
        try:
            request.settimeout(8)
            with self.ssl_context.wrap_socket(request,server_side=True) as tls:
                self.finish_request(tls,client_address)
        except OSError:
            pass
        finally:
            request.close()
            self.slots.release()
