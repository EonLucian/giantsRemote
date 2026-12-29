"""Visible Windows helper for the giantsRemote iPad workbench."""
import asyncio
import io
import os
from pathlib import Path
import queue
import sys
import threading
import time
import tkinter as tk
from tkinter import filedialog, messagebox, ttk

import ifaddr
import qrcode
from PIL import Image, ImageTk

from pad_service import Server, Package, Companion, local, paired_identity, is_tailnet
import pad_usb


def addresses():
    result = set()
    for adapter in ifaddr.get_adapters():
        for address in adapter.ips:
            if isinstance(address.ip,str) and local(address.ip):
                result.add(address.ip)
    return sorted(result, key=lambda ip:(not is_tailnet(ip),not ip.startswith("192.168."),ip))


def decode_frame(data, rotation, width, height):
    with Image.open(io.BytesIO(data),formats=["JPEG","PNG"]) as photo:
        if photo.width*photo.height>16000000:
            raise ValueError("oversized picture")
        photo.thumbnail((height,width) if abs(rotation)==90 else (width,height),Image.Resampling.BILINEAR)
        return photo.rotate(-rotation,expand=True).convert("RGB")


class Window:
    def __init__(self,root):
        self.root=root
        root.title("giantsRemote  ·  iPad 助手")
        root.geometry("1080x732")
        root.minsize(900,620)
        root.configure(bg="#eff3f8")
        style=ttk.Style()
        style.theme_use("clam")
        style.configure(".",font=("Microsoft YaHei UI",10))
        style.configure("TButton",padding=(8,7),borderwidth=0,background="#e7efff",foreground="#154883")
        style.map("TButton",background=[("active","#d4e3fd")])
        style.configure("Main.TButton",background="#1766cf",foreground="white")
        style.map("Main.TButton",background=[("active","#1357ae")])
        style.configure("Stop.TButton",background="#ffebe7",foreground="#a52523")
        style.map("Stop.TButton",background=[("active","#ffd9d1")])
        self.server=self.state=self.code=self.qr=self.package=None
        self.current=self.photo=self.rect=self.first=None
        self.work=None
        self.usb_frame=None
        self.usb_stop=threading.Event()
        self.taps=queue.Queue(maxsize=2)
        self.inbox=queue.Queue()
        self.sidebar=left=tk.Frame(root,bg="#fff",width=314)
        left.pack(side="left",fill="y")
        left.pack_propagate(False)

        def label(text="",size=10,fg="#526579",gap=5,bold=False):
            item=tk.Label(left,text=text,font=("Microsoft YaHei UI",size,"bold" if bold else "normal"),
                          bg="#fff",fg=fg,anchor="w",justify="left",wraplength=274)
            item.pack(fill="x",padx=20,pady=(gap,3))
            return item
        label("iPad 助手",19,"#142239",18,True)
        label("1    异地选 Tailscale 地址",11,"#172335",12,True)
        self.address=ttk.Combobox(left,state="readonly",postcommand=self.refresh)
        self.address.pack(fill="x",padx=20,pady=4)
        self.refresh()
        self.toggle=ttk.Button(left,text="开启配对与更新",style="Main.TButton",command=self.switch)
        self.toggle.pack(fill="x",padx=20,pady=5)
        label("2    在 iPad 工作台点「更新」配对",11,"#172335",15,True)
        label("拍摄右侧二维码，或粘贴配对码。请勿将配对码或二维码发给其他人。")
        line=tk.Frame(left,bg="white")
        line.pack(fill="x",padx=20,pady=5)
        ttk.Button(line,text="二维码",command=self.show_code).pack(side="left",fill="x",expand=True)
        ttk.Button(line,text="复制配对码",command=self.copy_code).pack(side="left",padx=(4,0))
        ttk.Button(line,text="重置配对",command=self.reset).pack(side="right",padx=(6,0))
        label("3    提供更新",11,"#172335",15,True)
        self.select=ttk.Button(left,text="选择本机 IPA…",command=self.choose)
        self.select.pack(fill="x",padx=20,pady=5)
        self.release=label("未签名包可下载。自动安装需要你已签名的 IPA 和受信任的 USB 连接。")
        label("4    接收协助",11,"#172335",15,True)
        label("在 iPad 点「允许电脑协助」。工作台支持点击、滚动和修改设置。USB 控制需要兼容的开发设备。")
        self.reset_note=label("",9,"#296247",10)
        main=tk.Frame(root,bg="#eff3f8")
        main.pack(side="left",fill="both",expand=True,padx=22,pady=20)
        self.heading=tk.Label(main,text="等待配对",font=("Microsoft YaHei UI",15,"bold"),
                              fg="#152739",bg="#eff3f8",anchor="w")
        self.heading.pack(fill="x",pady=(0,12))
        self.area=tk.Canvas(main,bg="#172639",highlightthickness=0)
        self.area.pack(fill="both",expand=True)
        self.area.bind("<ButtonPress-1>",self.press)
        self.area.bind("<ButtonRelease-1>",self.release_click)
        self.area.bind("<MouseWheel>",self.wheel)
        self.area.bind("<Configure>",lambda event:self.draw(force=True))
        controls=tk.Frame(main,bg="#eff3f8")
        controls.pack(fill="x",pady=(14,4))
        for title,cmd in (("应用串流设置","save"),("取消设置","cancel")):
            ttk.Button(controls,text=title,command=lambda c=cmd:self.send(c)).pack(side="left",padx=(0,8))
        ttk.Button(controls,text="停止协助",style="Stop.TButton",command=self.stop_assist).pack(side="right")
        self.status=tk.Label(main,font=("Microsoft YaHei UI",10),bg="#eff3f8",fg="#38516a",
                             wraplength=530,anchor="w",justify="left",height=2)
        self.status.pack(fill="x")
        self.note("异地时两端需在线。同一局域网可以直接配对。开启前不会监听网络。")
        self.identity=Path(os.environ.get('LOCALAPPDATA',Path.home()))/"JavaRemote"/"ipad-link-v1.dpapi"
        root.protocol("WM_DELETE_WINDOW",self.close)
        root.bind("<Escape>",lambda e:self.stop_assist())
        self.tick()

    def refresh(self):
        self.address["values"]=ips=addresses()
        if self.address.get() not in ips:
            self.address.set(ips[0] if ips else "")

    def note(self,msg):
        self.status.configure(text=msg)

    def choose(self):
        if self.work:
            return
        filename=filedialog.askopenfilename(filetypes=[("iPad 安装包","*.ipa")])
        if not filename:
            return
        try:
            item=Package.read(Path(filename))
            if self.state:
                self.state.select(item)
            self.package=item
            mode="USB 安装候选 · 由 iPadOS 验签" if item.provisioned else "仅供下载 · 未签名"
            self.release.configure(text=f"{item.build}\n{mode}")
            self.note("请在配对的 iPad 上点「更新」。仅显示更高版本。")
        except Exception:
            self.note("无法使用此安装包。请检查应用名称、构建编号和签名文件。")

    def show_code(self):
        if not self.code or self.current or self.work:
            return
        self.qr=qrcode.make(self.code,box_size=8,border=4).get_image().convert('RGB')
        self.qr_shown=time.monotonic()
        self.draw(force=True)
        self.note("此二维码等同于配对凭据。配对成功后自动隐藏。")

    def reset(self):
        if self.work or not messagebox.askyesno("重置配对","旧二维码和已配对设备将失效，需要重新扫码。"):
            return
        if self.server:
            self.switch()
        try:
            paired_identity(self.identity,renew=True)
            self.note("配对已重置。请重新开启并扫码。")
        except Exception:
            self.note("无法重置配对，请检查当前用户的存储权限。")

    def copy_code(self):
        if not self.code or self.work or self.current:
            return
        if not messagebox.askyesno("复制配对凭据", "剪贴板同步可能把配对码传给其他设备。仅在受信任的环境中使用，确认复制？", default="no"):
            return
        self.root.clipboard_clear()
        self.root.clipboard_append(self.code)
        self.note("配对码已复制。请在 iPad 上粘贴，使用后清除剪贴板。")

    def switch(self):
        if self.work:
            self.note("请先结束设备操作。")
            return
        if self.server:
            self.state.clear()
            self.server.shutdown()
            self.server.server_close()
            self.state=self.server=self.code=self.qr=None
            self.address.configure(state="readonly")
            self.toggle.configure(text="开启配对与更新")
            self.draw(force=True)
            self.note("监听已关闭。")
            return
        try:
            ip=self.address.get()
            if not local(ip) or ip not in addresses():
                self.refresh()
                self.note("请连接局域网或 Tailscale，再选择电脑地址。")
                return
            ctx,pin,token=paired_identity(self.identity)
            state=Companion(token)
            state.select(self.package)
            server=Server(ip,state,ctx)
            threading.Thread(target=server.serve_forever,kwargs={"poll_interval":.1},daemon=True).start()
            self.server,self.state,self.code=server,state,f"GR1|{ip}|{pin}|{token}"
            self.address.configure(state="disabled")
            self.toggle.configure(text="停止配对与更新")
            self.show_code()
        except Exception:
            self.note("无法开启。请确认地址可用、端口 17885 未占用，必要时重置配对。")

    def point(self,event):
        if self.rect and self.current:
            x,y,w,h=self.rect
            p=((event.x-x)/w,(event.y-y)/h)
            if all(0<=v<1 for v in p):
                return p
        return None

    def press(self,event):
        p=self.point(event)
        self.first=(self.current[0],self.current[1],p) if p else None

    def release_click(self,event):
        p,first=self.point(event),self.first
        self.first=None
        if p and first and first[0]==self.current[0] and self.current[1]-first[1]<=4:
            if self.work=="usb":
                try:
                    self.taps.put_nowait((self.current[1],self.current[4],time.monotonic(),first[2],p))
                except queue.Full:
                    pass
            elif not self.work:
                self.send("tap",*p)

    def wheel(self,event):
        p=self.point(event)
        if p:
            self.send("up" if event.delta>0 else "down",*p)

    def send(self,cmd,x=0,y=0):
        if self.state and self.current and not self.work:
            self.state.send(*self.current[:2],cmd,x,y)

    def stop_assist(self):
        if self.work=="usb":
            self.usb_stop.set()
            self.usb_frame=None
        else:
            self.send("stop")
        self.qr=None
        self.draw(force=True)

    def draw(self,force=False):
        w,h=self.area.winfo_width(),self.area.winfo_height()
        if w<40 or h<40:
            return
        frame=None
        if self.work=="usb":
            if self.usb_frame and not self.usb_stop.is_set() and time.monotonic()-self.usb_frame[2]<5:
                frame=self.usb_frame
        elif self.state and not self.work:
            frame=self.state.current_frame()
        if not force and self.current is frame:
            return
        self.current=frame
        self.area.delete("all")
        self.rect=self.photo=None
        if frame:
            self.qr=None
            self.heading.configure(text="USB 设备控制 · 仅本机" if self.work=="usb" else "iPad 工作台 · 正在协助")
            try:
                img=decode_frame(frame[3],frame[4] if len(frame)>4 else 0,w-10,h-10)
            except Exception:
                self.note("无法显示画面，请重新发起协助。")
                self.usb_stop.set()
                self.send("stop")
                return
            self.rect=((w-img.width)/2,(h-img.height)/2,img.width,img.height)
            self.photo=ImageTk.PhotoImage(img)
            self.area.create_image(w//2,h//2,image=self.photo)
        elif self.qr:
            self.heading.configure(text="扫码配对 · 仅限你自己的 iPad")
            size=min(w-30,h-80,400)
            if size<30:
                return
            self.photo=ImageTk.PhotoImage(self.qr.resize((size,size),Image.Resampling.NEAREST))
            self.area.create_image(w//2,h//2-20,image=self.photo)
            self.area.create_text(w//2,h//2+size//2+16,text="在 iPad 上选择「拍摄配对二维码」",fill="white",
                                  font=("Microsoft YaHei UI",11))
        else:
            self.heading.configure(text="等待 iPad" if self.server else "尚未开启")
            prompt="在 iPad 工作台点「允许电脑协助」" if self.server else "选择左侧地址并开启配对"
            self.area.create_text(w//2,h//2,text=prompt,fill="#d4e3fd",font=("Microsoft YaHei UI",13))

    def device_work(self,pkg=None,bundle=None):
        self.work="install" if pkg else "usb"
        self.qr=None
        self.usb_stop=threading.Event()
        self.usb_frame=None
        self.taps=queue.Queue(maxsize=2)
        self.note("正在核对受信任的 USB 设备…")
        self.draw(force=True)
        expires=time.monotonic()+60
        def progress(msg):
            self.inbox.put(("note",msg))
        async def confirm(suffix):
            answer=queue.Queue()
            text=(f"安装版本 {pkg.build} 并重新打开 giantsRemote？\n请确认这是你亲自签名的安装包。" if pkg else
                  "允许这台电脑显示并操作此 iPad，包括其他应用？\n仅本机操作，最多 5 分钟。请勿输入密码。按 Esc 或拔线可停止。")
            self.inbox.put(("confirm",(f"USB 设备尾号 {suffix}\n{text}",answer,expires)))
            while time.monotonic()<expires and not self.usb_stop.is_set():
                if not answer.empty():
                    return answer.get()
                await asyncio.sleep(.1)
            return False
        def publish(seq,angle,image):
            if not self.usb_stop.is_set():
                self.usb_frame=("usb",seq,time.monotonic(),image,angle)
        async def run():
            if pkg:
                return await asyncio.wait_for(pad_usb.install(pkg,confirm,progress),270)
            return await asyncio.wait_for(pad_usb.mirror(bundle,confirm,publish,self.taps,self.usb_stop),380)
        def worker():
            try:
                end=asyncio.run(run())
            except pad_usb.DeviceError as exc:
                end=str(exc)
            except Exception:
                end="未完成。请检查 Apple USB 驱动、设备信任、开发者模式和兼容的开发镜像。"
            self.inbox.put(("end",end))
        threading.Thread(target=worker,daemon=True).start()

    def tick(self):
        while not self.inbox.empty():
            event,payload=self.inbox.get()
            if event=="confirm":
                prompt,answer,deadline=payload
                if time.monotonic()<deadline and not self.usb_stop.is_set():
                    result=messagebox.askyesno("仅确认你本人在 iPad 上发起的请求",prompt,default="no")
                    answer.put(result and time.monotonic()<deadline)
                    if self.work=="usb" and result:
                        self.note("正在尝试连接 USB 开发服务。可用鼠标点按或拖动，按 Esc 停止。")
            else:
                if event=="end":
                    self.work=None
                    self.usb_frame=None
                    if self.state:
                        with self.state.lock:
                            self.state.installing=False
                self.note(payload)
        if self.state:
            online=self.state.online
            network="跨网地址" if is_tailnet(self.address.get()) else "局域网地址"
            if online and time.monotonic()-online<120:
                network+=" · iPad 最近已连接"
            self.reset_note.configure(text=network)
        else:
            self.reset_note.configure(text="")
        if self.state:
            if self.qr and online and online>self.qr_shown:
                self.qr=None
                self.draw(force=True)
                self.note("已验证连接。在 iPad 上检查更新或允许协助。")
            if not self.work:
                pkg=self.state.take_install()
                if pkg:
                    self.device_work(pkg=pkg)
                else:
                    bundle=self.state.take_usb()
                    if bundle:
                        self.device_work(bundle=bundle)
        self.draw()
        self.root.after(80,self.tick)

    def close(self):
        if self.work=="install":
            self.note("正在处理安装请求，请完成或取消后再退出。")
            return
        self.usb_stop.set()
        if self.server:
            self.state.clear()
            self.server.shutdown()
            self.server.server_close()
        self.root.destroy()


if __name__=="__main__":
    if sys.stdout is None:
        sys.stdout=sys.stderr=open(os.devnull,"w",encoding="utf-8")
    if "--self-test" in sys.argv:
        import tempfile
        import traceback
        def test_error(kind,value,tb):
            with open(Path(tempfile.gettempdir())/"giantsremote-companion-test.txt","w",encoding="utf-8") as log:
                traceback.print_exception(kind,value,tb,file=log)
            os._exit(2)
        sys.excepthook=test_error
        with tempfile.TemporaryDirectory(prefix="gr-selftest-") as temp:
            path=Path(temp)/"test.dpapi"
            assert paired_identity(path)[1:]==paired_identity(path)[1:]
            pad_usb.load_driver()
            assert qrcode.make("test").get_image().size[0]>0
            root=tk.Tk()
            root.withdraw()
            ui=Window(root)
            root.update_idletasks()
            ui.close()
    else:
        root=tk.Tk()
        Window(root)
        root.mainloop()
