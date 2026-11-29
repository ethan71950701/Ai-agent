"""開機自動啟動：寫在目前使用者的「執行」登錄檔項目（不需要系統管理員權限）。只有打包後的 exe 才有意義。
Windows 在「登入之後」才會執行這個項目（不是開機、還沒登入時）；使用者也可以在「工作管理員 → 啟動應用程式」把它停用，
停用的紀錄在 StartupApproved\\Run，這裡也要看（只看 Run 項目在不在，會誤以為有開）。"""
import os
import sys

RUN_KEY = r"Software\Microsoft\Windows\CurrentVersion\Run"
APPROVED_KEY = r"Software\Microsoft\Windows\CurrentVersion\Explorer\StartupApproved\Run"
NAME = "PhoneAI互傳"
ENABLED_BYTES = b"\x02\x00\x00\x00" + b"\x00" * 8   # 「啟動應用程式」裡顯示為「已啟用」的值


def supported():
    return os.name == "nt" and getattr(sys, "frozen", False)


def desired_command():
    """要寫進開機項目的命令：目前這個 exe，加 --tray（啟動後直接縮到右下角）。"""
    return f'"{sys.executable}" --tray'


def approved(value):
    """StartupApproved 的值代表「啟用」嗎：沒有值＝啟用；第一個位元組是偶數（02、06）＝啟用，奇數（03、07）＝被使用者停用。"""
    if not value:
        return True
    return (value[0] & 1) == 0


def _read_run():
    import winreg
    try:
        with winreg.OpenKey(winreg.HKEY_CURRENT_USER, RUN_KEY) as k:
            return winreg.QueryValueEx(k, NAME)[0]
    except OSError:
        return None


def _read_approved():
    import winreg
    try:
        with winreg.OpenKey(winreg.HKEY_CURRENT_USER, APPROVED_KEY) as k:
            return winreg.QueryValueEx(k, NAME)[0]
    except OSError:
        return None


def is_enabled():
    """開機真的會自己啟動：有項目、而且沒有被「啟動應用程式」停用。"""
    if not supported():
        return False
    return _read_run() is not None and approved(_read_approved())


def set_enabled(on):
    """開：登錄成「開機執行 --tray」，並把「被停用」的標記清掉（不然項目在、Windows 卻不執行）；關：移除。"""
    if not supported():
        return
    import winreg
    with winreg.OpenKey(winreg.HKEY_CURRENT_USER, RUN_KEY, 0, winreg.KEY_SET_VALUE) as k:
        if on:
            winreg.SetValueEx(k, NAME, 0, winreg.REG_SZ, desired_command())
        else:
            try:
                winreg.DeleteValue(k, NAME)
            except OSError:
                pass
    if on:
        try:
            with winreg.CreateKey(winreg.HKEY_CURRENT_USER, APPROVED_KEY) as k:
                winreg.SetValueEx(k, NAME, 0, winreg.REG_BINARY, ENABLED_BYTES)
        except OSError:
            pass


def heal():
    """啟動時順手修：有開機項目、但指到別的位置（exe 被搬走、換資料夾）就改成現在這個，不然開機什麼都不會發生。"""
    if not supported():
        return
    cur = _read_run()
    if cur is not None and cur != desired_command():
        set_enabled(True)
