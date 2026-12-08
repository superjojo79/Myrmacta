import zipfile, io, os, struct, random, json, sys
from PIL import Image, ExifTags
random.seed(7)
OUT = sys.argv[1]

def photo(w, h, target_mb):
    # bruit + dégradé pour obtenir ~target_mb en JPEG
    raw = bytearray(os.urandom(w*h*3))
    im = Image.frombytes("RGB", (w, h), bytes(raw))
    ex = Image.Exif()
    ex[0x010F] = "ExampleCam"; ex[0x0110] = "EC-1"; ex[0x0112] = 1
    ex[0x9003 if False else 0x0132] = "2026:11:02 14:03:09"
    ex.get_ifd(0x8769)[0x9003] = "2026:11:02 14:03:09"
    gps = ex.get_ifd(0x8825)
    gps[1] = "N"; gps[2] = (50.0, 50.0, 0.0); gps[3] = "E"; gps[4] = (4.0, 21.0, 0.0)
    buf = io.BytesIO(); im.save(buf, "JPEG", quality=85, exif=ex)
    return buf.getvalue()

def docx(paragraphs, extra_xml_prefix=""):
    body = "".join(f"<w:p><w:r><w:t>{p}</w:t></w:r></w:p>" for p in paragraphs)
    doc = f'{extra_xml_prefix}<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body>{body}</w:body></w:document>'
    b = io.BytesIO()
    with zipfile.ZipFile(b, "w", zipfile.ZIP_DEFLATED) as z:
        z.writestr("[Content_Types].xml", '<?xml version="1.0"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"/>')
        z.writestr("word/document.xml", doc)
    return b.getvalue()

def pdf_text(lines):
    stream = "BT /F1 12 Tf 72 720 Td " + " ".join(f"({l}) Tj 0 -16 Td" for l in lines) + " ET"
    objs = ["<< /Type /Catalog /Pages 2 0 R >>", "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R /Resources << /Font << /F1 5 0 R >> >> >>",
            f"<< /Length {len(stream)} >>\nstream\n{stream}\nendstream", "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>"]
    out = b"%PDF-1.4\n"; offs = []
    for i, o in enumerate(objs, 1):
        offs.append(len(out)); out += f"{i} 0 obj\n{o}\nendobj\n".encode()
    x = len(out); out += f"xref\n0 {len(objs)+1}\n0000000000 65535 f \n".encode()
    for o in offs: out += f"{o:010d} 00000 n \n".encode()
    out += f"trailer\n<< /Size {len(objs)+1} /Root 1 0 R >>\nstartxref\n{x}\n%%EOF\n".encode()
    return out

def pdf_scan():  # une page sans texte (image seule)
    objs = ["<< /Type /Catalog /Pages 2 0 R >>", "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R /Resources << >> >>",
            "<< /Length 0 >>\nstream\n\nendstream"]
    out = b"%PDF-1.4\n"; offs = []
    for i, o in enumerate(objs, 1):
        offs.append(len(out)); out += f"{i} 0 obj\n{o}\nendobj\n".encode()
    x = len(out); out += f"xref\n0 {len(objs)+1}\n0000000000 65535 f \n".encode()
    for o in offs: out += f"{o:010d} 00000 n \n".encode()
    out += f"trailer\n<< /Size {len(objs)+1} /Root 1 0 R >>\nstartxref\n{x}\n%%EOF\n".encode()
    return out

def mk(name, entries, method=zipfile.ZIP_DEFLATED):
    with zipfile.ZipFile(os.path.join(OUT, name), "w", method) as z:
        for n, d in entries: z.writestr(n, d)

meta = json.dumps({"reference": "DOS-2026-0042", "auteur": "demo@example.org"}).encode()
p4 = photo(2400, 1800, 4)           # ~4 Mo de bruit
print("photo bytes", len(p4))
text_docx = docx(["Rapport d'inspection", "Le toit présente une fissure de 3 cm.", "Photos jointes."])
mk("ok-docx-3photos.zip", [("meta.json", meta), ("rapport.docx", text_docx), ("p1.jpg", p4), ("p2.jpg", photo(1600, 1200, 2)), ("p3.jpg", photo(800, 600, 1))])
mk("ok-pdf-text.zip", [("meta.json", meta), ("note.pdf", pdf_text(["Facture 2026-114", "Montant : 1 250,00 EUR"])), ("p1.jpg", p4)])
mk("ok-pdf-scan.zip", [("meta.json", meta), ("scan.pdf", pdf_scan())])
# zip-slip
for n, nm in [("bad-slip-dotdot.zip", "../evil.txt"), ("bad-slip-abs.zip", "/etc/cron.d/x"), ("bad-slip-backslash.zip", "..\\evil.txt"), ("bad-slip-drive.zip", "C:/x.json")]:
    mk(n, [("meta.json", meta), (nm.replace("\\", "\\") if False else nm, b"x")])
