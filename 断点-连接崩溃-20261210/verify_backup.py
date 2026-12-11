# -*- coding: utf-8 -*-
"""验证：把 patch_stack_probe.py 的三处插入应用到 net_ota.cpp.head，
结果应与 live(net_ota.cpp.probed) 字节一致。"""
import io, hashlib, os, shutil, sys, importlib.util

D = r"E:\esp32s3_car_fw_v1.6\断点-连接崩溃-20261210"
head = os.path.join(D, "net_ota.cpp.head")
probed = os.path.join(D, "net_ota.cpp.probed")
work = os.path.join(os.environ["TEMP"], "net_ota_verify.cpp")

shutil.copyfile(head, work)

# 复用探针脚本逻辑：把目标路径临时指向 work
spec = importlib.util.spec_from_file_location("psp", os.path.join(D, "patch_stack_probe.py"))
src_text = io.open(os.path.join(D, "patch_stack_probe.py"), "r", encoding="utf-8").read()
src_text = src_text.replace('P = r"' + r"E:\esp32s3_car_fw_v1.6\esp32s3_car_fw\src\net_ota.cpp" + '"',
                            'P = r"%s"' % work)
ns = {"__name__": "psp"}
exec(compile(src_text, "psp", "exec"), ns)

def h(p):
    return hashlib.sha256(io.open(p, "rb").read()).hexdigest().upper()

a, b = h(work), h(probed)
print("rebuilt =", a)
print("probed  =", b)
print("MATCH" if a == b else "MISMATCH")
sys.exit(0 if a == b else 1)
