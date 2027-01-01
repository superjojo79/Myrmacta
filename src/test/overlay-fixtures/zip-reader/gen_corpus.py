#!/usr/bin/env python3
"""Génère le corpus déterministe de l'overlay zip-reader (stdlib uniquement).

Usage : python -I gen_corpus.py
Sortie : src/test/resources/overlay/zip-reader/corpus/
Les archives sont petites : les bombes sont très compressibles. Aucun Pillow.
"""
from __future__ import annotations

import base64
import binascii
import hashlib
import json
import struct
import zipfile
import zlib
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / "resources" / "overlay" / "zip-reader" / "corpus"
DATE = (1980, 1, 1, 0, 0, 0)


def zip_bytes(entries: list[tuple[str, bytes]], method: int = zipfile.ZIP_DEFLATED) -> bytes:
    import io

    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, "w") as archive:
        for name, data in entries:
            info = zipfile.ZipInfo(name, DATE)
            info.compress_type = method
            info.external_attr = 0o100600 << 16
            archive.writestr(info, data)
    return buffer.getvalue()


def patch_uncompressed_size(archive: bytes, declared: int) -> bytes:
    """Ment sur la taille décompressée des en-têtes local et central."""
    data = bytearray(archive)
    offset = 0
    while True:
        offset = data.find(b"PK\x03\x04", offset)
        if offset < 0:
            break
        struct.pack_into("<I", data, offset + 22, declared)
        offset += 4
    offset = 0
    while True:
        offset = data.find(b"PK\x01\x02", offset)
        if offset < 0:
            break
        struct.pack_into("<I", data, offset + 24, declared)
        offset += 4
    return bytes(data)


def png(width: int, height: int) -> bytes:
    header = b"\x89PNG\r\n\x1a\n" + struct.pack(">I", 13) + b"IHDR"
    header += struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0)
    header += struct.pack(">I", binascii.crc32(header[12:29]) & 0xFFFFFFFF)
    return header + b"\x00\x00\x00\x00IEND\x00\x00\x00\x00"


def jpeg_with_exif() -> bytes:
    """JPEG minimal : SOF0 640x480 + EXIF Make/Model/Orientation et GPS (sans coordonnées dans le résultat)."""
    # TIFF little-endian, IFD0 à l'offset 8.
    make = b"Atelier\x00"
    model = b"ZIP-DEMO\x00"
    taken = b"2026:12:31 10:00:00\x00"
    ifd0_count = 5
    ifd0_end = 8 + 2 + ifd0_count * 12 + 4
    make_off = ifd0_end
    model_off = make_off + len(make)
    taken_off = model_off + len(model)
    gps_off = taken_off + len(taken)
    gps_count = 4
    gps_end = gps_off + 2 + gps_count * 12 + 4
    lat_off = gps_end
    lon_off = lat_off + 24

    def entry(tag: int, kind: int, count: int, value: bytes) -> bytes:
        return struct.pack("<HHI", tag, kind, count) + value

    def rational(numerator: int, denominator: int = 1) -> bytes:
        return struct.pack("<II", numerator, denominator)

    tiff = bytearray(b"II*\x00" + struct.pack("<I", 8))
    tiff += struct.pack("<H", ifd0_count)
    tiff += entry(0x010F, 2, len(make), struct.pack("<I", make_off))
    tiff += entry(0x0110, 2, len(model), struct.pack("<I", model_off))
    tiff += entry(0x0112, 3, 1, struct.pack("<HH", 6, 0))
    tiff += entry(0x0132, 2, len(taken), struct.pack("<I", taken_off))
    tiff += entry(0x8825, 4, 1, struct.pack("<I", gps_off))
    tiff += struct.pack("<I", 0)
    assert len(tiff) == make_off
    tiff += make + model + taken
    assert len(tiff) == gps_off
    tiff += struct.pack("<H", gps_count)
    tiff += entry(0x0001, 2, 2, b"N\x00\x00\x00")
    tiff += entry(0x0002, 5, 3, struct.pack("<I", lat_off))
    tiff += entry(0x0003, 2, 2, b"E\x00\x00\x00")
    tiff += entry(0x0004, 5, 3, struct.pack("<I", lon_off))
    tiff += struct.pack("<I", 0)
    assert len(tiff) == lat_off
    tiff += rational(50) + rational(30) + rational(0)
    tiff += rational(4) + rational(30) + rational(0)
    exif = b"Exif\x00\x00" + bytes(tiff)
    app1 = b"\xff\xe1" + struct.pack(">H", len(exif) + 2) + exif
    sof = b"\xff\xc0" + struct.pack(">H", 17) + bytes([8]) + struct.pack(">HH", 480, 640)
    sof += bytes([3, 1, 0x11, 0, 2, 0x11, 0, 3, 0x11, 0])
    return b"\xff\xd8" + app1 + sof + b"\xff\xd9"


