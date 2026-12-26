"""Align ORT Java JNI version requirement with Sherpa's packaged runtime."""
import pathlib, struct, sys
def elf_hash(s):
    h = 0
    for c in s:
        h = (h << 4) + c
        g = h & 0xf0000000
        if g: h ^= g >> 24
        h &= ~g
    return h
old, new = b"VERS_1.27.0", b"VERS_1.27.1"
for path in pathlib.Path(sys.argv[1]).rglob("libonnxruntime4j_jni.so"):
    b = bytearray(path.read_bytes())
    assert b[:4] == b"\x7fELF" and b[5] == 1
    is64 = b[4] == 2
    if is64:
        shoff = struct.unpack_from("<Q", b, 40)[0]
        entsize, count = struct.unpack_from("<HH", b, 58)
        fmt = "<IIQQQQIIQQ"
    else:
        shoff = struct.unpack_from("<I", b, 32)[0]
        entsize, count = struct.unpack_from("<HH", b, 46)
        fmt = "<IIIIIIIIII"
    sections = [struct.unpack_from(fmt, b, shoff+i*entsize) for i in range(count)]
    patched = 0
    for sec in sections:
        if sec[1] != 0x6ffffffe: continue
        strings = sections[sec[6]][4]
        pos, end = sec[4], sec[4]+sec[5]
        while pos < end:
            ver, cnt, file, aux, nxt = struct.unpack_from("<HHIII", b, pos)
            a = pos + aux
            for _ in range(cnt):
                h, flags, other, name, anext = struct.unpack_from("<IHHII", b, a)
                n = strings + name
                if b[n:n+len(old)+1] == old+b"\0":
                    assert h == elf_hash(old)
                    b[n:n+len(old)] = new
                    struct.pack_into("<I", b, a, elf_hash(new))
                    patched += 1
                if not anext: break
                a += anext
            if not nxt: break
            pos += nxt
    assert patched == 1, (str(path), patched)
    path.write_bytes(b)
    print("Aligned JNI version:", path)
