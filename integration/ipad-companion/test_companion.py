"""Synthetic USB adapter and a real pinned HTTPS server on loopback only."""
import asyncio
import dataclasses
import hashlib
import http.client
import io
import json
import plistlib
import queue
import secrets
import ssl
import tempfile
import threading
import time
import unittest
import uuid
import zipfile
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import AsyncMock

from pad_service import APP, BUNDLE, CHUNK, Companion, Package, Server, paired_identity, local
from pad_usb import DeviceError, install, mirror, native_point
from assistant_app import decode_frame
from PIL import Image

OLD="20261201000100"
NEXT="20261201000200"


def archive(signed=False, bundle=BUNDLE):
    buf=io.BytesIO()
    with zipfile.ZipFile(buf,"w") as z:
        z.writestr(APP+"Info.plist",plistlib.dumps(dict(CFBundleExecutable="giantsRemote",UIDeviceFamily=[2],
            GRBuild=NEXT,CFBundleIdentifier=bundle,CFBundleSupportedPlatforms=["iPhoneOS"])))
        z.writestr(APP+"giantsRemote",b"JRPadLink"+bytes(CHUNK*2))
        if signed:
            z.writestr(APP+"embedded.mobileprovision",b"test fixture only")
            z.writestr(APP+"_CodeSignature/CodeResources",b"test fixture only")
    with tempfile.TemporaryDirectory() as folder:
        path=Path(folder)/"synthetic.ipa"
        path.write_bytes(buf.getvalue())
        return Package.read(path)


