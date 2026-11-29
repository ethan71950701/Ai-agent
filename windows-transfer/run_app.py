"""打包用的入口（PyInstaller 要從這裡開始，才能正確處理套件內的 import）。

另外有兩個給 CI 冒煙測試用的參數（不開視窗）：
  --selftest <檔>          載入主要模組，成功就在 <檔> 寫入 ok
  --selftest-respawn <檔>  像「更新後重新啟動」那樣開一個新的自己（--selftest），然後馬上結束
"""
import sys


def _selftest(out):
    import multiprocessing, socket, ssl, select, tkinter  # noqa: E401,F401
    import certifi, cryptography  # noqa: F401
    from phoneai_transfer import app  # noqa: F401
    with open(out, "w", encoding="utf-8") as f:
        f.write("ok")


def _respawn(out):
    import subprocess
    from phoneai_transfer import updater
    subprocess.Popen([sys.executable, "--selftest", out], close_fds=True, env=updater.child_env())


if __name__ == "__main__":
    if len(sys.argv) == 3 and sys.argv[1] == "--selftest":
        _selftest(sys.argv[2])
    elif len(sys.argv) == 3 and sys.argv[1] == "--selftest-respawn":
        _respawn(sys.argv[2])
    else:
        from phoneai_transfer.app import main
        main()
