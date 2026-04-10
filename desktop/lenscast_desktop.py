"""
LensCast Desktop — Use your phone as a webcam on PC.
Connects via 5-digit pairing code (WiFi), USB (ADB auto-detect),
or QR code (PC displays QR, phone scans it).
Shows preview, creates virtual camera.
"""

import sys
import os
import json
import secrets
import shutil
import socket
import subprocess
import threading
import time
import tkinter as tk
from tkinter import messagebox
import cv2
from PIL import Image, ImageTk
import urllib.request

try:
    import qrcode
    HAS_QR = True
except ImportError:
    HAS_QR = False

try:
    import pyvirtualcam
    HAS_VCAM = True
except ImportError:
    HAS_VCAM = False

# ── Color palette — matches LensCast website dark theme ──
BG = "#0A0E1A"
BG_CARD = "#111827"
BG_INPUT = "#0C1220"
BORDER = "#1E293B"
ACCENT = "#4FC3F7"
ACCENT_HOVER = "#29B6F6"
GREEN = "#4CAF50"
GREEN_DARK = "#388E3C"
RED = "#E53935"
RED_DARK = "#C62828"
FG = "#FFFFFF"
FG_DIM = "#64748B"
FG_LABEL = "#94A3B8"
DOT_RED = "#FF5F57"
DOT_YELLOW = "#FFBD2E"
DOT_GREEN = "#28C840"
PORT = 8080


