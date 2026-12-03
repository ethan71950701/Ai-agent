"""只允許一個互傳程式同時執行（Windows：具名 Mutex）。

再開一次時，不要再起一個伺服器（會因連接埠被占用而報錯，系統匣還多出一個圖示），
而是通知已經在執行的那個「把視窗叫出來」，然後自己結束。
"""
import os
import threading

_MUTEX = "Local\\PhoneAI_Transfer_Single"
_EVENT = "Local\\PhoneAI_Transfer_Show"
ERROR_ALREADY_EXISTS = 183

_mutex = None
_event = None


def _k32():
    import ctypes
    from ctypes import wintypes
    k = ctypes.WinDLL("kernel32", use_last_error=True)
    k.CreateMutexW.restype = wintypes.HANDLE
    k.CreateMutexW.argtypes = [wintypes.LPVOID, wintypes.BOOL, wintypes.LPCWSTR]
    k.CreateEventW.restype = wintypes.HANDLE
    k.CreateEventW.argtypes = [wintypes.LPVOID, wintypes.BOOL, wintypes.BOOL, wintypes.LPCWSTR]
    k.SetEvent.argtypes = [wintypes.HANDLE]
    k.WaitForSingleObject.argtypes = [wintypes.HANDLE, wintypes.DWORD]
    k.CloseHandle.argtypes = [wintypes.HANDLE]
    return k


def acquire():
    """第一個執行的回傳 True；已經有別的在執行就通知它顯示視窗並回傳 False。非 Windows 一律 True。"""
    global _mutex, _event
    if os.name != "nt":
        return True
    try:
        import ctypes
        k = _k32()
        _event = k.CreateEventW(None, False, False, _EVENT)
        _mutex = k.CreateMutexW(None, True, _MUTEX)
        if ctypes.get_last_error() == ERROR_ALREADY_EXISTS:
            if _event:
                k.SetEvent(_event)
            return False
    except Exception:
        return True   # 防呆機制本身出錯就別擋使用者
    return True


def release():
    """更新重新啟動前先放掉，新的程式才拿得到。"""
    global _mutex
    if os.name == "nt" and _mutex:
        try:
            _k32().CloseHandle(_mutex)
        except Exception:
            pass
        _mutex = None


def watch(on_show):
    """在背景等「再開一次」的通知，收到就呼叫 on_show()（要自己切回 UI 執行緒）。"""
    if os.name != "nt" or not _event:
        return
    ev = _event

    def loop():
        k = _k32()
        while True:
            if k.WaitForSingleObject(ev, 0xFFFFFFFF) == 0:
                try:
                    on_show()
                except Exception:
                    pass
            else:
                return
    threading.Thread(target=loop, daemon=True).start()