def docx_bytes(body: str) -> bytes:
    return zip_bytes(
        [
            (
                "[Content_Types].xml",
                b'<?xml version="1.0"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"/>',
            ),
            (
                "word/document.xml",
                ('<?xml version="1.0"?><w:document xmlns:w="urn:w"><w:body>' + body + "</w:body></w:document>").encode(),
            ),
        ]
    )


def pdf_bytes(
    text: str,
    extra_streams: list[tuple[bytes, bool]] | None = None,
    raw_content: bytes | None = None,
    declared_pages: int = 1,
) -> bytes:
    """PDF synthétique simple, avec flux additionnels (compressés ou non)."""
    content = raw_content if raw_content is not None else f"BT /F1 12 Tf 20 100 Td ({text}) Tj ET".encode()
    objects: list[bytes] = [
        b"<< /Type /Catalog /Pages 2 0 R >>",
        f"<< /Type /Pages /Kids [3 0 R] /Count {declared_pages} >>".encode(),
        b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R >>",
        b"<< /Length " + str(len(content)).encode() + b" >>\nstream\n" + content + b"\nendstream",
        b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
    ]
    for stream, compressed in extra_streams or []:
        if compressed:
            payload = zlib.compress(stream, 9)
            objects.append(
                b"<< /Filter /FlateDecode /Length "
                + str(len(payload)).encode()
                + b" >>\nstream\n"
                + payload
                + b"\nendstream"
            )
        else:
            objects.append(
                b"<< /Length " + str(len(stream)).encode() + b" >>\nstream\n" + stream + b"\nendstream"
            )
    pdf = bytearray(b"%PDF-1.4\n")
    offsets = []
    for number, obj in enumerate(objects, 1):
        offsets.append(len(pdf))
        pdf += f"{number} 0 obj\n".encode() + obj + b"\nendobj\n"
    xref = len(pdf)
    pdf += f"xref\n0 {len(objects) + 1}\n".encode() + b"0000000000 65535 f \n"
    for offset in offsets:
        pdf += f"{offset:010} 00000 n \n".encode()
    pdf += (
        f"trailer\n<< /Size {len(objects) + 1} /Root 1 0 R >>\nstartxref\n{xref}\n%%EOF\n".encode()
    )
    return bytes(pdf)


def pdf_utf16_nul_bytes() -> bytes:
    """PDF avec une chaîne UTF-16BE à BOM et un littéral contenant un NUL brut."""
    utf16 = b"\xfe\xff" + "Facture UTF-16".encode("utf-16-be")
    content = b"BT /F1 12 Tf 20 100 Td (" + utf16 + b") Tj (A\x00B) Tj ET"
    return pdf_bytes("", raw_content=content)


