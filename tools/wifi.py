import tkinter as tk
from tkinter import ttk
from usb import open_board
import time

root=tk.Tk()
root.title("FossibotMonitor · ESP32")
root.resizable(False,False)
frame=ttk.Frame(root,padding=22)
frame.grid()
ttk.Label(frame,text="Домашній Wi-Fi · 2,4 ГГц",font=("Segoe UI",15,"bold")).grid(sticky="w")
ttk.Label(frame,text="Дані надійдуть через USB на ESP32 і збережуться на платі.\nПароль у чат не надсилається.").grid(sticky="w",pady=10)
ttk.Label(frame,text="Назва мережі (SSID)").grid(sticky="w")
ssid=ttk.Entry(frame,width=44)
ssid.grid(sticky="ew",pady=5)
ttk.Label(frame,text="Пароль").grid(sticky="w")
password=ttk.Entry(frame,show="●",width=44)
password.grid(sticky="ew",pady=5)
info=ttk.Label(frame,text="")
info.grid(sticky="w")
def save(*_):
    s=ssid.get().encode()
    p=password.get().encode()
    if not (1<=len(s)<=32 and 8<=len(p)<=63) or any(x in s+p for x in (b"\n",b"\r",b"\t")):
        info.config(text="Перевірте назву та пароль (8–63 байти).")
        return
    try:
        with open_board() as port:
            time.sleep(1.3)
            port.reset_input_buffer()
            port.write(b"status\n")
            end=time.monotonic()+10
            while time.monotonic()<end:
                if b'"last_update_seconds"' in port.readline():break
            else:
                raise RuntimeError()
            port.write(b"wifi "+s+b"\t"+p+b"\n")
            end=time.monotonic()+3
            while time.monotonic()<end:
                if b"WiFi saved" in port.readline():
                    print("WiFi settings accepted",flush=True)
                    root.destroy()
                    return
            raise RuntimeError()
    except Exception:
        info.config(text="Не бачу FossibotMonitor через USB. Повторіть спробу.")
ttk.Button(frame,text="Передати на ESP32",command=save).grid(sticky="ew",pady=6)
root.bind("<Return>",save)
root.attributes("-topmost", True)
root.after(1500,lambda:root.attributes("-topmost",False))
ssid.focus()
root.mainloop()
