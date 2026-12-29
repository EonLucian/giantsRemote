"""The simulator must reject a wrong pin, verify two chunks and emit live UIKit frames."""
import hashlib
import http.server
import json
import os
from pathlib import Path
import secrets
import ssl
import subprocess
import sys
import tempfile
import threading

token=secrets.token_hex(32)
sample=b"giantsRemote-fixture"*30000
digest=hashlib.sha256(sample).hexdigest()
chunk=512*1024
done=threading.Event()
steps=[]


class Fixture(http.server.BaseHTTPRequestHandler):
    def log_message(self,*args):
        pass

    def send_data(self,data):
        self.send_response(200)
        self.send_header("Content-Length",str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        if self.path=="/v1/invalid":
            steps.append("bad-pin-accepted")
            self.send_data(b'{}')
            return
        assert self.headers["Authorization"]=="Bearer "+token
        assert self.headers["X-GR-Bundle"]=="io.javaremote.ipad.preview"
        assert len(self.headers["X-GR-Build"])==14
        if self.path=="/v1/info":
            steps.append("info")
            self.send_data(json.dumps(dict(protocol=1,build="29991231235959",size=len(sample),
                                           download=True,sha256=digest)).encode())
            return
        assert self.path.startswith('/v1/archive/'+digest+'/')
        offset=int(self.path.split('/')[-1])
        steps.append(offset)
        self.send_data(sample[offset:offset+chunk])

    def do_POST(self):
        assert self.headers["Authorization"]=="Bearer "+token
        assert self.path.startswith('/v1/assist/')
        seq=int(self.path.split('/')[-1])
        size=int(self.headers["Content-Length"])
        assert 1000<size<=768*1024 and self.rfile.read(size).startswith(b"\xff\xd8")
        steps.append("frame"+str(seq))
        self.send_data(json.dumps({"seq":seq,"cmd":"stop" if seq==2 else "down","x":0.8,"y":0.65}).encode())
        if seq==2:
            done.set()


with tempfile.TemporaryDirectory() as folder:
    key=Path(folder)/"fixture.key"
    cert=Path(folder)/"fixture.crt"
    subprocess.run(["openssl","req","-x509","-newkey","rsa:2048","-nodes","-subj","/CN=127.0.0.1",
                    "-keyout",key,"-out",cert,"-days","1"],check=True,stderr=subprocess.DEVNULL)
    pin=hashlib.sha256(ssl.PEM_cert_to_DER_cert(cert.read_text())).hexdigest()
    context=ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.load_cert_chain(cert,key)
    with http.server.ThreadingHTTPServer(("127.0.0.1",17885),Fixture) as server:
        server.socket=context.wrap_socket(server.socket,server_side=True)
        threading.Thread(target=server.serve_forever,daemon=True).start()
        env=dict(os.environ,SIMCTL_CHILD_GR_PAD_TEST_TOKEN=token,SIMCTL_CHILD_GR_PAD_TEST_CERT=pin)
        subprocess.run(["xcrun","simctl","launch","--terminate-running-process",sys.argv[1],sys.argv[2],
                        "-grPadFixture"],env=env,check=True,timeout=20)
        try:
            if not done.wait(38) or steps!=["info",0,chunk,"frame1","frame2"]:
                raise SystemExit(f"iPad loopback failed at {steps}")
            print("PASS iPad HTTPS pin rejection, manifest, verified download, assistance and reply")
        finally:
            server.shutdown()