class Channel(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        ctx,cls.pin,cls.token=paired_identity()
        cls.state=Companion(cls.token)
        cls.server=Server("127.0.0.1",cls.state,ctx,test=True)
        threading.Thread(target=cls.server.serve_forever,daemon=True).start()

    @classmethod
    def tearDownClass(cls):
        cls.state.clear()
        cls.server.shutdown()
        cls.server.server_close()

    def call(self,url,body=None,build=OLD,token=None,bundle=BUNDLE,expect=200,pin=None):
        client=ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
        client.check_hostname=False
        client.verify_mode=ssl.CERT_NONE
        conn=http.client.HTTPSConnection(*self.server.server_address,timeout=4,context=client)
        try:
            conn.connect()
            if hashlib.sha256(conn.sock.getpeercert(binary_form=True)).hexdigest()!=(pin or self.pin):
                raise ssl.SSLError("pin mismatch")
            conn.request('GET' if body is None else 'POST','/v1/'+url,body=body,headers={
                'Authorization':'Bearer '+(token or self.token),'X-GR-Build':build,'X-GR-Bundle':bundle})
            reply=conn.getresponse()
            self.assertEqual(reply.status,expect)
            data=reply.read()
            return json.loads(data) if expect==200 and reply.getheader("Content-Type")=="application/json" else data
        finally:
            conn.close()

    def setUp(self):
        self.state.last_request=-100
        self.state.pending=self.state.usb_request=None
        self.state.installing=False
        self.state.select(None)

    def test_private(self):
        for ip in ['0.0.0.0','127.0.0.1','1.1.1.1','172.32.0.1','169.254.1.1','::1','not an ip']:
            self.assertFalse(local(ip))
        self.assertTrue(all(local(ip) for ip in ['192.168.1.2','172.18.0.1','100.64.0.0','10.8.1.5']))
        with self.assertRaises(ValueError):
            Server("0.0.0.0",None,None)
        with self.assertRaises(ValueError):
            archive(bundle='different.app')

    def test_peer(self):
        self.call('info',token=secrets.token_hex(32),expect=403)
        with self.assertRaises(ssl.SSLError):
            self.call('info',pin='0'*64)
        self.assertEqual(self.call('info'),{'protocol':1})
        self.call('info',build='x',expect=409)

    def test_download(self):
        pkg=archive()
        self.state.select(pkg)
        info=self.call('info')
        self.assertTrue(info['download'] and not info['install'])
        root="archive/"+info['sha256']+"/"
        data=b"".join(self.call(root+str(n)) for n in range(0,info['size'],CHUNK))
        self.assertEqual(hashlib.sha256(data).hexdigest(),pkg.digest)
        self.assertEqual(data,pkg.data)
        self.call(root+'0',build=NEXT,expect=409)
        self.call(root+'1',expect=409)
        self.call('install/'+pkg.digest,b'',expect=409)
        self.state.select(archive(signed=True))
        self.call(root+'0',expect=409)

    def test_usb(self):
        self.call('usb',b'',bundle='other',expect=409)
        self.assertTrue(self.call('usb',b'')['queued'])
        self.assertEqual(self.state.take_usb(),BUNDLE)
        self.assertIsNone(self.state.take_usb())

    def test_install(self):
        pkg=archive(signed=True)
        self.state.select(pkg)
        self.assertFalse(self.call("info")["download"])
        self.assertTrue(self.call("info")["install"])
        self.call("archive/"+pkg.digest+"/0",expect=409)
        self.call("install/"+pkg.digest,b'',bundle="other",expect=409)
        self.call("install/"+pkg.digest,b'',build=NEXT,expect=409)
        self.assertTrue(self.call("install/"+pkg.digest,b"")['queued'])
        self.call("install/"+pkg.digest,b"",expect=409)
        self.assertIs(self.state.take_install(),pkg)
        self.assertIsNone(self.state.take_install())
        self.assertFalse(self.call("info")["install"])

    def test_assist(self):
        out=io.BytesIO()
        Image.new("RGB",(80,40)).save(out,format="JPEG")
        data=out.getvalue()
        name=str(uuid.uuid4())
        url=f"assist/{name}/"
        self.assertEqual(self.call(url+"1",data),{"seq":1})
        self.assertEqual(decode_frame(self.state.current_frame()[3],90,600,800).size,(40,80))
        self.call(url+"1",data,expect=409)
        self.assertFalse(self.state.send("other",1,"tap"))
        self.assertFalse(self.state.send(name,1,"install"))
        self.assertFalse(self.state.send(name,1,"tap",1,1))
        self.assertTrue(self.state.send(name,1,"tap",.1,.4))
        self.assertEqual(self.call(url+"2",data),dict(cmd="tap",seq=2,x=.1,y=.4))
        self.assertEqual(self.call(url+"3",data),{"seq":3})
        self.state.send(name,3,"stop")
        self.assertEqual(self.call(url+"4",data)["cmd"],"stop")
        self.assertIsNone(self.state.current_frame())
        self.call(url+"5",data,expect=409)


class Service:
    def __init__(self,*args,**kwargs):
        self.__dict__.update(kwargs)

    async def __aenter__(self):
        return self

    async def __aexit__(self,*args):
        pass


class Device(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        device=Service(udid="test12345",serial="test12345",product_type="iPad-Test",paired=True,product_version="18.5")
        proxy=Service(get_apps=AsyncMock(return_value={BUNDLE:{"CFBundleExecutable":"giantsRemote","CFBundleIdentifier":BUNDLE}}),
                      install_from_bytes=AsyncMock())
        self.control=Service(launch=AsyncMock(return_value=123))
        self.driver=SimpleNamespace(select_devices_by_connection_type=AsyncMock(return_value=[device]),
            create_using_usbmux=AsyncMock(return_value=device),InstallationProxyService=lambda **kw:proxy,
            UserspaceRsdTunnel=lambda **kw:device,DvtProvider=Service,ProcessControl=lambda dvt:self.control)
        self.device,self.proxy=device,proxy
        self.ok=AsyncMock(return_value=True)

    async def run_install(self,pkg):
        return await install(pkg,self.ok,lambda s:None,self.driver)

    async def test_unsigned_rejected(self):
        with self.assertRaises(DeviceError):
            await self.run_install(archive())
        self.driver.select_devices_by_connection_type.assert_not_called()

    async def test_tamper_rejected(self):
        with self.assertRaises(DeviceError):
            await self.run_install(dataclasses.replace(archive(True),data=b"other"))

    async def test_no_consent(self):
        self.ok.return_value=False
        self.assertIn("取消",await self.run_install(archive(True)))
        self.proxy.install_from_bytes.assert_not_called()
        self.control.launch.assert_not_called()

    async def test_trust_required(self):
        self.device.paired=False
        with self.assertRaises(DeviceError):
            await self.run_install(archive(True))
        self.driver.create_using_usbmux.assert_awaited_once_with(serial=self.device.serial,connection_type="USB",autopair=False)

    async def test_install_launch(self):
        pkg=archive(True)
        self.assertIn("启动进程",await self.run_install(pkg))
        self.proxy.install_from_bytes.assert_awaited_once_with(pkg.data)
        self.control.launch.assert_awaited_once_with(bundle_id=BUNDLE,kill_existing=False)

    async def test_partial_install(self):
        self.control.launch.side_effect=OSError()
        self.assertIn("手动打开",await self.run_install(archive(True)))

    async def test_refused_signature(self):
        self.proxy.install_from_bytes.side_effect=OSError()
        with self.assertRaises(DeviceError):
            await self.run_install(archive(True))
        self.control.launch.assert_not_called()

    async def test_wrong_device(self):
        self.driver.select_devices_by_connection_type.return_value=[self.device,self.device]
        with self.assertRaises(DeviceError):
            await self.run_install(archive(True))
        self.proxy.install_from_bytes.assert_not_called()

    async def test_local_usb_view(self):
        async def updates():
            yield {"lockScreenVisible":False}
            await asyncio.sleep(1)
        stop=threading.Event()
        local=queue.Queue()
        info=Service(standby_state_updates=updates,get_display_info=AsyncMock(return_value={}))
        touch=Service(tap=AsyncMock(),drag=AsyncMock())
        display=Service(capture_screenshot=AsyncMock(return_value={"image":b"synthetic"}))
        d=self.driver
        d.UserspaceRsdTunnel=lambda **k:Service(udid=self.device.udid)
        d.DeviceInfoService=lambda _:info
        d.IndigoHIDService=lambda _:touch
        d.ScreenCaptureService=lambda _:display
        d.select_display=lambda x:x
        d.display_rotation=lambda _:90
        def show(seq,rot,raw):
            self.assertEqual(raw,b"synthetic")
            if seq==1:
                local.put((1,90,time.monotonic(),(.25,.5),(.25,.5)))
            else:
                stop.set()
        await mirror(BUNDLE,self.ok,show,local,stop,d)
        touch.tap.assert_awaited_once_with(.5,.75)
        touch.drag.assert_not_called()
        with self.assertRaises(ValueError):
            native_point(-.5,1,0)


if __name__=="__main__":
    unittest.main()