class LensCastApp:
    def __init__(self):
        self.root = tk.Tk()
        self.root.title("LensCast Desktop")
        self.root.geometry("520x760")
        self.root.resizable(False, False)
        self.root.configure(bg=BG)

        try:
            if getattr(sys, 'frozen', False):
                self.root.iconbitmap(sys.executable)
            else:
                _ico = os.path.join(os.path.dirname(__file__), 'assets',
                                    'icon.ico')
                if os.path.exists(_ico):
                    self.root.iconbitmap(_ico)
        except Exception:
            pass

        # State
        self.cap = None
        self.vcam = None
        self.streaming = False
        self.vcam_active = False
        self.frame_w = 0
        self.frame_h = 0
        self.active_tab = "wifi"
        self.adb_path = None
        self.connecting = False
        self._latest_frame = None
        self._frame_lock = threading.Lock()
        self._reader_thread = None
        self._qr_token = None
        self._qr_scanning = False

        self._build_ui()
        self.root.protocol("WM_DELETE_WINDOW", self._on_close)

    # ── UI ──────────────────────────────────────────────────

    def _build_ui(self):
        main = tk.Frame(self.root, bg=BG)
        main.pack(fill=tk.BOTH, expand=True, padx=20, pady=16)

        # ── Title bar with traffic-light dots ──
        title_bar = tk.Frame(main, bg=BG)
        title_bar.pack(fill=tk.X, pady=(0, 14))

        for color in [DOT_RED, DOT_YELLOW, DOT_GREEN]:
            c = tk.Canvas(title_bar, width=12, height=12, bg=BG,
                          highlightthickness=0)
            c.create_oval(1, 1, 11, 11, fill=color, outline="")
            c.pack(side=tk.LEFT, padx=2)

        tk.Label(title_bar, text="LensCast Desktop", bg=BG, fg=FG,
                 font=("Segoe UI", 13, "bold")).pack(side=tk.LEFT, padx=(12, 0))

        self._status_dot = tk.Canvas(title_bar, width=10, height=10,
                                     bg=BG, highlightthickness=0)
        self._status_dot.create_oval(1, 1, 9, 9, fill=FG_DIM, outline="",
                                     tags="dot")
        self._status_dot.pack(side=tk.RIGHT)

        # ── Preview card ──
        preview_border = tk.Frame(main, bg=BORDER, padx=1, pady=1)
        preview_border.pack(fill=tk.X, pady=(0, 14))

        self.preview_frame = tk.Frame(preview_border, bg=BG_CARD,
                                      width=476, height=280)
        self.preview_frame.pack()
        self.preview_frame.pack_propagate(False)

        self.preview_label = tk.Label(
            self.preview_frame, bg=BG_CARD, fg=FG_DIM,
            text="No stream\n\nOpen LensCast on your phone,\n"
                 "tap Start Streaming, then connect here.",
            font=("Segoe UI", 10), justify=tk.CENTER)
        self.preview_label.pack(expand=True)

        # ── Connection card ──
        conn_border = tk.Frame(main, bg=BORDER, padx=1, pady=1)
        conn_border.pack(fill=tk.X, pady=(0, 12))

        self.conn_card = tk.Frame(conn_border, bg=BG_CARD)
        self.conn_card.pack(fill=tk.X)

        # Tab row
        tab_row = tk.Frame(self.conn_card, bg=BG_CARD)
        tab_row.pack(fill=tk.X, padx=16, pady=(14, 0))

        self.tab_buttons = {}
        for tid, label in [("wifi", "  WiFi  "), ("usb", "  USB  "),
                           ("qr", "  QR  ")]:
            btn = tk.Label(tab_row, text=label, bg=BG_CARD, fg=FG_DIM,
                           font=("Segoe UI", 10, "bold"), padx=14, pady=5,
                           cursor="hand2")
            btn.pack(side=tk.LEFT, padx=(0, 4))
            btn.bind("<Button-1>", lambda e, t=tid: self._switch_tab(t))
            self.tab_buttons[tid] = btn

        tk.Frame(self.conn_card, bg=BORDER, height=1).pack(fill=tk.X,
                                                            padx=16, pady=(10, 0))

        # ── WiFi panel ──
        self.wifi_frame = tk.Frame(self.conn_card, bg=BG_CARD)

        tk.Label(self.wifi_frame, text="ENTER CODE", bg=BG_CARD, fg=FG_LABEL,
                 font=("Segoe UI", 9, "bold")).pack(pady=(14, 10))

        digits_row = tk.Frame(self.wifi_frame, bg=BG_CARD)
        digits_row.pack(pady=(0, 14))

        self._digit_vars = []
        self._digit_entries = []
        for i in range(5):
            var = tk.StringVar()
            entry = tk.Entry(
                digits_row, textvariable=var, font=("Consolas", 22, "bold"),
                width=2, bg=BG_INPUT, fg=ACCENT, insertbackground=ACCENT,
                justify=tk.CENTER, relief=tk.FLAT,
                highlightthickness=2, highlightcolor=ACCENT,
                highlightbackground=BORDER)
            entry.pack(side=tk.LEFT, padx=4, ipady=6)
            entry.bind("<KeyRelease>",
                        lambda e, idx=i: self._on_digit_key(e, idx))
            entry.bind("<FocusIn>",
                        lambda e, ent=entry: ent.select_range(0, tk.END))
            entry.bind("<Return>", lambda e: self._wifi_connect())
            self._digit_vars.append(var)
            self._digit_entries.append(entry)

        self.wifi_connect_btn = tk.Button(
            self.wifi_frame, text="Connect",
            font=("Segoe UI", 11, "bold"),
            bg=ACCENT, fg=BG, activebackground=ACCENT_HOVER,
            activeforeground=BG, relief=tk.FLAT, cursor="hand2",
            padx=40, pady=8, command=self._wifi_connect)
        self.wifi_connect_btn.pack(pady=(0, 16))

        self.wifi_frame.pack(fill=tk.X)

        # ── USB panel ──
        self.usb_frame = tk.Frame(self.conn_card, bg=BG_CARD)

        tk.Label(self.usb_frame,
                 text="Make sure USB Debugging is\nenabled on your phone",
                 bg=BG_CARD, fg=FG_LABEL, font=("Segoe UI", 9),
                 justify=tk.CENTER).pack(pady=(16, 12))

        self.usb_connect_btn = tk.Button(
            self.usb_frame, text="Connect via USB",
            font=("Segoe UI", 11, "bold"),
            bg=ACCENT, fg=BG, activebackground=ACCENT_HOVER,
            activeforeground=BG, relief=tk.FLAT, cursor="hand2",
            padx=30, pady=8, command=self._usb_connect)
        self.usb_connect_btn.pack(pady=(0, 8))

        self.usb_status_var = tk.StringVar(value="")
        tk.Label(self.usb_frame, textvariable=self.usb_status_var,
                 bg=BG_CARD, fg=FG_DIM, font=("Segoe UI", 9),
                 wraplength=400, justify=tk.CENTER).pack(pady=(0, 14))

        # ── QR panel ──
        self.qr_frame = tk.Frame(self.conn_card, bg=BG_CARD)

        tk.Label(self.qr_frame,
                 text="Scan this QR code with your phone\u2019s camera",
                 bg=BG_CARD, fg=FG_LABEL, font=("Segoe UI", 9),
                 justify=tk.CENTER).pack(pady=(14, 8))

        self.qr_image_label = tk.Label(
            self.qr_frame, bg=BG_CARD, fg=FG_DIM,
            text="Generating QR code...",
            font=("Segoe UI", 10), justify=tk.CENTER)
        self.qr_image_label.pack(pady=(0, 8))

        self.qr_status_var = tk.StringVar(value="")
        tk.Label(self.qr_frame, textvariable=self.qr_status_var,
                 bg=BG_CARD, fg=FG_DIM, font=("Segoe UI", 9),
                 wraplength=400, justify=tk.CENTER).pack(pady=(0, 14))

        # ── Disconnect button (hidden until connected) ──
        self.disconnect_frame = tk.Frame(self.conn_card, bg=BG_CARD)
        self.disconnect_btn = tk.Button(
            self.disconnect_frame, text="Disconnect",
            font=("Segoe UI", 11, "bold"),
            bg=RED, fg=FG, activebackground=RED_DARK,
            activeforeground=FG, relief=tk.FLAT, cursor="hand2",
            pady=8, command=self._disconnect)
        self.disconnect_btn.pack(fill=tk.X, padx=16, pady=(12, 16))

        # ── Bottom bar ──
        bottom = tk.Frame(main, bg=BG)
        bottom.pack(side=tk.BOTTOM, fill=tk.X)

        self.status_var = tk.StringVar(value="Disconnected")
        tk.Label(bottom, textvariable=self.status_var, bg=BG, fg=FG_DIM,
                 font=("Segoe UI", 9)).pack(anchor=tk.W, pady=(0, 6))

        if not HAS_VCAM:
            tk.Label(bottom,
                     text="Install OBS Studio to enable virtual camera.",
                     bg=BG, fg=FG_DIM, font=("Segoe UI", 8)
                     ).pack(anchor=tk.W, pady=(0, 4))

        vcam_text = ("Virtual Camera" if HAS_VCAM
                     else "Virtual Camera (needs OBS)")
        self.vcam_btn = tk.Button(
            bottom, text=vcam_text, font=("Segoe UI", 10),
            bg=BG_CARD, fg=FG, activebackground="#1A2332",
            activeforeground=FG, relief=tk.FLAT, cursor="hand2",
            pady=6, state=tk.DISABLED, command=self._toggle_vcam)
        self.vcam_btn.pack(fill=tk.X)

        self._update_tab_styles()

    # ── Digit entry logic ───────────────────────────────────

    def _on_digit_key(self, event, idx):
        var = self._digit_vars[idx]
        val = var.get()

        # Paste support
        if event.state & 0x4 and event.keysym.lower() == 'v':
            try:
                pasted = self.root.clipboard_get().strip()
                digits = ''.join(c for c in pasted if c.isdigit())[:5]
                for i, d in enumerate(digits):
                    self._digit_vars[i].set(d)
                if len(digits) >= 5:
                    self._digit_entries[4].focus_set()
                return
            except Exception:
                pass

        filtered = ''.join(c for c in val if c.isdigit())
        if len(filtered) > 1:
            filtered = filtered[-1]
        if filtered != val:
            var.set(filtered)

        if filtered and idx < 4:
            self._digit_entries[idx + 1].focus_set()

        if event.keysym == 'BackSpace' and not filtered and idx > 0:
            self._digit_entries[idx - 1].focus_set()

    def _get_code(self):
        return ''.join(v.get() for v in self._digit_vars)

    def _clear_code(self):
        for v in self._digit_vars:
            v.set("")
        if self._digit_entries:
            self._digit_entries[0].focus_set()

    # ── Tab switching ───────────────────────────────────────

    def _switch_tab(self, tab):
        if self.streaming or self.connecting:
            return
        if self.active_tab == "qr" and tab != "qr":
            self._stop_qr_server()
        self.active_tab = tab
        self.wifi_frame.pack_forget()
        self.usb_frame.pack_forget()
        self.qr_frame.pack_forget()
        if tab == "wifi":
            self.wifi_frame.pack(fill=tk.X)
        elif tab == "usb":
            self.usb_frame.pack(fill=tk.X)
        elif tab == "qr":
            self.qr_frame.pack(fill=tk.X)
            self._start_qr_server()
        self._update_tab_styles()

    def _update_tab_styles(self):
        for tid, btn in self.tab_buttons.items():
            if tid == self.active_tab:
                btn.configure(bg=ACCENT, fg=BG)
            else:
                btn.configure(bg=BG_CARD, fg=FG_DIM)

    def _set_status_dot(self, color):
        self._status_dot.delete("dot")
        self._status_dot.create_oval(1, 1, 9, 9, fill=color, outline="",
                                     tags="dot")

    # ── QR code display + token-based scan ────────────────────

    def _start_qr_server(self):
        if self._qr_scanning:
            return

        if not HAS_QR:
            self.qr_image_label.configure(
                image="",
                text="QR library not found.\nUse WiFi code or USB instead.")
            self.qr_status_var.set("")
            return

        self._qr_token = secrets.token_hex(6)
        qr_data = f"lenscast-qr://{self._qr_token}"

        try:
            qr_obj = qrcode.QRCode(
                version=1, box_size=12, border=4,
                error_correction=qrcode.constants.ERROR_CORRECT_H)
            qr_obj.add_data(qr_data)
            qr_obj.make(fit=True)
            qr_img = qr_obj.make_image(
                fill_color="black", back_color="white").convert("RGB")
            qr_img = qr_img.resize((220, 220), Image.NEAREST)
            photo = ImageTk.PhotoImage(qr_img)
            self.qr_image_label.configure(image=photo, text="")
            self.qr_image_label.image = photo
        except Exception as e:
            self.qr_image_label.configure(
                image="", text=f"Failed to generate QR code.\n{e}")
            return

        self.qr_status_var.set(
            "Open LensCast on your phone \u2192 QR tab \u2192 "
            "point at this code")

        self._qr_scanning = True
        threading.Thread(target=self._qr_poll_subnet, daemon=True).start()

    def _qr_poll_subnet(self):
        try:
            s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
            s.connect(("8.8.8.8", 80))
            local_ip = s.getsockname()[0]
            s.close()
        except Exception:
            self.root.after(0, lambda: self.qr_status_var.set(
                "Cannot determine local network"))
            self._qr_scanning = False
            return

        subnet = ".".join(local_ip.split(".")[:3])
        my_octet = int(local_ip.split(".")[-1])
        token = self._qr_token

        nearby, rest = [], []
        for i in range(1, 255):
            ip = f"{subnet}.{i}"
            if ip == local_ip:
                continue
            (nearby if abs(i - my_octet) <= 20 else rest).append(ip)
        ips = nearby + rest

        while self._qr_scanning:
            match_ip = [None]
            lock = threading.Lock()

            def probe(ip):
                if match_ip[0] is not None or not self._qr_scanning:
                    return
                try:
                    url = f"http://{ip}:{PORT}/ping"
                    resp = urllib.request.urlopen(url, timeout=1.0)
                    data = json.loads(resp.read().decode("utf-8"))
                    if data.get("pc_token") == token:
                        with lock:
                            if match_ip[0] is None:
                                match_ip[0] = ip
                except Exception:
                    pass

            BATCH = 30
            for batch_start in range(0, len(ips), BATCH):
                if match_ip[0] is not None or not self._qr_scanning:
                    break
                batch = ips[batch_start:batch_start + BATCH]
                threads = []
                for ip in batch:
                    t = threading.Thread(target=probe, args=(ip,),
                                         daemon=True)
                    t.start()
                    threads.append(t)
                for t in threads:
                    t.join(timeout=3)

            if match_ip[0]:
                found_ip = match_ip[0]
                self._qr_scanning = False
                self.root.after(0, lambda: self._qr_found(found_ip))
                return

            time.sleep(2)

    def _qr_found(self, ip):
        self.qr_status_var.set(f"Phone found at {ip}! Connecting...")
        self.connecting = True
        self.status_var.set(f"Found device at {ip}, connecting...")
        self._connect_to_stream(f"http://{ip}:{PORT}/video")

    def _stop_qr_server(self):
        self._qr_scanning = False
        self._qr_token = None
        self.qr_image_label.configure(image="", text="Generating QR code...")

    # ── WiFi connection (code-based) ────────────────────────

    def _wifi_connect(self):
        code = self._get_code()
        if len(code) != 5 or not code.isdigit():
            messagebox.showwarning(
                "LensCast", "Enter the 5-digit code from your phone.")
            return

        self.connecting = True
        self.wifi_connect_btn.configure(state=tk.DISABLED)
        self.status_var.set("Scanning network for device...")

        def worker():
            try:
                s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
                s.connect(("8.8.8.8", 80))
                local_ip = s.getsockname()[0]
                s.close()
            except Exception:
                self.root.after(0, lambda: self._wifi_scan_done(
                    None, "Cannot determine local network"))
                return

            subnet = ".".join(local_ip.split(".")[:3])
            match_ip = [None]
            lock = threading.Lock()

            def probe(ip):
                if match_ip[0] is not None:
                    return
                try:
                    url = f"http://{ip}:{PORT}/ping"
                    resp = urllib.request.urlopen(url, timeout=1.0)
                    data = json.loads(resp.read().decode("utf-8"))
                    if data.get("code") == code:
                        with lock:
                            if match_ip[0] is None:
                                match_ip[0] = ip
                except Exception:
                    pass

            my_octet = int(local_ip.split(".")[-1])
            nearby, rest = [], []
            for i in range(1, 255):
                ip = f"{subnet}.{i}"
                if ip == local_ip:
                    continue
                (nearby if abs(i - my_octet) <= 20 else rest).append(ip)
            ips = nearby + rest

            BATCH = 30
            for batch_start in range(0, len(ips), BATCH):
                if match_ip[0] is not None:
                    break
                batch = ips[batch_start:batch_start + BATCH]
                threads = []
                for ip in batch:
                    t = threading.Thread(target=probe, args=(ip,),
                                         daemon=True)
                    t.start()
                    threads.append(t)
                for t in threads:
                    t.join(timeout=3)

            if match_ip[0]:
                self.root.after(0, lambda: self._wifi_scan_done(
                    match_ip[0], None))
            else:
                self.root.after(0, lambda: self._wifi_scan_done(
                    None, "No device found. Check both devices are "
                          "on the same WiFi network."))

        threading.Thread(target=worker, daemon=True).start()

    def _wifi_scan_done(self, ip, error):
        if error:
            self.connecting = False
            self.wifi_connect_btn.configure(state=tk.NORMAL)
            self.status_var.set(error)
            return
        self.status_var.set(f"Found device at {ip}, connecting...")
        self._connect_to_stream(f"http://{ip}:{PORT}/video")

    # ── USB connection (ADB-based) ──────────────────────────

    def _find_adb(self):
        found = shutil.which("adb")
        if found:
            return found

        local_app = os.environ.get("LOCALAPPDATA", "")
        if local_app:
            p = os.path.join(local_app, "Android", "Sdk",
                             "platform-tools", "adb.exe")
            if os.path.isfile(p):
                return p

        android_home = os.environ.get("ANDROID_HOME", "")
        if android_home:
            p = os.path.join(android_home, "platform-tools", "adb.exe")
            if os.path.isfile(p):
                return p

        p = r"C:\platform-tools\adb.exe"
        if os.path.isfile(p):
            return p

        return None

    def _usb_connect(self):
        self.connecting = True
        self.usb_connect_btn.configure(state=tk.DISABLED)
        self.usb_status_var.set("Searching for ADB...")
        self.status_var.set("Detecting USB connection...")

        def worker():
            adb = self._find_adb()
            if not adb:
                self.root.after(0, lambda: self._usb_failed(
                    "ADB not found",
                    "USB connection requires Android Platform Tools.\n\n"
                    "Download from:\n"
                    "developer.android.com/tools/releases/platform-tools\n\n"
                    "Extract to C:\\platform-tools"))
                return

            self.adb_path = adb
            self.root.after(0, lambda: self.usb_status_var.set(
                f"Found ADB: {os.path.basename(adb)}"))

            try:
                result = subprocess.run(
                    [adb, "devices"], capture_output=True,
                    text=True, timeout=10, shell=False)
                lines = result.stdout.strip().split("\n")
                devices = [l for l in lines[1:]
                           if l.strip() and "device" in l]
                if not devices:
                    self.root.after(0, lambda: self._usb_failed(
                        "No USB device detected",
                        "No Android device found.\n\n"
                        "Make sure:\n"
                        "1. Phone is connected via USB\n"
                        "2. USB Debugging is enabled\n"
                        "3. You authorized this computer on the phone"))
                    return
            except Exception as e:
                self.root.after(0, lambda: self._usb_failed(
                    "ADB error", f"Failed to run adb devices:\n{e}"))
                return

            self.root.after(0, lambda: self.usb_status_var.set(
                "Device found. Setting up port forwarding..."))

            try:
                subprocess.run(
                    [adb, "forward", f"tcp:{PORT}", f"tcp:{PORT}"],
                    capture_output=True, text=True,
                    timeout=10, shell=False)
            except Exception as e:
                self.root.after(0, lambda: self._usb_failed(
                    "Port forward failed", f"adb forward failed:\n{e}"))
                return

            self.root.after(0, lambda: self.usb_status_var.set(
                "Port forwarding active. Verifying connection..."))

            try:
                url = f"http://127.0.0.1:{PORT}/ping"
                resp = urllib.request.urlopen(url, timeout=3)
                data = json.loads(resp.read().decode("utf-8"))
                if data.get("name") != "LensCast":
                    self.root.after(0, lambda: self._usb_failed(
                        "Unexpected response",
                        "Device responded but does not appear to be "
                        "running LensCast."))
                    return
            except Exception:
                self.root.after(0, lambda: self._usb_failed(
                    "No response",
                    "Port forwarding succeeded but the LensCast app "
                    "on your phone is not responding.\n\n"
                    "Make sure LensCast is open and streaming."))
                return

            self.root.after(0, lambda: self._usb_verified())

        threading.Thread(target=worker, daemon=True).start()

    def _usb_verified(self):
        self.usb_status_var.set("Connected via USB!")
        self.status_var.set("USB device verified, connecting to stream...")
        self._connect_to_stream(f"http://127.0.0.1:{PORT}/video")

    def _usb_failed(self, short_msg, detail_msg):
        self.connecting = False
        self.usb_connect_btn.configure(state=tk.NORMAL)
        self.usb_status_var.set(short_msg)
        self.status_var.set(short_msg)
        messagebox.showwarning("LensCast", detail_msg)

    # ── Shared stream connection ────────────────────────────

    def _connect_to_stream(self, video_url):
        self.status_var.set("Opening stream...")

        def worker():
            cap = cv2.VideoCapture(video_url, cv2.CAP_FFMPEG)
            cap.set(cv2.CAP_PROP_BUFFERSIZE, 1)
            if not cap.isOpened():
                self.root.after(0, lambda: self._connect_failed(
                    "Connection refused — is the phone streaming?"))
                return

            ret, frame = cap.read()
            if not ret:
                cap.release()
                self.root.after(0, lambda: self._connect_failed(
                    "No frames received"))
                return

            h, w = frame.shape[:2]
            self.frame_w, self.frame_h = w, h
            self.cap = cap
            self.streaming = True
            self.root.after(0, lambda: self._connect_ok(w, h))

        threading.Thread(target=worker, daemon=True).start()

    def _connect_ok(self, w, h):
        self.connecting = False
        self._stop_qr_server()

        self.wifi_frame.pack_forget()
        self.usb_frame.pack_forget()
        self.qr_frame.pack_forget()

        for btn in self.tab_buttons.values():
            btn.configure(state=tk.DISABLED)

        self.disconnect_frame.pack(fill=tk.X)

        self.vcam_btn.configure(
            state=tk.NORMAL if HAS_VCAM else tk.DISABLED)
        self.status_var.set(f"Connected \u2014 {w}\u00d7{h}")
        self._set_status_dot(GREEN)
        self._start_frame_reader()

    def _connect_failed(self, reason):
        self.connecting = False
        self.wifi_connect_btn.configure(state=tk.NORMAL)
        self.usb_connect_btn.configure(state=tk.NORMAL)
        self.status_var.set(f"Failed: {reason}")

    def _disconnect(self):
        self.streaming = False
        # Wait for reader thread to exit before releasing resources
        if self._reader_thread and self._reader_thread.is_alive():
            self._reader_thread.join(timeout=2)
        self._reader_thread = None
        if self.vcam_active:
            self._toggle_vcam()
        if self.cap:
            self.cap.release()
            self.cap = None

        if self.adb_path and self.active_tab == "usb":
            try:
                subprocess.run(
                    [self.adb_path, "forward", "--remove",
                     f"tcp:{PORT}"],
                    capture_output=True, timeout=5, shell=False)
            except Exception:
                pass

        self.disconnect_frame.pack_forget()

        for btn in self.tab_buttons.values():
            btn.configure(state=tk.NORMAL)

        if self.active_tab == "wifi":
            self.wifi_frame.pack(fill=tk.X)
            self.wifi_connect_btn.configure(state=tk.NORMAL)
            self._clear_code()
        elif self.active_tab == "usb":
            self.usb_frame.pack(fill=tk.X)
            self.usb_connect_btn.configure(state=tk.NORMAL)
            self.usb_status_var.set("")
        elif self.active_tab == "qr":
            self.qr_frame.pack(fill=tk.X)
            self._start_qr_server()

        self.vcam_btn.configure(state=tk.DISABLED)
        self.preview_label.configure(
            image="",
            text="No stream\n\nOpen LensCast on your phone,\n"
                 "tap Start Streaming, then connect here.")
        self.status_var.set("Disconnected")
        self._set_status_dot(FG_DIM)

    # ── Virtual camera ──────────────────────────────────────

    def _toggle_vcam(self):
        if self.vcam_active:
            self.vcam_active = False
            if self.vcam:
                try:
                    self.vcam.close()
                except Exception:
                    pass
                self.vcam = None
            self.vcam_btn.configure(text="Virtual Camera")
            self.status_var.set(
                f"Connected \u2014 {self.frame_w}\u00d7{self.frame_h}")
        else:
            if not HAS_VCAM:
                messagebox.showinfo(
                    "LensCast",
                    "Install OBS Studio to enable virtual camera.\n\n"
                    "OBS adds a virtual camera that LensCast can use\n"
                    "to make your phone show up in Zoom, Teams, etc.")
                return
            try:
                self.vcam = pyvirtualcam.Camera(
                    width=self.frame_w, height=self.frame_h,
                    fps=30, fmt=pyvirtualcam.PixelFormat.BGR)
                self.vcam_active = True
                self.vcam_btn.configure(text="Stop Virtual Cam")
                self.status_var.set(
                    f"Virtual camera active \u2014 {self.vcam.device}")
            except Exception as e:
                messagebox.showerror(
                    "LensCast",
                    f"Cannot create virtual camera.\n\n"
                    f"Make sure OBS Studio is installed.\n\n"
                    f"Error: {e}")

    # ── Frame loop ──────────────────────────────────────────

    def _start_frame_reader(self):
        def reader():
            cap = self.cap
            fail_count = 0
            while self.streaming and cap:
                ret, frame = cap.read()
                if not ret:
                    fail_count += 1
                    if fail_count >= 30:
                        # Phone disconnected — trigger auto-disconnect
                        self.root.after(0, self._stream_lost)
                        return
                    time.sleep(0.05)
                    continue
                fail_count = 0

                if self.vcam_active and self.vcam:
                    try:
                        self.vcam.send(frame)
                    except Exception:
                        pass

                rgb = cv2.cvtColor(frame, cv2.COLOR_BGR2RGB)
                rgb = cv2.resize(rgb, (476, 280),
                                 interpolation=cv2.INTER_AREA)
                with self._frame_lock:
                    self._latest_frame = rgb

        t = threading.Thread(target=reader, daemon=True)
        t.start()
        self._reader_thread = t
        self._update_preview()

    def _stream_lost(self):
        """Called when the phone stream drops unexpectedly."""
        if not self.streaming:
            return
        self.status_var.set("Connection lost — phone disconnected")
        self._set_status_dot(RED)
        self._disconnect()

    def _update_preview(self):
        if not self.streaming:
            return
        with self._frame_lock:
            frame = self._latest_frame
            self._latest_frame = None
        if frame is not None:
            img = Image.fromarray(frame)
            photo = ImageTk.PhotoImage(img)
            self.preview_label.configure(image=photo, text="")
            self.preview_label.image = photo
        if self.streaming:
            self.root.after(33, self._update_preview)

    # ── Lifecycle ───────────────────────────────────────────

    def _on_close(self):
        self.streaming = False
        self._stop_qr_server()
        if self._reader_thread and self._reader_thread.is_alive():
            self._reader_thread.join(timeout=2)
        if self.vcam:
            try:
                self.vcam.close()
            except Exception:
                pass
        if self.cap:
            self.cap.release()
        if self.adb_path:
            try:
                subprocess.run(
                    [self.adb_path, "forward", "--remove",
                     f"tcp:{PORT}"],
                    capture_output=True, timeout=3, shell=False)
            except Exception:
                pass
        self.root.destroy()

    def run(self):
        self.root.mainloop()


if __name__ == "__main__":
    app = LensCastApp()
    app.run()
