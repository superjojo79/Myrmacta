"""Génère deposit.wasm, l'overlay de test qui dépose deux pièces puis rend {"ok":true}.

Reconstruction (Python 3, sans dépendance) :

    python -I src/test/overlay-fixtures/deposit/build.py

Le binaire produit est versionné dans src/test/resources/overlay/deposit.wasm pour que la CI n'ait pas besoin d'un
outillage WebAssembly. Le module ignore son entrée, alloue au-delà de 1024 et lit ses données statiques à partir de
2048 : il n'importe que env.put et exporte memory, alloc, dealloc et process (TODO §200, D-OVERLAY-PIECES).
"""
from pathlib import Path

HERE = Path(__file__).resolve()
OUT = HERE.parents[2] / "resources" / "overlay" / "deposit.wasm"

DATA_BASE = 2048
ALLOC_BASE = 1024


def uleb(n: int) -> bytes:
    out = bytearray()
    while True:
        b = n & 0x7F
        n >>= 7
        if n:
            out.append(b | 0x80)
        else:
            out.append(b)
            return bytes(out)


def sleb(n: int) -> bytes:
    out = bytearray()
    while True:
        b = n & 0x7F
        n >>= 7
        if (n == 0 and not (b & 0x40)) or (n == -1 and (b & 0x40)):
            out.append(b)
            return bytes(out)
        out.append(b | 0x80)


def vec(items: list[bytes]) -> bytes:
    return uleb(len(items)) + b"".join(items)


def string(text: str) -> bytes:
    raw = text.encode("utf-8")
    return uleb(len(raw)) + raw


def section(section_id: int, payload: bytes) -> bytes:
    return bytes([section_id]) + uleb(len(payload)) + payload


def i32_const(n: int) -> bytes:
    return b"\x41" + sleb(n)


def body(locals_decl: bytes, code: bytes) -> bytes:
    content = uleb(0) + locals_decl + code + b"\x0b"
    return uleb(len(content)) + content


def build() -> bytes:
    pieces = [
        ("text/note.txt", b"bonjour"),
        ("data.json", b'{"ok":true}'),
    ]
    result = b'{"ok":true}'
    blob = bytearray()
    spans = []
    for name, content in pieces:
        name_raw = name.encode("utf-8")
        spans.append((DATA_BASE + len(blob), len(name_raw)))
        blob += name_raw
        data_span = (DATA_BASE + len(blob), len(content))
        blob += content
        spans[-1] += data_span
    result_ptr = DATA_BASE + len(blob)
    blob += result

    types = vec([
        b"\x60" + vec([b"\x7f", b"\x7f", b"\x7f", b"\x7f"]) + vec([b"\x7f"]),  # (i32,i32,i32,i32)->i32
        b"\x60" + vec([b"\x7f"]) + vec([b"\x7f"]),                          # (i32)->i32
        b"\x60" + vec([b"\x7f", b"\x7f"]) + vec([]),                       # (i32,i32)->()
        b"\x60" + vec([b"\x7f", b"\x7f"]) + vec([b"\x7e"]),                # (i32,i32)->i64
    ])
    imports = vec([string("env") + string("put") + b"\x00" + uleb(0)])
    functions = vec([uleb(1), uleb(2), uleb(3)])
    memory = vec([b"\x00" + uleb(1)])
    exports = vec([
        string("memory") + b"\x02" + uleb(0),
        string("alloc") + b"\x00" + uleb(1),
        string("dealloc") + b"\x00" + uleb(2),
        string("process") + b"\x00" + uleb(3),
    ])

    alloc = body(b"", i32_const(ALLOC_BASE))
    dealloc = body(b"", b"")
    code = bytearray()
    for (name_ptr, name_len, data_ptr, data_len) in spans:
        code += i32_const(name_ptr) + i32_const(name_len) + i32_const(data_ptr) + i32_const(data_len)
        code += b"\x10\x00\x1a"  # call 0 (env.put) ; drop
    code += i32_const(result_ptr)
    code += b"\xad"  # i64.extend_i32_u
    code += b"\x42" + sleb(32) + b"\x86"  # i64.const 32 ; i64.shl
    code += b"\x42" + sleb(len(result)) + b"\x84"  # i64.const len ; i64.or
    process = body(b"", bytes(code))
    codes = vec([alloc, dealloc, process])

    data = vec([b"\x00" + i32_const(DATA_BASE) + b"\x0b" + uleb(len(blob)) + bytes(blob)])

    return (
        b"\x00asm\x01\x00\x00\x00"
        + section(1, types)
        + section(2, imports)
        + section(3, functions)
        + section(5, memory)
        + section(7, exports)
        + section(10, codes)
        + section(11, data)
    )


if __name__ == "__main__":
    wasm = build()
    OUT.write_bytes(wasm)
    print(f"{OUT} ({len(wasm)} octets)")
