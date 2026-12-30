"""WebcamPro: cliente de Windows."""
import io
import json
import os
import queue
import shutil
import socket
import subprocess
import sys
import threading
import time
import urllib.request
import zipfile
from pathlib import Path

import av
import customtkinter as ctk
import pyvirtualcam

VIDEO_PORT, CONTROL_PORT = 5000, 5001
WIDTH, HEIGHT = 1920, 1080
DATA_DIR = Path(os.environ.get("LOCALAPPDATA", str(Path.home()))) / "WebcamPro"
ADB_FILES = ("adb.exe", "AdbWinApi.dll", "AdbWinUsbApi.dll")
ADB_URL = "https://dl.google.com/android/repository/platform-tools-latest-windows.zip"
NO_WINDOW = getattr(subprocess, "CREATE_NO_WINDOW", 0)


def find_adb():
    """Copia el ADB incluido a una carpeta fija; si falta, lo descarga."""
    target = DATA_DIR / "adb"
    exe = target / "adb.exe"
    if exe.exists():
        return str(exe)
    bundled = Path(getattr(sys, "_MEIPASS", Path(__file__).parent)) / "adb"
    target.mkdir(parents=True, exist_ok=True)
    if (bundled / "adb.exe").exists():
        for name in ADB_FILES:
            shutil.copy2(bundled / name, target / name)
    else:
        with urllib.request.urlopen(ADB_URL, timeout=60) as response:
            archive = zipfile.ZipFile(io.BytesIO(response.read()))
        for name in ADB_FILES:
            (target / name).write_bytes(archive.read(f"platform-tools/{name}"))
    return str(exe)


def adb(*args):
    result = subprocess.run([find_adb(), *args], capture_output=True, text=True,
                            timeout=30, creationflags=NO_WINDOW)
    if result.returncode != 0:
        raise RuntimeError(result.stderr.strip() or "Falló ADB")
    return result.stdout


def setup_usb():
    lines = adb("devices").splitlines()[1:]
    states = [line.split()[1] for line in lines if len(line.split()) >= 2]
    if "unauthorized" in states:
        raise RuntimeError("Aceptá el aviso de depuración USB en el celular")
    if states.count("device") != 1:
        raise RuntimeError("Conectá un solo celular con la depuración USB activada")
    for port in (VIDEO_PORT, CONTROL_PORT):
        adb("forward", f"tcp:{port}", f"tcp:{port}")


class Session:
    """Una conexión. Los hilos avisan a la interfaz por la cola `events`."""

    def __init__(self, host, pin, usb, events):
        self.host, self.pin, self.usb, self.events = host, pin, usb, events
        self.stop = threading.Event()
        self.commands = {}
        self.lock = threading.Lock()
        self.sockets = []
        self.fps = 30
        threading.Thread(target=self.run, daemon=True).start()

    def emit(self, kind, data=None):
        self.events.put((self, kind, data))

    def send(self, command):
        with self.lock:  # solo se guarda el último valor de cada control
            self.commands.pop(command["cmd"], None)
            self.commands[command["cmd"]] = command

    def connect(self, port):
        sock = socket.create_connection((self.host, port), timeout=8)
        self.sockets.append(sock)
        return sock

    def request(self, reader, sock, message):
        sock.sendall((json.dumps(message) + "\n").encode())
        line = reader.readline()
        if not line:
            raise ConnectionError("El celular cerró la conexión. ¿Tocaste Iniciar cámara?")
        return json.loads(line)

    def run(self):
        try:
            if self.usb:
                self.emit("status", "Preparando USB…")
                setup_usb()
            control = self.connect(CONTROL_PORT)
            reader = control.makefile("r", encoding="utf-8")
            if not self.request(reader, control, {"cmd": "auth", "pin": self.pin})["ok"]:
                raise RuntimeError("PIN incorrecto")
            caps = self.request(reader, control, {"cmd": "get_caps"})["caps"]
            self.fps = caps["fps"]
            self.emit("caps", caps)
            threading.Thread(target=self.video, daemon=True).start()
            while not self.stop.wait(0.05):
                with self.lock:
                    pending, self.commands = list(self.commands.values()), {}
                for command in pending:
                    answer = self.request(reader, control, command)
                    if not answer.get("ok"):
                        self.emit("status", answer.get("error", "Comando rechazado"))
                    elif command["cmd"] == "set_camera":
                        time.sleep(0.8)
                        self.emit("caps", self.request(reader, control, {"cmd": "get_caps"})["caps"])
        except Exception as error:
            self.fail(error)

    def video(self):
        camera = None
        try:
            sock = self.connect(VIDEO_PORT)
            sock.sendall((self.pin + "\n").encode())
            sock.settimeout(10)
            decoder = av.CodecContext.create("h264", "r")
            decoder.thread_type = "SLICE"
            last_preview = 0.0
            while not self.stop.is_set():
                chunk = sock.recv(65536)
                if not chunk:
                    raise ConnectionError("Se cortó el video")
                for packet in decoder.parse(chunk):
                    for frame in decoder.decode(packet):
                        if camera is None:
                            try:
                                camera = pyvirtualcam.Camera(
                                    WIDTH, HEIGHT, self.fps, backend="obs",
                                    fmt=pyvirtualcam.PixelFormat.I420)
                            except Exception as error:
                                raise RuntimeError(
                                    "No se pudo abrir la cámara virtual. Instalá OBS Studio "
                                    f"y cerrá su cámara virtual. ({error})")
                            self.emit("status", f"Transmitiendo a {camera.device}")
                        yuv = frame.reformat(width=WIDTH, height=HEIGHT, format="yuv420p")
                        camera.send(yuv.to_ndarray())
                        if time.monotonic() - last_preview > 0.1:
                            last_preview = time.monotonic()
                            small = frame.reformat(width=480, height=270, format="rgb24")
                            self.emit("preview", small.to_image())
        except Exception as error:
            self.fail(error)
        finally:
            if camera is not None:
                camera.close()

    def fail(self, error):
        if not self.stop.is_set():
            self.emit("error", str(error))
            self.close()

    def close(self):
        self.stop.set()
        for sock in self.sockets:
            try:
                sock.shutdown(socket.SHUT_RDWR)
            except OSError:
                pass
            sock.close()


