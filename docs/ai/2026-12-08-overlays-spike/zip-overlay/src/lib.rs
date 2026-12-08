//! Spike : overlay « lot de ZIP non fiables » : fonction pure sans réseau ni disque.
//! L'hôte écrit le ZIP dans la mémoire de l'invité, appelle `process`, lit un JSON de résultat,
//! et reçoit les pièces par la fonction hôte `put` (espace de travail). Aucune pièce n'est renvoyée dans le résultat.
use std::io::{Cursor, Read};

#[link(wasm_import_module = "env")]
extern "C" {
    fn put(name_ptr: *const u8, name_len: usize, data_ptr: *const u8, data_len: usize) -> i32;
}

// ---- Politique (bornes) -------------------------------------------------------------------------
const MAX_ENTRIES: usize = 200;
const MAX_ENTRY_BYTES: u64 = 32 * 1024 * 1024; // une entrée décompressée
const MAX_TOTAL_BYTES: u64 = 96 * 1024 * 1024; // le ZIP décompressé
const MAX_RATIO: u64 = 200; // décompressé / compressé, par entrée
const MAX_NAME: usize = 200;
const MAX_XML_BYTES: u64 = 16 * 1024 * 1024;
const MAX_JSON_BYTES: u64 = 1024 * 1024;
const MAX_PDF_PAGES: usize = 200;

#[no_mangle]
pub extern "C" fn alloc(n: usize) -> *mut u8 {
    let mut v: Vec<u8> = Vec::with_capacity(n);
    let p = v.as_mut_ptr();
    std::mem::forget(v);
    p
}
#[no_mangle]
pub extern "C" fn dealloc(p: *mut u8, n: usize) {
    unsafe { drop(Vec::from_raw_parts(p, 0, n)) }
}

/// Retourne (ptr << 32) | len du JSON de résultat (à libérer par `dealloc`).
#[no_mangle]
pub extern "C" fn process(ptr: *const u8, len: usize) -> u64 {
    let input = unsafe { std::slice::from_raw_parts(ptr, len) };
    let out = match run(input) {
        Ok(j) => j,
        Err((code, msg)) => format!("{{\"ok\":false,\"code\":\"{}\",\"message\":{}}}", code, js(&msg)),
    };
    let mut b = out.into_bytes();
    b.shrink_to_fit();
    let (p, n) = (b.as_mut_ptr() as u64, b.len() as u64);
    std::mem::forget(b);
    (p << 32) | n
}

