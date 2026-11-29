"""電腦版核心流程（不需要 tkinter）：兩台 Python 服務之間配對、傳檔、停止。"""
import os
import shutil
import socket
import sys
import tempfile
import threading
import time
import unittest
from unittest import mock

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))

from phoneai_transfer import net  # noqa: E402
from phoneai_transfer.service import Service, Stopped  # noqa: E402
from phoneai_transfer.store import Store  # noqa: E402


def free_port():
    s = socket.socket()
    s.bind(("127.0.0.1", 0))
    p = s.getsockname()[1]
    s.close()
    return p


class Pc:
    """一台模擬電腦：自己的設定資料夾、自己的伺服器（埠隨機，不用 47321）。"""

    def __init__(self, folder, name):
        self.store = Store(folder, inbox=os.path.join(folder, "inbox"))
        self.store.set_name(name)
        self.svc = Service(self.store)
        self.port = free_port()
        self.svc.server.start(self.port)
        self.svc.open_pairing(60)

    def close(self):
        self.svc.server.stop()


class ServiceFlow(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.mkdtemp()
        self.a = Pc(os.path.join(self.tmp, "a"), "電腦A")
        self.b = Pc(os.path.join(self.tmp, "b"), "電腦B")
        self.share = os.path.join(self.tmp, "share")
        os.makedirs(self.share)
        self.payload = os.path.join(self.share, "data.bin")
        with open(self.payload, "wb") as f:
            f.write(os.urandom(300 * 1024))

    def tearDown(self):
        self.a.close()
        self.b.close()
        shutil.rmtree(self.tmp, ignore_errors=True)

    def _pair(self):
        """B 發起配對，A 的使用者按相符：兩邊都要存下對方。"""
        offer = net.pair_start("127.0.0.1", self.a.port, self.b.store.my_id(), self.b.store.my_name())
        self.assertEqual(6, len(offer.sas))
        # A 收到配對請求（模擬使用者按相符）
        for _ in range(50):
            if self.a.svc.pending:
                break
            time.sleep(0.05)
        self.assertIsNotNone(self.a.svc.pending)
        self.assertEqual(offer.sas, self.a.svc.pending["sas"])   # 兩邊確認碼一樣
        self.a.svc.finish_pair(True)
        ok = self.b.svc.confirm_outgoing(offer, "127.0.0.1", self.a.port)
        self.assertTrue(ok)
        self.assertEqual("電腦A", self.b.store.peer(self.a.store.my_id())["name"])
        self.assertEqual("電腦B", self.a.store.peer(self.b.store.my_id())["name"])

    def test_pair_then_transfer_both_ways(self):
        self._pair()
        c = net.Client("127.0.0.1", self.a.port, self.b.store.my_id(), self.b.store.my_name(),
                       self.b.store.key_of(self.a.store.my_id()))
        self.assertEqual("電腦A", c.ping())
        dest = os.path.join(self.tmp, "got.bin")
        self.assertEqual(os.path.getsize(self.payload), c.download(self.payload, dest))
        with open(dest, "rb") as x, open(self.payload, "rb") as y:
            self.assertEqual(y.read(), x.read())
        # 反向：B 傳給 A，A 的收件匣要有檔案
        saved = c.put(self.payload)
        self.assertEqual("data.bin", saved)
        self.assertTrue(os.path.exists(os.path.join(self.a.store.inbox(), "data.bin")))

    def test_unpaired_device_is_refused(self):
        c = net.Client("127.0.0.1", self.a.port, "stranger", "X", os.urandom(32))
        with self.assertRaises(IOError):
            c.ping()

    def test_clock_skew_is_reported(self):
        """時鐘差太多：回應告訴對方差幾秒，電腦版的記錄也寫明原因（不是只有一個 401）。"""
        self._pair()
        c = net.Client("127.0.0.1", self.a.port, self.b.store.my_id(), self.b.store.my_name(),
                       self.b.store.key_of(self.a.store.my_id()))
        orig = net.Client._head

        def skewed_head(client, method, target):   # 只有客戶端的時間快 10 分鐘，伺服器的時間照舊
            real = time.time
            time.time = lambda: real() + 600
            try:
                return orig(client, method, target)
            finally:
                time.time = real
        with mock.patch.object(net.Client, "_head", skewed_head):
            with self.assertRaises(IOError) as cm:
                c.ping()
        self.assertIn("clocks differ", str(cm.exception))
        self.assertTrue(any("時鐘差" in l for l in self.a.store.recent(50)))

    def test_unknown_device_reason_is_only_in_the_log(self):
        c = net.Client("127.0.0.1", self.a.port, "stranger", "X", os.urandom(32))
        with self.assertRaises(IOError) as cm:
            c.ping()
        self.assertNotIn("不認得", str(cm.exception))
        self.assertTrue(any("不認得" in l for l in self.a.store.recent(50)))

    def test_stop_deletes_partial_download(self):
        self._pair()
        c = net.Client("127.0.0.1", self.a.port, self.b.store.my_id(), self.b.store.my_name(),
                       self.b.store.key_of(self.a.store.my_id()))
        dest = os.path.join(self.tmp, "stopped.bin")
        calls = []

        def progress(done, total):
            calls.append(done)
            if len(calls) == 2:
                raise Stopped()          # 模擬使用者按了停止
        with self.assertRaises(Stopped):
            c.download(self.payload, dest, progress)
        self.assertFalse(os.path.exists(dest))
        self.assertFalse(os.path.exists(dest + ".part"))

    def test_tailscale_address_is_allowed(self):
        self.assertTrue(net._allowed("100.81.45.68"))     # Tailscale
        self.assertTrue(net._allowed("192.168.1.10"))     # 區網
        self.assertFalse(net._allowed("8.8.8.8"))         # 一般的外網位址不接受

    def test_listing_pages_and_old_style(self):
        from phoneai_transfer import net
        d = os.path.join(self.tmp, "many")
        os.makedirs(os.path.join(d, "zdir"))
        for i in range(25):
            with open(os.path.join(d, f"f{i:02d}.txt"), "wb") as f:
                f.write(b"x" * i)
        old = net._listing(d)   # 沒有分頁：一次全部，沒有「#」那行
        self.assertEqual(26, len(old.strip().split("\n")))
        self.assertNotIn("#\t", old)
        p1 = net._listing(d, 0, 10)
        lines = p1.strip().split("\n")
        self.assertEqual("#\t26", lines[-1])
        self.assertEqual(10, len(lines) - 1)
        self.assertTrue(lines[0].startswith("D\t"))   # 資料夾在前
        got = []
        for off in (0, 10, 20):
            part = net._listing(d, off, 10).strip().split("\n")
            self.assertEqual("#\t26", part[-1])
            got += part[:-1]
        self.assertEqual(old.strip().split("\n"), got)   # 分頁拼起來跟一次回完整份一樣
        self.assertEqual("#\t26\n", net._listing(d, 100, 10))   # 超過範圍：沒有項目，只有總數

    def test_startup_approved_and_command(self):
        from phoneai_transfer import startup
        self.assertTrue(startup.approved(None))
        self.assertTrue(startup.approved(b"\x02\x00\x00\x00" + b"\x00" * 8))
        self.assertTrue(startup.approved(b"\x06\x00\x00\x00"))
        self.assertFalse(startup.approved(b"\x03\x00\x00\x00" + b"\x01" * 8))   # 被使用者在「啟動應用程式」停用
        self.assertFalse(startup.approved(b"\x07\x00\x00\x00"))
        self.assertEqual(12, len(startup.ENABLED_BYTES))
        self.assertTrue(startup.desired_command().endswith(" --tray"))
        self.assertFalse(startup.supported())   # 不是打包的 Windows exe：什麼都不碰
        startup.heal()
        startup.set_enabled(True)

    def test_autostart_default_flag_is_remembered(self):
        s = Store(os.path.join(self.tmp, "af"), inbox=os.path.join(self.tmp, "af", "inbox"))
        self.assertFalse(s.autostart_default_done())
        s.set_autostart_default_done()
        self.assertTrue(Store(os.path.join(self.tmp, "af"), inbox=os.path.join(self.tmp, "af", "inbox")).autostart_default_done())

    def test_store_peers_and_log(self):
        s = Store(os.path.join(self.tmp, "s"), inbox=os.path.join(self.tmp, "s", "inbox"))
        s.add_peer("p1", "手機", os.urandom(32))
        self.assertEqual("手機", s.peer("p1")["name"])
        s.update_peer_name("p1", "新名字")
        self.assertEqual("新名字", s.peer("p1")["name"])
        s.remove_peer("p1")
        self.assertIsNone(s.peer("p1"))
        s.log("測試記錄")
        self.assertIn("測試記錄", s.recent()[0])


if __name__ == "__main__":
    unittest.main()
