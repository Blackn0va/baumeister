"""Wie viel eines GGUF sind Experten, Eingabe-Tabellen und Rest? – gemessen aus dem Dateikopf, ohne die Datei zu laden.

Liefert expert_bytes und host_bytes für deps.lock.json → models (MoE, seit 2026-12-07 Qwen4 35B-A3B). Der Kopf
reicht: Tensorgröße = Abstand der Offsets, der letzte Tensor reicht bis zum Dateiende (Größe aus der Hub-API).

Kopf holen (30 MB genügen für Qwen4, Tokenizer-Listen eingeschlossen):
    curl -sL -r 0-30000000 -o kopf.bin https://huggingface.co/<repo>/resolve/<commit>/<datei>.gguf
Aufruf: python -I gguf_anteile.py kopf.bin <Dateigröße in Byte>
"""
import re
import struct
import sys

b = open(sys.argv[1], "rb").read()
file_size = int(sys.argv[2])
o = 0


def rd(fmt):
    global o
    v = struct.unpack_from("<" + fmt, b, o)
    o += struct.calcsize("<" + fmt)
    return v[0]


def rstr():
    n = rd("Q")
    global o
    s = b[o:o + n].decode("utf-8", "replace")
    o += n
    return s


SC = {0: "B", 1: "b", 2: "H", 3: "h", 4: "I", 5: "i", 6: "f", 7: "?", 10: "Q", 11: "q", 12: "d"}


def skip(t):
    if t in SC:
        rd(SC[t])
    elif t == 8:
        rstr()
    elif t == 9:
        et = rd("I")
        for _ in range(rd("Q")):
            skip(et)
    else:
        raise ValueError(t)


o = 4
rd("I")
nt = rd("Q")
nkv = rd("Q")
align = 32
for _ in range(nkv):
    k = rstr()
    t = rd("I")
    if k == "general.alignment":
        align = rd("I")
    else:
        skip(t)
tens = []
for _ in range(nt):
    name = rstr()
    nd = rd("I")
    [rd("Q") for _ in range(nd)]
    rd("I")
    tens.append((name, rd("Q")))
data0 = (o + align - 1) // align * align
order = sorted(tens, key=lambda x: x[1])
size = {}
for i, (n, off) in enumerate(order):
    end = order[i + 1][1] if i + 1 < len(order) else file_size - data0
    size[n] = end - off
G = {
    "experten": re.compile(r"\.ffn_(up|down|gate)_exps\."),
    "ple_tabelle": re.compile(r"^per_layer_token_embd\."),
    "token_embd": re.compile(r"^token_embd\."),
    "nextn(MTP)": re.compile(r"\.nextn\."),
}
sums = {k: 0 for k in G}
rest = 0
for n, s in size.items():
    for k, r in G.items():
        if r.search(n):
            sums[k] += s
            break
    else:
        rest += s
for k, v in sums.items():
    print(f"{k:14} {v:>14,} B  {v / 2**30:6.2f} GiB")
print(f"{'rest(GPU)':14} {rest:>14,} B  {rest / 2**30:6.2f} GiB")
print(f"{'kopf':14} {data0:>14,} B")