type Fail = (&'static str, String);
fn fail<T>(code: &'static str, msg: &str) -> Result<T, Fail> { Err((code, msg.to_string())) }

fn js(s: &str) -> String {
    let mut o = String::from("\"");
    for c in s.chars() {
        match c {
            '"' => o.push_str("\\\""),
            '\\' => o.push_str("\\\\"),
            c if (c as u32) < 0x20 => o.push_str(&format!("\\u{:04x}", c as u32)),
            c => o.push(c),
        }
    }
    o.push('"');
    o
}

fn safe_name(n: &str) -> bool {
    !n.is_empty()
        && n.len() <= MAX_NAME
        && !n.starts_with('/')
        && !n.contains('\\')
        && !n.contains('\0')
        && !n.contains(':')
        && n.split('/').all(|p| p != ".." && p != ".")
}

fn read_capped<R: Read>(r: R, cap: u64) -> Result<Vec<u8>, Fail> {
    let mut buf = Vec::new();
    r.take(cap + 1).read_to_end(&mut buf).map_err(|_| ("ZIP_CORRUPT", "lecture d'une entrée impossible".to_string()))?;
    if buf.len() as u64 > cap { return fail("ZIP_BOMB", "entrée décompressée au-delà de la borne"); }
    Ok(buf)
}

fn deposit(name: &str, data: &[u8]) -> Result<(), Fail> {
    let rc = unsafe { put(name.as_ptr(), name.len(), data.as_ptr(), data.len()) };
    if rc != 0 { return fail("HOST_REFUSED", "l'hôte a refusé le dépôt"); }
    Ok(())
}

fn run(input: &[u8]) -> Result<String, Fail> {
    let mut zip = zip::ZipArchive::new(Cursor::new(input)).map_err(|_| ("ZIP_CORRUPT", "archive illisible".to_string()))?;
    if zip.len() > MAX_ENTRIES { return fail("ZIP_TOO_MANY", "trop d'entrées"); }
    // Passe 1 : tout est vérifié avant de déposer quoi que ce soit (tout ou rien).
    let mut total_declared: u64 = 0;
    for i in 0..zip.len() {
        let f = zip.by_index_raw(i).map_err(|_| ("ZIP_CORRUPT", "entrée illisible".to_string()))?;
        if !safe_name(f.name()) { return fail("ZIP_SLIP", "nom d'entrée refusé"); }
        if f.encrypted() { return fail("ZIP_ENCRYPTED", "entrée chiffrée"); }
        if let Some(mode) = f.unix_mode() { if mode & 0o170000 == 0o120000 { return fail("ZIP_SYMLINK", "lien symbolique"); } }
        let (u, c) = (f.size(), f.compressed_size());
        if u > MAX_ENTRY_BYTES { return fail("ZIP_BOMB", "taille déclarée trop grande"); }
        if c > 0 && u / c > MAX_RATIO && u > 1024 * 1024 { return fail("ZIP_BOMB", "ratio de compression excessif"); }
        total_declared = total_declared.saturating_add(u);
        if total_declared > MAX_TOTAL_BYTES { return fail("ZIP_BOMB", "total déclaré trop grand"); }
    }
    // Passe 2 : lecture réelle, bornée par octets lus (la taille déclarée peut mentir).
    let mut parts = String::new();
    let mut total_read: u64 = 0;
    let mut meta_json_ok = false;
    let mut text_report = String::new();
    for i in 0..zip.len() {
        let f = zip.by_index(i).map_err(|_| ("ZIP_CORRUPT", "entrée illisible".to_string()))?;
        if f.is_dir() { continue; }
        let name = f.name().to_string();
        let lower = name.to_ascii_lowercase();
        let ext = lower.rsplit('.').next().unwrap_or("");
        let cap = if ext == "json" { MAX_JSON_BYTES } else { MAX_ENTRY_BYTES };
        let data = read_capped(f, cap)?;
        total_read += data.len() as u64;
        if total_read > MAX_TOTAL_BYTES { return fail("ZIP_BOMB", "total décompressé trop grand"); }
        let kind;
        let mut extra = String::new();
        match ext {
            "json" => { kind = "metadata"; if std::str::from_utf8(&data).is_err() { return fail("JSON_NOT_UTF8", "métadonnées non UTF-8"); } meta_json_ok = true; }
            "jpg" | "jpeg" | "png" | "tif" | "tiff" | "webp" | "heic" => { kind = "image"; extra = exif_json(&data); }
            "docx" => {
                kind = "docx";
                let (text, q) = docx_text(&data)?;
                deposit(&format!("text/{}.txt", name), text.as_bytes())?;
                text_report.push_str(&format!("{}{{\"part\":{},\"quality\":{}}}", if text_report.is_empty() { "" } else { "," }, js(&name), q));
            }
            "pdf" => {
                kind = "pdf";
                let (text, q) = pdf_text(&data)?;
                deposit(&format!("text/{}.txt", name), text.as_bytes())?;
                text_report.push_str(&format!("{}{{\"part\":{},\"quality\":{}}}", if text_report.is_empty() { "" } else { "," }, js(&name), q));
            }
            _ => return fail("ZIP_UNEXPECTED_TYPE", "type de pièce non prévu"),
        }
        deposit(&name, &data)?;
        parts.push_str(&format!("{}{{\"name\":{},\"kind\":\"{}\",\"bytes\":{}{}}}", if parts.is_empty() { "" } else { "," }, js(&name), kind, data.len(), extra));
    }
    if !meta_json_ok { return fail("ZIP_NO_METADATA", "pas de JSON de métadonnées"); }
    Ok(format!("{{\"ok\":true,\"parts\":[{}],\"text\":[{}]}}", parts, text_report))
}

fn exif_json(data: &[u8]) -> String {
    let mut c = Cursor::new(data);
    let ex = match exif::Reader::new().read_from_container(&mut c) { Ok(e) => e, Err(_) => return ",\"exif\":null".to_string() };
    let mut o = String::from(",\"exif\":{");
    let mut first = true;
    let mut gps = false;
    for f in ex.fields() {
        let key = match f.tag {
            exif::Tag::Make => "make", exif::Tag::Model => "model", exif::Tag::DateTimeOriginal => "taken",
            exif::Tag::Orientation => "orientation", exif::Tag::PixelXDimension => "width", exif::Tag::PixelYDimension => "height",
            exif::Tag::GPSLatitude | exif::Tag::GPSLongitude => { gps = true; continue; }
            _ => continue,
        };
        if !first { o.push(','); }
        first = false;
        o.push_str(&format!("{}:{}", js(key), js(&f.display_value().to_string())));
    }
    if !first { o.push(','); }
    o.push_str(&format!("\"gps\":{}", gps)); // la position elle-même n'est jamais copiée dans le résultat
    o.push('}');
    o
}

fn quality(text: &str, empty_pages: usize, pages: usize) -> String {
    let total = text.chars().count();
    let readable = text.chars().filter(|c| c.is_alphanumeric() || c.is_whitespace() || ".,;:!?'\"()-%€/".contains(*c)).count();
    let ratio = if total == 0 { 0.0 } else { readable as f64 / total as f64 };
    format!("{{\"chars\":{},\"readable\":{:.3},\"pages\":{},\"emptyPages\":{}}}", total, ratio, pages, empty_pages)
}

fn docx_text(data: &[u8]) -> Result<(String, String), Fail> {
    let mut z = zip::ZipArchive::new(Cursor::new(data)).map_err(|_| ("DOCX_CORRUPT", "docx illisible".to_string()))?;
    if z.len() > MAX_ENTRIES { return fail("DOCX_TOO_MANY", "trop d'entrées dans le docx"); }
    let xml = {
        let f = z.by_name("word/document.xml").map_err(|_| ("DOCX_NO_BODY", "word/document.xml absent".to_string()))?;
        if f.size() > MAX_XML_BYTES { return fail("DOCX_BOMB", "document.xml trop grand"); }
        read_capped(f, MAX_XML_BYTES)?
    };
    use quick_xml::events::Event;
    let mut r = quick_xml::Reader::from_reader(&xml[..]);
    let mut buf = Vec::new();
    let (mut out, mut in_t) = (String::new(), false);
    loop {
        match r.read_event_into(&mut buf) {
            Ok(Event::DocType(_)) => return fail("DOCX_XXE", "DOCTYPE refusé"), // XXE : jamais de DTD ni d'entité externe
            Ok(Event::Start(e)) if e.local_name().as_ref() == b"t" => in_t = true,
            Ok(Event::End(e)) => { match e.local_name().as_ref() { b"t" => in_t = false, b"p" => out.push('\n'), _ => {} } }
            Ok(Event::Text(t)) if in_t => { if let Ok(s) = t.unescape() { out.push_str(&s); } }
            Ok(Event::Eof) => break,
            Err(_) => return fail("DOCX_XML", "XML invalide"),
            _ => {}
        }
        if out.len() > 8 * 1024 * 1024 { return fail("DOCX_BOMB", "texte extrait trop grand"); }
        buf.clear();
    }
    let q = quality(&out, 0, 1);
    Ok((out, q))
}

fn pdf_text(data: &[u8]) -> Result<(String, String), Fail> {
    let doc = lopdf::Document::load_mem(data).map_err(|_| ("PDF_CORRUPT", "pdf illisible".to_string()))?;
    let pages = doc.get_pages();
    if pages.len() > MAX_PDF_PAGES { return fail("PDF_TOO_MANY_PAGES", "trop de pages"); }
    let (mut out, mut empty) = (String::new(), 0usize);
    for (n, _) in pages.iter() {
        match doc.extract_text(&[*n]) { Ok(t) if !t.trim().is_empty() => { out.push_str(&t); out.push('\n'); } _ => empty += 1 }
    }
    let q = quality(&out, empty, pages.len());
    Ok((out, q))
}
