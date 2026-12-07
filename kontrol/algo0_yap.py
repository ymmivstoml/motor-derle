"""Test dosyasi: altyazi izine ACIKCA "ContentCompAlgo = 0" yazilmis MKV uretir.

mkvmerge zlib sikistirmada algoritmayi yazmiyor (0 varsayilan oldugu icin). Dexter
dosyalarindaki gibi acikca yazilmis hali icin: Tracks icindeki altyazi izinin
ContentCompression elemanina "42 54 81 00" eklenir. Buyuyen boyut, Tracks'tan once ya
da sonra gelen bir Void (EC) elemanindan dusulur; boylece Cluster'larin yeri degismez.

Kullanim: python3 algo0_yap.py girdi.mkv cikti.mkv
"""

import sys

SEGMENT = 0x18538067
TRACKS = 0x1654AE6B
TRACK_ENTRY = 0xAE
CODEC_ID = 0x86
CONTENT_ENCODINGS = 0x6D80
CONTENT_ENCODING = 0x6240
CONTENT_COMPRESSION = 0x5034
VOID = 0xEC
CLUSTER = 0x1F43B675
MASTERS = {TRACKS, TRACK_ENTRY, CONTENT_ENCODINGS, CONTENT_ENCODING, CONTENT_COMPRESSION}


def read_id(b, p):
    first = b[p]
    length = 1
    mask = 0x80
    while not first & mask:
        mask >>= 1
        length += 1
    return int.from_bytes(b[p:p + length], "big"), p + length


def read_size(b, p):
    first = b[p]
    length = 1
    mask = 0x80
    while not first & mask:
        mask >>= 1
        length += 1
    value = first & (mask - 1)
    for i in range(1, length):
        value = (value << 8) | b[p + i]
    return value, p + length, length


def enc_id(i):
    return i.to_bytes((i.bit_length() + 7) // 8, "big")


def enc_size(value, length=None):
    if length is None:
        length = 1
        while value >= (1 << (7 * length)) - 1:
            length += 1
    marker = 1 << (7 * length)
    return (marker | value).to_bytes(length, "big")


def parse(b, start, end):
    out = []
    p = start
    while p < end:
        eid, q = read_id(b, p)
        size, data, _ = read_size(b, q)
        out.append((eid, data, data + size, p))
        p = data + size
    return out


def build(b, eid, data, data_end, ctx):
    """Elemani yeniden yaz; gerekirse altyazi izine algoritmayi ekle."""
    if eid not in MASTERS:
        return enc_id(eid) + enc_size(data_end - data) + bytes(b[data:data_end])
    children = parse(b, data, data_end)
    if eid == TRACK_ENTRY:
        ctx = dict(ctx)
        for cid, cd, ce, _ in children:
            if cid == CODEC_ID:
                ctx["codec"] = bytes(b[cd:ce]).decode("ascii", "replace")
    body = b"".join(build(b, cid, cd, ce, ctx) for cid, cd, ce, _ in children)
    if eid == CONTENT_COMPRESSION and ctx.get("codec", "").startswith("S_"):
        body += bytes([0x42, 0x54, 0x81, 0x00])
        ctx["added"] = True
        print("eklendi: ContentCompAlgo=0, iz kodegi", ctx["codec"])
    return enc_id(eid) + enc_size(len(body)) + body


def main(src, dst):
    b = bytearray(open(src, "rb").read())
    top = parse(b, 0, len(b))
    seg = next(e for e in top if e[0] == SEGMENT)
    children = parse(b, seg[1], seg[2])
    tracks = next(e for e in children if e[0] == TRACKS)
    voids = [e for e in children if e[0] == VOID]
    clusters = [e for e in children if e[0] == CLUSTER]
    first_cluster = clusters[0][3]
    void = next(v for v in voids if v[3] < first_cluster)
    old_tracks = bytes(b[tracks[3]:tracks[2]])
    new_tracks = build(b, TRACKS, tracks[1], tracks[2], {})
    delta = len(new_tracks) - len(old_tracks)
    print("Tracks buyudu:", delta, "bayt; Void boyu:", void[2] - void[3])
    _, _, void_size_len = read_size(b, void[3] + 1)
    void_total = void[2] - void[3]
    new_void_data = void_total - delta - 1 - void_size_len
    if new_void_data < 0:
        sys.exit("Void yeterince buyuk degil")
    new_void = bytes([VOID]) + enc_size(new_void_data, void_size_len) + bytes(new_void_data)
    pieces = {tracks[3]: (tracks[2], new_tracks), void[3]: (void[2], new_void)}
    out = bytearray()
    p = 0
    for start in sorted(pieces):
        end, data = pieces[start]
        out += b[p:start]
        out += data
        p = end
    out += b[p:]
    assert len(out) == len(b), (len(out), len(b))
    open(dst, "wb").write(out)
    print("yazildi:", dst)


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