class App(ctk.CTk):
    def __init__(self):
        super().__init__()
        self.title("WebcamPro")
        self.geometry("560x800")
        self.events = queue.Queue()
        self.session = None
        self.cameras = {}
        body = ctk.CTkScrollableFrame(self)
        body.pack(fill="both", expand=True, padx=10, pady=10)

        self.mode = ctk.CTkSegmentedButton(body, values=["USB", "Wi-Fi"])
        self.mode.set("USB")
        self.mode.pack(fill="x", pady=4)
        self.ip = ctk.CTkEntry(body, placeholder_text="IP del celular (solo Wi-Fi)")
        self.ip.pack(fill="x", pady=4)
        self.pin = ctk.CTkEntry(body, placeholder_text="PIN que muestra el celular")
        self.pin.pack(fill="x", pady=4)
        self.button = ctk.CTkButton(body, text="Conectar", command=self.toggle)
        self.button.pack(fill="x", pady=4)
        self.status = ctk.CTkLabel(body, text="Desconectado", wraplength=500)
        self.status.pack(pady=4)
        self.preview = ctk.CTkLabel(body, text="")
        self.preview.pack(pady=4)

        self.lens = ctk.CTkOptionMenu(body, values=["Cámara"], command=self.change_lens)
        self.lens.pack(fill="x", pady=4)
        self.zoom = self.slider(body, "Zoom", lambda v: self.send(cmd="zoom", value=v))
        self.auto = ctk.CTkSwitch(body, text="Enfoque automático", command=self.change_focus)
        self.auto.select()
        self.auto.pack(anchor="w", pady=4)
        self.focus = self.slider(body, "Enfoque manual (lejos → cerca)", lambda v: self.change_focus())
        self.exposure = self.slider(body, "Exposición",
                                    lambda v: self.send(cmd="exposure", value=round(v)))
        self.torch = ctk.CTkSwitch(body, text="Flash",
                                   command=lambda: self.send(cmd="torch", on=bool(self.torch.get())))
        self.torch.pack(anchor="w", pady=4)
        self.protocol("WM_DELETE_WINDOW", self.quit_app)
        self.after(30, self.poll)

    def slider(self, parent, text, command):
        ctk.CTkLabel(parent, text=text).pack(anchor="w")
        widget = ctk.CTkSlider(parent, from_=0, to=1, command=command)
        widget.set(0)
        widget.pack(fill="x", pady=4)
        return widget

    def send(self, **command):
        if self.session:
            self.session.send(command)

    def change_focus(self):
        self.send(cmd="focus", auto=bool(self.auto.get()), value=self.focus.get())

    def change_lens(self, name):
        if name in self.cameras:
            self.send(cmd="set_camera", id=self.cameras[name])

    def toggle(self):
        if self.session:
            self.disconnect("Desconectado")
            return
        usb = self.mode.get() == "USB"
        host = "127.0.0.1" if usb else self.ip.get().strip()
        pin = self.pin.get().strip()
        if not host or not pin:
            self.status.configure(text="Completá la IP (en Wi-Fi) y el PIN")
            return
        self.session = Session(host, pin, usb, self.events)
        self.button.configure(text="Desconectar")
        self.status.configure(text="Conectando…")

    def disconnect(self, message):
        if self.session:
            self.session.close()
        self.session = None
        self.button.configure(text="Conectar")
        self.status.configure(text=message)

    def apply_caps(self, caps):
        self.cameras = {c["name"]: c["id"] for c in caps["cameras"]}
        self.lens.configure(values=list(self.cameras))
        for name, ident in self.cameras.items():
            if ident == caps["camera"]:
                self.lens.set(name)
        low, high = caps["zoom_min"], caps["zoom_max"]
        self.zoom.configure(from_=low, to=max(high, low + 0.01))
        self.zoom.set(1)
        ev_low, ev_high = caps["ev_min"], caps["ev_max"]
        self.exposure.configure(from_=ev_low, to=max(ev_high, ev_low + 1))
        self.exposure.set(0)
        self.auto.select()
        self.focus.set(0)
        self.focus.configure(state="normal" if caps["manual_focus"] else "disabled")
        self.torch.deselect()
        self.torch.configure(state="normal" if caps["torch"] else "disabled")

    def poll(self):
        while not self.events.empty():
            session, kind, data = self.events.get()
            if session is not self.session:
                continue
            if kind == "status":
                self.status.configure(text=data)
            elif kind == "error":
                self.disconnect(f"Error: {data}")
            elif kind == "caps":
                self.apply_caps(data)
            elif kind == "preview":
                image = ctk.CTkImage(light_image=data, size=(480, 270))
                self.preview.configure(image=image)
                self.preview.image = image
        self.after(30, self.poll)

    def quit_app(self):
        if self.session:
            self.session.close()
        self.destroy()


if __name__ == "__main__":
    ctk.set_appearance_mode("dark")
    App().mainloop()