# bombe ZIP : 90 Mo de zéros, un seul .jpg
mk("bad-bomb-ratio.zip", [("meta.json", meta), ("big.jpg", bytes(90*1024*1024))])
# bombe ZIP déclarant une taille mensongère (en-têtes patchés à 1 Ko)
b = io.BytesIO()
with zipfile.ZipFile(b, "w", zipfile.ZIP_DEFLATED) as z:
    z.writestr("meta.json", meta); z.writestr("big.jpg", bytes(200*1024*1024))
raw = bytearray(b.getvalue())
def patch(raw):
    # met uncompressed size à 1024 dans l'en-tête local (offset 22) et central (offset 24) pour "big.jpg"
    i = raw.find(b"big.jpg")
    lh = raw.rfind(b"PK\x03\x04", 0, i); struct.pack_into("<I", raw, lh+22, 1024)
    j = raw.rfind(b"big.jpg"); ch = raw.rfind(b"PK\x01\x02", 0, j); struct.pack_into("<I", raw, ch+24, 1024)
patch(raw); open(os.path.join(OUT, "bad-bomb-lying.zip"), "wb").write(raw)
# trop d'entrées
mk("bad-too-many.zip", [("meta.json", meta)] + [(f"f{i}.jpg", b"x") for i in range(250)])
# docx : bombe XML, XXE
mk("bad-docx-bomb.zip", [("meta.json", meta), ("r.docx", docx(["a"*1000]*0 + ["x"*100]*(300000)))])  # ~30 Mo de XML, bien compressé
mk("bad-docx-xxe.zip", [("meta.json", meta), ("r.docx", docx(["x"], '<?xml version="1.0"?><!DOCTYPE d [<!ENTITY e SYSTEM "file:///etc/passwd">]>'))])
# docx dans zip imbriqué : document.xml 20 Mo de texte (accepté ? borne 16 Mo)
# bombe de décompression d'image : PNG 60000x60000 1 bit (fichier minuscule, jamais décodé par l'overlay)
im = Image.new("1", (60000, 60000)) if False else None
import zlib
def png_bomb(w, h):
    def chunk(t, d): c = struct.pack(">I", len(d)) + t + d; return c + struct.pack(">I", zlib.crc32(t+d) & 0xffffffff)
    ihdr = struct.pack(">IIBBBBB", w, h, 1, 0, 0, 0, 0)
    row = b"\x00" + bytes((w+7)//8)
    co = zlib.compressobj(9); data = b""
    for _ in range(h): data += co.compress(row)
    data += co.flush()
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr) + chunk(b"IDAT", data) + chunk(b"IEND", b"")
pb = png_bomb(30000, 30000)
print("png bomb bytes", len(pb))
mk("bad-image-bomb.zip", [("meta.json", meta), ("b.png", pb)])
# type inattendu (exécutable)
mk("bad-type.zip", [("meta.json", meta), ("run.exe", b"MZ")])
# pas de métadonnées
mk("bad-no-meta.zip", [("p.jpg", p4)])
# octets aléatoires
open(os.path.join(OUT, "bad-garbage.zip"), "wb").write(os.urandom(5000))
for f in sorted(os.listdir(OUT)): print(f, os.path.getsize(os.path.join(OUT, f)))

def pdf_raw(objs):
    out = b"%PDF-1.4\n"; offs = []
    for i, o in enumerate(objs, 1):
        offs.append(len(out)); out += f"{i} 0 obj\n".encode() + o + b"\nendobj\n"
    x = len(out); out += f"xref\n0 {len(objs)+1}\n0000000000 65535 f \n".encode()
    for o in offs: out += f"{o:010d} 00000 n \n".encode()
    out += f"trailer\n<< /Size {len(objs)+1} /Root 1 0 R >>\nstartxref\n{x}\n%%EOF\n".encode()
    return out
# PDF : flux Flate de 300 Mo de zéros (300 Ko compressés)
fl = zlib.compress(b"BT /F1 12 Tf (x) Tj ET " + b" " * (300*1024*1024), 9)
print("pdf flate bomb bytes", len(fl))
mk("bad-pdf-flatebomb.zip", [("meta.json", meta), ("b.pdf", pdf_raw([b"<< /Type /Catalog /Pages 2 0 R >>", b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
   b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R /Resources << /Font << /F1 5 0 R >> >> >>",
   b"<< /Length %d /Filter /FlateDecode >>\nstream\n" % len(fl) + fl + b"\nendstream", b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>"]))])
# PDF : arbre de pages cyclique
mk("bad-pdf-cycle.zip", [("meta.json", meta), ("c.pdf", pdf_raw([b"<< /Type /Catalog /Pages 2 0 R >>", b"<< /Type /Pages /Kids [2 0 R] /Count 1 >>"]))])
for f in ["bad-bomb-lying.zip","bad-pdf-flatebomb.zip","bad-pdf-cycle.zip"]: print(f, os.path.getsize(os.path.join(OUT, f)))
