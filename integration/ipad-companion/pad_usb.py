"""Local, previously trusted USB only. No device selection or pairing over HTTP."""
import asyncio
import contextlib
import hashlib
import os
import time
from contextlib import asynccontextmanager


class DeviceError(Exception):
    pass


def load_driver():
    from pymobiledevice3.lockdown import create_using_usbmux
    from pymobiledevice3.usbmux import select_devices_by_connection_type
    from pymobiledevice3.remote.userspace_tunnel import UserspaceRsdTunnel
    from pymobiledevice3.services.installation_proxy import InstallationProxyService
    from pymobiledevice3.services.dvt.instruments.dvt_provider import DvtProvider
    from pymobiledevice3.services.dvt.instruments.process_control import ProcessControl
    from pymobiledevice3.remote.core_device.screen_capture_service import ScreenCaptureService
    from pymobiledevice3.remote.core_device.device_info import DeviceInfoService, select_display, display_rotation
    from pymobiledevice3.remote.core_device.hid_service import IndigoHIDService
    from types import SimpleNamespace
    return SimpleNamespace(**locals())


@asynccontextmanager
async def connected(driver, bundle):
    if os.getenv('USBMUXD_SOCKET_ADDRESS'):
        raise DeviceError("请先关闭 USB 转发，改用本机 USB 连接。")
    candidates = await driver.select_devices_by_connection_type("USB")
    if len(candidates) != 1:
        raise DeviceError("请只连接一台已信任且解锁的 iPad。")
    serial = candidates[0].serial
    async with await driver.create_using_usbmux(serial=serial, connection_type="USB", autopair=False) as device:
        if not device.paired or not (device.product_type or "").startswith("iPad") or not device.udid:
            raise DeviceError("需要已信任此电脑的 iPad。")
        async with driver.InstallationProxyService(lockdown=device) as lookup:
            apps = await lookup.get_apps(application_type="User", bundle_identifiers=[bundle])
        current = apps.get(bundle,{})
        if current.get('CFBundleExecutable')!='giantsRemote' or current.get("CFBundleIdentifier")!=bundle:
            raise DeviceError("找不到同一应用标识的 giantsRemote。请先签名安装配套 IPA。")
        yield device


@asynccontextmanager
async def developer(driver, device):
    if int(device.product_version.split('.')[0]) < 17:
        yield device
        return
    async with driver.UserspaceRsdTunnel(serial=device.udid,autopair=False,remotepairing_fallback=False) as rsd:
        if rsd.udid != device.udid:
            raise DeviceError("USB 设备已更换。")
        yield rsd


async def install(package, approved, status, driver=None):
    if not package.provisioned or hashlib.sha256(package.data).hexdigest()!=package.digest:
        raise DeviceError("请先在本机选择已签名的更新包。")
    driver = driver or load_driver()
    async with connected(driver,package.bundle) as device:
        if not await approved(device.udid[-4:]):
            return "已取消安装。"
        status("正在安装，签名由 iPadOS 验证。请勿拔线。")
        try:
            async with driver.InstallationProxyService(lockdown=device) as proxy:
                await asyncio.wait_for(proxy.install_from_bytes(package.data),timeout=160)
        except TimeoutError:
            raise DeviceError("设备未在预期时间内返回安装结果，请在 iPad 上核对。") from None
        except Exception:
            raise DeviceError("安装未完成，请检查签名、描述文件、剩余空间和设备信任。") from None
        status("安装已完成，正在重新打开 giantsRemote…")
        try:
            async with asyncio.timeout(30), developer(driver,device) as service:
                async with driver.DvtProvider(service) as dvt, driver.ProcessControl(dvt) as ctl:
                    pid = await ctl.launch(bundle_id=package.bundle,kill_existing=False)
                    if isinstance(pid,int) and pid>0:
                        return "安装完成，设备已返回新版启动进程。"
        except Exception:
            pass
        return "已安装，未确认重新打开。请解锁后手动打开，或检查开发者模式和开发镜像。"


def native_point(x,y,rotation):
    if not 0<=x<1 or not 0<=y<1:
        raise ValueError("outside picture")
    return {0:(x,y),90:(y,1-x),180:(1-x,1-y),-90:(1-y,x)}[rotation]


async def watch_lock(info,stop):
    # No frame is released until an unlocked state has been observed.
    async for state in info.standby_state_updates():
        if state.get("lockScreenVisible") is not False or state.get("standByVisible"):
            break
        yield True
    stop.set()


async def mirror(bundle, approved, publish, events, stop, driver=None):
    """The USB display has a local queue. No HTTP peer can read it or send it events."""
    driver = driver or load_driver()
    async with connected(driver,bundle) as device:
        if not await approved(device.udid[-4:]) or stop.is_set():
            return "已取消 USB 协助。"
        async with developer(driver,device) as rsd:
            if rsd is device:
                raise DeviceError("此系统不支持 USB 开发设备显示服务。")
            async with (driver.DeviceInfoService(rsd) as info, driver.DeviceInfoService(rsd) as lock_info,
                        driver.ScreenCaptureService(rsd) as display, driver.IndigoHIDService(rsd) as touch):
                locks=watch_lock(lock_info,stop)
                if not await asyncio.wait_for(anext(locks,False),timeout=5):
                    raise DeviceError("请先解锁 iPad。")
                async def monitor():
                    try:
                        async for _ in locks:
                            pass
                    finally:
                        stop.set()
                task=asyncio.create_task(monitor())
                end=time.monotonic()+300
                seq=0
                try:
                    while time.monotonic()<end and not stop.is_set():
                        surface=driver.select_display(await asyncio.wait_for(info.get_display_info(),4))
                        rotation=driver.display_rotation(surface)
                        result=await asyncio.wait_for(display.capture_screenshot(),6)
                        if stop.is_set() or time.monotonic()>=end:
                            break
                        seq+=1
                        publish(seq,rotation,result["image"])
                        await asyncio.sleep(.12)
                        while not events.empty() and not stop.is_set():
                            frame,angle,at,first,last=events.get_nowait()
                            if not seq-1<=frame<=seq or angle!=rotation or time.monotonic()-at>1.0:
                                continue
                            a=native_point(*first,rotation)
                            b=native_point(*last,rotation)
                            if time.monotonic()>=end or stop.is_set():
                                break
                            if abs(a[0]-b[0])+abs(a[1]-b[1])<.012:
                                await asyncio.wait_for(touch.tap(*a),3)
                            else:
                                await asyncio.wait_for(touch.drag(*a,*b),3)
                finally:
                    task.cancel()
                    with contextlib.suppress(asyncio.CancelledError):
                        await task
    return "USB 协助已结束。"