def main() -> None:
    OUT.mkdir(parents=True, exist_ok=True)
    metadata = json.dumps({"reference": "DEMO-1", "type": "facture"}, ensure_ascii=False).encode()
    valid = zip_bytes(
        [
            ("metadata.json", metadata),
            ("photo.png", png(1200, 900)),
            ("photo.jpg", jpeg_with_exif()),
            ("word/notice.docx", docx_bytes("<w:p><w:r><w:t>Bonjour ZIP</w:t></w:r></w:p>")),
            ("docs/facture.pdf", pdf_bytes("Facture 2026")),
        ]
    )
    xxe_xml = (
        '<?xml version="1.0"?><!DOCTYPE w:document [<!ENTITY xxe SYSTEM "file:///etc/passwd">]>'
        '<w:document xmlns:w="urn:w"><w:body><w:p><w:r><w:t>&xxe;</w:t></w:r></w:p></w:body></w:document>'
    ).encode()
    cases = {
        "valid.zip": valid,
        "valid-base64.json": json.dumps(base64.b64encode(valid).decode()).encode(),
        "zip-slip.zip": zip_bytes([("metadata.json", b"{}"), ("../x", b"x")]),
        "bomb-declared.zip": zip_bytes([("metadata.json", b"{}"), ("zeros.pdf", b"\0" * (90 * 1024 * 1024))]),
        "bomb-lying.zip": patch_uncompressed_size(
            zip_bytes([("metadata.json", b"{}"), ("zeros.pdf", b"\0" * (2 * 1024 * 1024))]), 1024
        ),
        "too-many.zip": zip_bytes([("metadata.json", b"{}")] + [(f"f{i}.json", b"{}") for i in range(200)]),
        "docx-xxe.zip": zip_bytes(
            [
                ("metadata.json", b"{}"),
                ("bad.docx", zip_bytes([("word/document.xml", xxe_xml)])),
            ]
        ),
        "docx-bomb.zip": zip_bytes(
            [
                ("metadata.json", b"{}"),
                (
                    "bad.docx",
                    zip_bytes(
                        [
                            (
                                "word/document.xml",
                                b'<?xml version="1.0"?><w:document xmlns:w="urn:w"><w:body><w:p><w:r><w:t>'
                                + b"A" * (8 * 1024 * 1024)
                                + b"</w:t></w:r></w:p></w:body></w:document>",
                            )
                        ]
                    ),
                ),
            ]
        ),
        "pdf-flate-bomb.zip": zip_bytes(
            [
                ("metadata.json", b"{}"),
                ("bomb.pdf", pdf_bytes("x", [(b"\0" * (64 * 1024 * 1024), True)])),
            ]
        ),
        "pdf-pages.zip": zip_bytes(
            [("metadata.json", b"{}"), ("pages.pdf", pdf_bytes("x", declared_pages=201))]
        ),
        "image-large.zip": zip_bytes([("metadata.json", b"{}"), ("photo.png", png(30_000, 30_000))]),
        "no-metadata.zip": zip_bytes([("photo.png", png(10, 10))]),
        "unexpected-type.zip": zip_bytes([("metadata.json", b"{}"), ("run.exe", b"MZ")]),
        "pdf-corrupt.zip": zip_bytes([("metadata.json", b"{}"), ("bad.pdf", b"%PDF-1.4 truncated")]),
        "bad-json.zip": zip_bytes([("metadata.json", b"not json")]),
        "duplicate.zip": zip_bytes(
            [
                ("metadata.json", b"{}"),
                ("Caf\u00e9.pdf", pdf_bytes("a")),
                ("Cafe\u0301.pdf", pdf_bytes("b")),
            ]
        ),
        "docx-empty.zip": zip_bytes([("metadata.json", b"{}"), ("empty.docx", docx_bytes(""))]),
        "pdf-empty.zip": zip_bytes(
            [("metadata.json", b"{}"), ("empty.pdf", pdf_bytes("", raw_content=b"BT ET"))]
        ),
        "pdf-utf16-nul.zip": zip_bytes(
            [("metadata.json", b"{}"), ("docs/facture.pdf", pdf_utf16_nul_bytes())]
        ),
        "name-format.zip": zip_bytes(
            [("metadata.json", b"{}"), ("facture\U00013430.pdf", b"x")]
        ),
        "name-unassigned.zip": zip_bytes(
            [("metadata.json", b"{}"), ("facture\u0378.pdf", b"x")]
        ),
        "name-utf16-long.zip": zip_bytes(
            [("metadata.json", b"{}"), ("\U0001f600" * 49 + ".pdf", b"x")]
        ),
        "name-prefix.zip": zip_bytes(
            [
                ("metadata.json", b"{}"),
                ("dossier", b"x"),
                ("dossier/child.json", b"{}"),
            ]
        ),
        "name-generated-long.zip": zip_bytes(
            [("metadata.json", b"{}"), ("a" * 96 + ".pdf", pdf_bytes("x"))]
        ),
        "name-generated-collision.zip": zip_bytes(
            [
                ("metadata.json", b"{}"),
                ("docs/facture.pdf", pdf_bytes("x")),
                ("text/docs/facture.pdf.txt/child.json", b"{}"),
            ]
        ),
    }
    for name, data in cases.items():
        (OUT / name).write_bytes(data)
    sums = "".join(
        f"{hashlib.sha256(data).hexdigest()}  {name}\n" for name, data in sorted(cases.items())
    )
    (OUT / "SHA256SUMS").write_text(sums, encoding="utf-8", newline="\n")
    print(f"{len(cases)} fichiers écrits dans {OUT}")
    for name, data in sorted(cases.items()):
        print(f"{len(data):9d}  {name}")


if __name__ == "__main__":
    main()
