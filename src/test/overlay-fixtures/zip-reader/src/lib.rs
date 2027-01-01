//! Overlay de démonstration `zip-reader` — API hôte Myrmacta v1.
//!
//! Entrée acceptée :
//! - octets bruts d'une archive ZIP (tests directs, signature `PK`) ;
//! - ou chaîne JSON contenant le ZIP en base64 (`connectorResult.content` du BPMN).
//!
//! Sortie : objet JSON `{"ok":true,"parts":[...],"text":[...]}` ou
//! `{"ok":false,"code":...,"message":...}`. Les pièces sources sont déposées
//! sous leur nom d'archive ; le texte DOCX/PDF sous `text/<nom>.txt`.
//!
//! Toutes les pièces sont préparées en mémoire. Les appels `env.put` n'ont lieu
//! qu'après validation complète, extraction et sérialisation du résultat : un
//! refus métier de ce module ne produit donc aucun dépôt.

use std::io::{Cursor, Read};
use unicode_normalization::UnicodeNormalization;

pub const MAX_ENVELOPE_BYTES: usize = 12 * 1024 * 1024;
pub const MAX_ARCHIVE_BYTES: usize = 8 * 1024 * 1024;
pub const MAX_ENTRIES: usize = 200;
pub const MAX_ENTRY_BYTES: u64 = 16 * 1024 * 1024;
pub const MAX_TOTAL_UNCOMPRESSED: u64 = 32 * 1024 * 1024;
pub const MAX_JSON_BYTES: u64 = 1024 * 1024;
pub const MAX_XML_BYTES: u64 = 8 * 1024 * 1024;
pub const MAX_TEXT_BYTES: usize = 4 * 1024 * 1024;
pub const MAX_PDF_PAGES: usize = 200;
pub const MAX_PDF_STREAM_BYTES: usize = 8 * 1024 * 1024;
pub const MAX_PDF_TOTAL_STREAM_BYTES: u64 = 32 * 1024 * 1024;
pub const MAX_IMAGE_SIDE: u32 = 10_000;
pub const MAX_IMAGE_PIXELS: u64 = 40_000_000;
pub const MAX_DEPOSITS: usize = 512;
pub const MAX_STAGED_BYTES: usize = 40 * 1024 * 1024;
pub const MAX_RESULT_BYTES: usize = 64 * 1024;
/// Longueurs exprimées en unités UTF-16, comme `String.length()` côté hôte.
pub const MAX_NAME_CHARS: usize = 200;
pub const MAX_SEGMENT_CHARS: usize = 100;
const MAX_RATIO: u64 = 200;
const MAX_COMPRESSION_RATIO_EXEMPT: u64 = 1024 * 1024;

include!("unicode_ranges.rs");

fn utf16_len(value: &str) -> usize {
    value.encode_utf16().count()
}

fn refused_unicode(cp: u32) -> bool {
    let mut low = 0usize;
    let mut high = REFUSED_UNICODE_RANGES.len();
    while low < high {
        let middle = (low + high) / 2;
        let (from, to) = REFUSED_UNICODE_RANGES[middle];
        if cp < from {
            high = middle;
        } else if cp > to {
            low = middle + 1;
        } else {
            return true;
        }
    }
    false
}

#[derive(Debug, Clone)]
struct Fail {
    code: &'static str,
    message: String,
}

impl Fail {
    fn new(code: &'static str, message: impl Into<String>) -> Self {
        Self { code, message: message.into() }
    }
}

fn fail<T>(code: &'static str, message: impl Into<String>) -> Result<T, Fail> {
    Err(Fail::new(code, message))
}

#[derive(Debug, Clone)]
struct Deposit {
    name: String,
    data: Vec<u8>,
}

trait DepositSink {
    fn put(&mut self, name: &str, data: &[u8]) -> Result<(), Fail>;
}

struct HostSink;

#[cfg(target_arch = "wasm32")]
impl DepositSink for HostSink {
    fn put(&mut self, name: &str, data: &[u8]) -> Result<(), Fail> {
        let rc = unsafe { put(name.as_ptr(), name.len(), data.as_ptr(), data.len()) };
        if rc != 0 {
            return fail("HOST_REFUSED", "l'hôte a refusé le dépôt");
        }
        Ok(())
    }
}

#[cfg(not(target_arch = "wasm32"))]
impl DepositSink for HostSink {
    fn put(&mut self, _name: &str, _data: &[u8]) -> Result<(), Fail> {
        fail("HOST_REFUSED", "env.put n'existe que dans le module wasm")
    }
}

#[cfg(target_arch = "wasm32")]
#[link(wasm_import_module = "env")]
extern "C" {
    fn put(name_ptr: *const u8, name_len: usize, data_ptr: *const u8, data_len: usize) -> i32;
}

/// Backend `getrandom` du module : aucun aléa n'est disponible dans le bac à sable.
///
/// Il n'est appelé que par les fonctions d'écriture chiffrée de lopdf, jamais
/// par notre extraction en lecture. Le refus est préférable à un import JS.
#[cfg(target_arch = "wasm32")]
#[no_mangle]
fn __getrandom_v03_custom(_dest: *mut u8, _len: usize) -> Result<(), getrandom::Error> {
    Err(getrandom::Error::UNSUPPORTED)
}

fn result_json(ok: bool, code: &str, message: &str) -> String {
    serde_json::json!({"ok": ok, "code": code, "message": message}).to_string()
}

fn failure_result(failure: &Fail) -> String {
    result_json(false, failure.code, &failure.message)
}

/// Reproduit `OverlayNames.isSafeDepositName` : les longueurs Java sont des unités UTF-16 et les
/// catégories Unicode proviennent du JDK, pas d'une table Rust potentiellement désynchronisée.
fn safe_deposit_name(name: &str) -> bool {
    if name.is_empty() || utf16_len(name) > MAX_NAME_CHARS {
        return false;
    }
    if name.contains('\\') || name.contains(':') {
        return false;
    }
    for c in name.chars() {
        if refused_unicode(c as u32) {
            return false;
        }
    }
    for segment in name.split('/') {
        if segment.is_empty()
            || segment == "."
            || segment == ".."
            || utf16_len(segment) > MAX_SEGMENT_CHARS
            || segment.ends_with('.')
            || segment.ends_with(' ')
        {
            return false;
        }
    }
    true
}

fn collision_key(name: &str) -> String {
    name.nfc().flat_map(char::to_lowercase).collect()
}

/// Équivalent de `DepositNameSet` : un dépôt ne peut ni devenir le dossier d'un fichier déjà
/// présent, ni être placé sous un fichier existant.
struct DepositNames {
    files: std::collections::HashSet<String>,
    folders: std::collections::HashSet<String>,
}

impl DepositNames {
    fn new() -> Self {
        Self {
            files: std::collections::HashSet::new(),
            folders: std::collections::HashSet::new(),
        }
    }

    fn add(&mut self, name: &str) -> bool {
        let key = collision_key(name);
        if self.files.contains(&key) || self.folders.contains(&key) {
            return false;
        }
        let mut slash = key.find('/');
        while let Some(index) = slash {
            if self.files.contains(&key[..index]) {
                return false;
            }
            slash = key[index + 1..].find('/').map(|next| index + 1 + next);
        }
        self.files.insert(key.clone());
        let mut slash = key.find('/');
        while let Some(index) = slash {
            self.folders.insert(key[..index].to_string());
            slash = key[index + 1..].find('/').map(|next| index + 1 + next);
        }
        true
    }
}

/// Lit une entrée sans dépasser `cap`, puis compare le nombre d'octets obtenus à la taille annoncée.
///
/// La crate `zip` signale aussi un dépassement de la taille déclarée pendant la décompression ;
/// ce cas est distingué d'une corruption pour rendre `ZIP_BOMB` dans les deux sens.
fn read_entry_capped<R: Read>(reader: R, cap: u64, declared: u64) -> Result<Vec<u8>, Fail> {
    let mut data = Vec::new();
    let mut limited = reader.take(cap.saturating_add(1));
    if let Err(error) = limited.read_to_end(&mut data) {
        if error.to_string().contains("declared uncompressed size") || data.len() as u64 > declared {
            return fail(
                "ZIP_BOMB",
                "taille réelle d'une entrée différente de sa taille déclarée",
            );
        }
        return fail("ZIP_CORRUPT", "lecture d'une entrée impossible");
    }
    if data.len() as u64 > cap {
        return fail("ZIP_BOMB", "entrée décompressée au-delà de la borne");
    }
    if data.len() as u64 != declared {
        return fail(
            "ZIP_BOMB",
            "taille réelle d'une entrée différente de sa taille déclarée",
        );
    }
    Ok(data)
}

fn extension(name: &str) -> String {
    name.rsplit('.').next().unwrap_or("").to_ascii_lowercase()
}

fn text_name(name: &str) -> String {
    format!("text/{name}.txt")
}

fn staged_name(staged: &mut Vec<Deposit>, name: String, data: Vec<u8>) -> Result<(), Fail> {
    if !safe_deposit_name(&name) {
        return fail("ZIP_SLIP", "nom de dépôt refusé");
    }
    if staged.len() >= MAX_DEPOSITS {
        return fail("ZIP_TOO_MANY", "trop de dépôts pour un appel");
    }
    let total: usize = staged.iter().map(|d| d.data.len()).sum();
    if total.saturating_add(data.len()) > MAX_STAGED_BYTES {
        return fail("ZIP_BOMB", "volume total des dépôts au-delà de la borne");
    }
    staged.push(Deposit { name, data });
    Ok(())
}

fn decode_base64(text: &str) -> Result<Vec<u8>, Fail> {
    use base64::Engine;
    // Le décodage manuel octet par octet coûtait plusieurs secondes dans le wasm sur un lot de 5 Mio ;
    // le moteur standard est linéaire et applique le rembourrage canonique.
    base64::engine::general_purpose::STANDARD
        .decode(text.as_bytes())
        .map_err(|_| Fail::new("INPUT_BASE64", "base64 d'entrée invalide"))
}

fn unpack_input(input: &[u8]) -> Result<Vec<u8>, Fail> {
    if input.len() > MAX_ENVELOPE_BYTES {
        return fail("INPUT_TOO_LARGE", "entrée au-delà de la borne");
    }
    let bytes = if input.starts_with(b"PK") {
        input.to_vec()
    } else {
        let text: String = serde_json::from_slice(input)
            .map_err(|_| Fail::new("INPUT_FORMAT", "entrée attendue : ZIP brut ou chaîne JSON base64"))?;
        let decoded = decode_base64(&text)?;
        if !decoded.starts_with(b"PK") {
            return fail("ZIP_CORRUPT", "le contenu base64 n'est pas une archive ZIP");
        }
        decoded
    };
    if bytes.len() > MAX_ARCHIVE_BYTES {
        return fail("INPUT_TOO_LARGE", "archive au-delà de la borne de 8 Mio");
    }
    Ok(bytes)
}

fn image_dimensions(data: &[u8]) -> Result<(u32, u32), Fail> {
    if data.starts_with(b"\x89PNG\r\n\x1a\n") {
        if data.len() < 24 || &data[12..16] != b"IHDR" {
            return fail("IMAGE_INVALID", "en-tête PNG invalide");
        }
        let width = u32::from_be_bytes(data[16..20].try_into().unwrap_or([0; 4]));
        let height = u32::from_be_bytes(data[20..24].try_into().unwrap_or([0; 4]));
        if width == 0 || height == 0 {
            return fail("IMAGE_INVALID", "dimensions PNG nulles");
        }
        return Ok((width, height));
    }
    if data.starts_with(&[0xff, 0xd8]) {
        let mut i = 2usize;
        while i < data.len() {
            while i < data.len() && data[i] == 0xff {
                i += 1;
            }
            if i >= data.len() {
                break;
            }
            let marker = data[i];
            i += 1;
            if marker == 0xd9 || marker == 0xda {
                break;
            }
            if marker == 0x01 || (0xd0..=0xd7).contains(&marker) {
                continue;
            }
            if i + 2 > data.len() {
                break;
            }
            let length = u16::from_be_bytes([data[i], data[i + 1]]) as usize;
            if length < 2 || i + length > data.len() {
                return fail("IMAGE_INVALID", "segment JPEG tronqué");
            }
            let is_sof = matches!(
                marker,
                0xc0 | 0xc1 | 0xc2 | 0xc3 | 0xc5 | 0xc6 | 0xc7 | 0xc9 | 0xca | 0xcb | 0xcd | 0xce | 0xcf
            );
            if is_sof {
                if length < 7 {
                    return fail("IMAGE_INVALID", "segment JPEG SOF invalide");
                }
                let height = u16::from_be_bytes([data[i + 3], data[i + 4]]) as u32;
                let width = u16::from_be_bytes([data[i + 5], data[i + 6]]) as u32;
                if width == 0 || height == 0 {
                    return fail("IMAGE_INVALID", "dimensions JPEG nulles");
                }
                return Ok((width, height));
            }
            i += length;
        }
        return fail("IMAGE_INVALID", "dimensions JPEG absentes");
    }
    fail("IMAGE_FORMAT_UNSUPPORTED", "seuls les en-têtes PNG et JPEG sont reconnus")
}

fn check_image_dimensions(width: u32, height: u32) -> Result<u64, Fail> {
    let pixels = width as u64 * height as u64;
    if width > MAX_IMAGE_SIDE || height > MAX_IMAGE_SIDE || pixels > MAX_IMAGE_PIXELS {
        return fail(
            "IMAGE_TOO_LARGE",
            format!("dimensions {width}x{height} au-delà de la borne"),
        );
    }
    Ok(pixels)
}

fn exif_json(data: &[u8]) -> serde_json::Value {
    use exif::Tag;
    let mut cursor = Cursor::new(data);
    let exif = match exif::Reader::new().read_from_container(&mut cursor) {
        Ok(exif) => exif,
        Err(_) => return serde_json::Value::Null,
    };
    let mut object = serde_json::Map::new();
    let mut gps = false;
    for field in exif.fields() {
        let key = match field.tag {
            Tag::Make => Some("make"),
            Tag::Model => Some("model"),
            Tag::DateTimeOriginal | Tag::DateTime => Some("taken"),
            Tag::Orientation => Some("orientation"),
            Tag::GPSLatitude | Tag::GPSLongitude => {
                gps = true;
                None
            }
            _ => None,
        };
        if let Some(key) = key {
            let value: String = field
                .display_value()
                .with_unit(&exif)
                .to_string()
                .chars()
                .map(|c| if c.is_control() { ' ' } else { c })
                .take(128)
                .collect();
            object.insert(key.to_string(), serde_json::Value::String(value));
        }
    }
    if gps {
        object.insert("gps".to_string(), serde_json::Value::Bool(true));
    }
    serde_json::Value::Object(object)
}

/// Retire les contrôles qui feraient refuser un texte par le contrôle de contenu de l'hôte
/// (notamment NUL). Les sauts de ligne, retours chariot et tabulations restent significatifs.
fn normalize_extracted_text(text: &str) -> String {
    text.chars()
        .map(|c| {
            if c.is_control() && !matches!(c, '\n' | '\r' | '\t') {
                ' '
            } else {
                c
            }
        })
        .collect()
}

fn quality(text: &str, empty_pages: usize, pages: usize) -> serde_json::Value {
    let total = text.chars().count();
    let readable = text
        .chars()
        .filter(|c| c.is_alphanumeric() || c.is_whitespace() || ".,;:!?'\"()-%€/".contains(*c))
        .count();
    let ratio = if total == 0 {
        0.0
    } else {
        ((readable as f64 / total as f64) * 1000.0).round() / 1000.0
    };
    serde_json::json!({
        "chars": total,
        "readable": ratio,
        "pages": pages,
        "emptyPages": empty_pages
    })
}

fn docx_text(data: &[u8]) -> Result<(String, serde_json::Value), Fail> {
    let mut zip = zip::ZipArchive::new(Cursor::new(data))
        .map_err(|_| Fail::new("DOCX_CORRUPT", "docx illisible"))?;
    if zip.len() > MAX_ENTRIES {
        return fail("DOCX_TOO_MANY", "trop d'entrées dans le docx");
    }
    let mut duplicate_names = std::collections::HashSet::new();
    for index in 0..zip.len() {
        let entry = zip
            .by_index_raw(index)
            .map_err(|_| Fail::new("DOCX_CORRUPT", "entrée docx illisible"))?;
        let entry_name = entry
            .name()
            .map_err(|_| Fail::new("DOCX_CORRUPT", "nom d'entrée docx illisible"))?
            .to_string();
        if !duplicate_names.insert(entry_name) {
            return fail("DOCX_DUPLICATE", "entrées docx en double");
        }
    }
    let xml = {
        let mut entry = zip
            .by_name("word/document.xml")
            .map_err(|_| Fail::new("DOCX_NO_BODY", "word/document.xml absent"))?;
        if entry.size() > MAX_XML_BYTES {
            return fail("DOCX_BOMB", "document.xml trop grand");
        }
        let mut data = Vec::new();
        entry
            .by_ref()
            .take(MAX_XML_BYTES + 1)
            .read_to_end(&mut data)
            .map_err(|_| Fail::new("DOCX_CORRUPT", "lecture de document.xml impossible"))?;
        if data.len() as u64 > MAX_XML_BYTES {
            return fail("DOCX_BOMB", "document.xml trop grand à la lecture");
        }
        data
    };
    use quick_xml::events::Event;
    let mut reader = quick_xml::Reader::from_reader(&xml[..]);
    let mut buffer = Vec::new();
    let mut out = String::new();
    let mut in_text = false;
    loop {
        match reader.read_event_into(&mut buffer) {
            Ok(Event::DocType(_)) => return fail("DOCX_XXE", "DOCTYPE refusé"),
            Ok(Event::Start(element)) if element.local_name().as_ref() == b"t" => in_text = true,
            Ok(Event::End(element)) => match element.local_name().as_ref() {
                b"t" => in_text = false,
                b"p" => out.push('\n'),
                _ => {}
            },
            Ok(Event::Text(text)) if in_text => {
                let decoded = text
                    .unescape()
                    .map_err(|_| Fail::new("DOCX_XML", "entité XML invalide"))?;
                out.push_str(&decoded);
            }
            Ok(Event::Eof) => break,
            Err(_) => return fail("DOCX_XML", "XML invalide"),
            _ => {}
        }
        if out.len() > MAX_TEXT_BYTES {
            return fail("TEXT_TOO_LARGE", "texte DOCX au-delà de la borne");
        }
        buffer.clear();
    }
    let out = normalize_extracted_text(&out);
    let report = quality(&out, 0, 1);
    Ok((out, report))
}

fn precheck_pdf_streams(doc: &lopdf::Document) -> Result<(), Fail> {
    let mut total = 0u64;
    for object in doc.objects.values() {
        if let lopdf::Object::Stream(stream) = object {
            match stream.decompressed_content_with_limit(MAX_PDF_STREAM_BYTES) {
                Ok(data) => {
                    total = total.saturating_add(data.len() as u64);
                    if total > MAX_PDF_TOTAL_STREAM_BYTES {
                        return fail("PDF_STREAM_BOMB", "total des flux PDF décompressés trop grand");
                    }
                }
                Err(lopdf::Error::Decompress(lopdf::DecompressError::MemoryLimitExceeded { .. })) => {
                    return fail("PDF_STREAM_BOMB", "flux PDF décompressé au-delà de la borne");
                }
                Err(lopdf::Error::Decompress(lopdf::DecompressError::TooManyFilters { .. })) => {
                    return fail("PDF_STREAM_BOMB", "chaîne de filtres PDF excessive");
                }
                Err(_) => {
                    // Un flux non utilisé par l'extraction (image, police…) peut
                    // être illisible sans rendre le texte du PDF inaccessible.
                }
            }
        }
    }
    Ok(())
}

fn push_utf16(out: &mut String, bytes: &[u8], big_endian: bool) {
    let units: Vec<u16> = bytes
        .chunks_exact(2)
        .map(|pair| {
            if big_endian {
                u16::from_be_bytes([pair[0], pair[1]])
            } else {
                u16::from_le_bytes([pair[0], pair[1]])
            }
        })
        .collect();
    out.push_str(&String::from_utf16_lossy(&units));
}

fn push_pdf_text(out: &mut String, bytes: &[u8]) {
    if bytes.starts_with(&[0xfe, 0xff]) {
        push_utf16(out, &bytes[2..], true);
    } else if bytes.starts_with(&[0xff, 0xfe]) {
        push_utf16(out, &bytes[2..], false);
    } else {
        out.push_str(&String::from_utf8_lossy(bytes));
    }
}

fn pdf_text_operand(out: &mut String, operand: &lopdf::Object) {
    match operand {
        lopdf::Object::String(bytes, _) => push_pdf_text(out, bytes),
        lopdf::Object::Array(items) => {
            for item in items {
                if let Ok(bytes) = item.as_str() {
                    push_pdf_text(out, bytes);
                }
            }
        }
        _ => {}
    }
}

// Extraction volontairement limitée aux opérateurs de texte littéraux. Les
// encodages de police de lopdf (Differences/ToUnicode) passent par une table
// de glyphes qui compile en une méthode JVM de plus de 500 Kio, refusée par le
// runtime AOT (FUNCTION_TOO_LARGE). Les PDF réels avec encodage de police
// doivent donc passer par le repli docling de la flavor.
fn pdf_declared_page_count(doc: &lopdf::Document) -> Option<usize> {
    let pages = doc.catalog().ok()?.get(b"Pages").ok()?;
    let (_, pages) = doc.dereference(pages).ok()?;
    let count = pages.as_dict().ok()?.get(b"Count").ok()?;
    let (_, count) = doc.dereference(count).ok()?;
    usize::try_from(count.as_i64().ok()?).ok()
}

fn pdf_text(data: &[u8]) -> Result<(String, serde_json::Value), Fail> {
    let options = lopdf::LoadOptions::with_max_decompressed_size(MAX_PDF_STREAM_BYTES);
    let doc = match lopdf::Document::load_mem_with_options(data, options) {
        Ok(doc) => doc,
        Err(lopdf::Error::Decompress(lopdf::DecompressError::MemoryLimitExceeded { .. })) => {
            return fail("PDF_STREAM_BOMB", "flux PDF décompressé au-delà de la borne");
        }
        Err(_) => return fail("PDF_CORRUPT", "pdf illisible"),
    };
    // Précontrôle bon marché du `/Count` avant de matérialiser l'arbre des pages. Un `/Count`
    // absent ou mensonger reste couvert par le comptage effectif ci-dessous ; le pic mémoire
    // invité n'est pas mesuré par le runtime.
    if let Some(declared) = pdf_declared_page_count(&doc) {
        if declared > MAX_PDF_PAGES {
            return fail("PDF_TOO_MANY_PAGES", "trop de pages PDF");
        }
    }
    let pages = doc.get_pages();
    if pages.len() > MAX_PDF_PAGES {
        return fail("PDF_TOO_MANY_PAGES", "trop de pages PDF");
    }
    precheck_pdf_streams(&doc)?;
    let mut out = String::new();
    let mut empty = 0usize;
    for page_id in pages.values() {
        let content_data = match doc.get_page_content_with_limit(*page_id, MAX_PDF_STREAM_BYTES) {
            Ok(data) => data,
            Err(lopdf::Error::Decompress(lopdf::DecompressError::MemoryLimitExceeded { .. })) => {
                return fail("PDF_STREAM_BOMB", "contenu de page PDF au-delà de la borne");
            }
            Err(_) => {
                empty += 1;
                continue;
            }
        };
        let content = match lopdf::content::Content::decode(&content_data) {
            Ok(content) => content,
            Err(_) => {
                empty += 1;
                continue;
            }
        };
        let mut page_text = String::new();
        for operation in &content.operations {
            match operation.operator.as_ref() {
                "Tj" | "'" => {
                    if let Some(operand) = operation.operands.first() {
                        pdf_text_operand(&mut page_text, operand);
                    }
                    page_text.push('\n');
                }
                "TJ" => {
                    if let Some(operand) = operation.operands.first() {
                        pdf_text_operand(&mut page_text, operand);
                    }
                    page_text.push('\n');
                }
                "\"" => {
                    if let Some(operand) = operation.operands.get(2) {
                        pdf_text_operand(&mut page_text, operand);
                    }
                    page_text.push('\n');
                }
                _ => {}
            }
        }
        let page_text = normalize_extracted_text(&page_text);
        if page_text.trim().is_empty() {
            empty += 1;
        } else {
            out.push_str(&page_text);
        }
        if out.len() > MAX_TEXT_BYTES {
            return fail("TEXT_TOO_LARGE", "texte PDF au-delà de la borne");
        }
    }
    let report = quality(&out, empty, pages.len());
    Ok((out, report))
}

fn metadata_valid(data: &[u8]) -> Result<(), Fail> {
    match serde_json::from_slice::<serde_json::Value>(data) {
        Ok(serde_json::Value::Object(_)) => Ok(()),
        Ok(_) => fail("JSON_INVALID", "les métadonnées doivent être un objet JSON"),
        Err(_) => fail("JSON_INVALID", "JSON de métadonnées invalide"),
    }
}

fn analyse(input: &[u8], staged: &mut Vec<Deposit>) -> Result<String, Fail> {
    let archive_bytes = unpack_input(input)?;
    let mut zip = zip::ZipArchive::new(Cursor::new(archive_bytes))
        .map_err(|_| Fail::new("ZIP_CORRUPT", "archive illisible"))?;
    if zip.len() > MAX_ENTRIES {
        return fail("ZIP_TOO_MANY", "trop d'entrées dans l'archive");
    }

    // Passe 1 : contrôles d'en-tête, tous avant la moindre lecture complète.
    let mut total_declared = 0u64;
    let mut names = DepositNames::new();
    let mut source_names = Vec::new();
    for index in 0..zip.len() {
        let entry = zip
            .by_index_raw(index)
            .map_err(|_| Fail::new("ZIP_CORRUPT", "entrée illisible"))?;
        if entry.encrypted() {
            return fail("ZIP_ENCRYPTED", "entrée chiffrée");
        }
        if entry.is_symlink() {
            return fail("ZIP_SYMLINK", "lien symbolique refusé");
        }
        if entry.is_dir() {
            continue;
        }
        let name = entry
            .name()
            .map_err(|_| Fail::new("ZIP_CORRUPT", "nom d'entrée illisible"))?
            .to_string();
        if std::str::from_utf8(entry.name_raw()).is_err() || !safe_deposit_name(&name) {
            return fail("ZIP_SLIP", "nom d'entrée refusé");
        }
        if !names.add(&name) {
            return fail("ZIP_DUPLICATE", "noms d'entrées en collision");
        }
        source_names.push(name.clone());
        let cap = if extension(&name) == "json" { MAX_JSON_BYTES } else { MAX_ENTRY_BYTES };
        let (declared, compressed) = (entry.size(), entry.compressed_size());
        if declared > cap {
            return fail("ZIP_BOMB", "taille déclarée d'une entrée trop grande");
        }
        if declared > MAX_COMPRESSION_RATIO_EXEMPT
            && (compressed == 0 || declared / compressed.max(1) > MAX_RATIO)
        {
            return fail("ZIP_BOMB", "ratio de compression excessif");
        }
        total_declared = total_declared.saturating_add(declared);
        if total_declared > MAX_TOTAL_UNCOMPRESSED {
            return fail("ZIP_BOMB", "total décompressé déclaré trop grand");
        }
    }

    // Les noms de textes générés font partie du même espace de noms que les sources : on les
    // réserve avant toute lecture, y compris contre un fichier/dossier implicite.
    for name in &source_names {
        let ext = extension(name);
        if ext == "docx" || ext == "pdf" {
            let generated = text_name(name);
            if !safe_deposit_name(&generated) {
                return fail("ZIP_SLIP", "nom du texte extrait refusé");
            }
            if !names.add(&generated) {
                return fail("ZIP_DUPLICATE", "nom du texte extrait en collision");
            }
        }
    }

    // Passe 2 : lecture réelle bornée ; les pièces restent locales à l'appel.
    let mut total_read = 0u64;
    let mut metadata_seen = false;
    let mut parts = Vec::new();
    let mut text_reports = Vec::new();
    for index in 0..zip.len() {
        let mut entry = zip
            .by_index(index)
            .map_err(|_| Fail::new("ZIP_CORRUPT", "entrée illisible"))?;
        if entry.is_dir() {
            continue;
        }
        let name = entry
            .name()
            .map_err(|_| Fail::new("ZIP_CORRUPT", "nom d'entrée illisible"))?
            .to_string();
        let ext = extension(&name);
        let cap = if ext == "json" { MAX_JSON_BYTES } else { MAX_ENTRY_BYTES };
        let declared = entry.size();
        let data = read_entry_capped(&mut entry, cap, declared)?;
        total_read = total_read.saturating_add(data.len() as u64);
        if total_read > MAX_TOTAL_UNCOMPRESSED {
            return fail("ZIP_BOMB", "total décompressé réel trop grand");
        }
        let kind;
        let mut extra = serde_json::Map::new();
        match ext.as_str() {
            "json" => {
                metadata_valid(&data)?;
                metadata_seen = true;
                kind = "metadata";
            }
            "jpg" | "jpeg" | "png" => {
                let (width, height) = image_dimensions(&data)?;
                let pixels = check_image_dimensions(width, height)?;
                kind = "image";
                extra.insert("width".into(), width.into());
                extra.insert("height".into(), height.into());
                extra.insert("pixels".into(), pixels.into());
                extra.insert("exif".into(), exif_json(&data));
            }
            "docx" => {
                let (text, report) = docx_text(&data)?;
                kind = "docx";
                if text.trim().is_empty() {
                    extra.insert("textExtracted".into(), false.into());
                    extra.insert("textQuality".into(), report);
                } else {
                    let deposited_as = text_name(&name);
                    staged_name(staged, deposited_as.clone(), text.into_bytes())?;
                    text_reports.push(serde_json::json!({
                        "part": name,
                        "name": deposited_as,
                        "quality": report
                    }));
                    extra.insert("textExtracted".into(), true.into());
                    extra.insert("textName".into(), deposited_as.into());
                    extra.insert("textQuality".into(), report);
                }
            }
            "pdf" => {
                let (text, report) = pdf_text(&data)?;
                kind = "pdf";
                if text.trim().is_empty() {
                    extra.insert("textExtracted".into(), false.into());
                    extra.insert("textQuality".into(), report);
                } else {
                    let deposited_as = text_name(&name);
                    staged_name(staged, deposited_as.clone(), text.into_bytes())?;
                    text_reports.push(serde_json::json!({
                        "part": name,
                        "name": deposited_as,
                        "quality": report
                    }));
                    extra.insert("textExtracted".into(), true.into());
                    extra.insert("textName".into(), deposited_as.into());
                    extra.insert("textQuality".into(), report);
                }
            }
            _ => return fail("ZIP_UNEXPECTED_TYPE", "type de pièce non prévu"),
        }
        extra.insert("name".into(), name.clone().into());
        extra.insert("kind".into(), kind.into());
        extra.insert("bytes".into(), data.len().into());
        staged_name(staged, name, data)?;
        parts.push(serde_json::Value::Object(extra));
    }
    if !metadata_seen {
        return fail("ZIP_NO_METADATA", "pas de JSON de métadonnées");
    }
    let result = serde_json::json!({"ok": true, "parts": parts, "text": text_reports}).to_string();
    if result.len() > MAX_RESULT_BYTES {
        return fail("RESULT_TOO_LARGE", "résultat JSON au-delà de 64 Kio");
    }
    Ok(result)
}

fn execute(input: &[u8], sink: &mut dyn DepositSink) -> Result<String, Fail> {
    let mut staged = Vec::new();
    let result = analyse(input, &mut staged)?;
    // Point de non-retour : toutes les validations et la sérialisation sont finies.
    for deposit in &staged {
        sink.put(&deposit.name, &deposit.data)?;
    }
    Ok(result)
}

fn run_host(input: &[u8]) -> String {
    match execute(input, &mut HostSink) {
        Ok(result) => result,
        Err(failure) => failure_result(&failure),
    }
}

/// Alloue `len` octets pour l'entrée hôte.
#[no_mangle]
pub extern "C" fn alloc(len: i32) -> i32 {
    if len <= 0 {
        return 0;
    }
    let mut buffer = Vec::<u8>::with_capacity(len as usize);
    let ptr = buffer.as_mut_ptr();
    std::mem::forget(buffer);
    ptr as i32
}

/// Libère une zone allouée par `alloc` (non utilisé par le runtime, exposé par l'ABI).
#[no_mangle]
pub unsafe extern "C" fn dealloc(ptr: i32, len: i32) {
    if ptr <= 0 || len < 0 {
        return;
    }
    drop(Vec::from_raw_parts(ptr as *mut u8, 0, len as usize));
}

/// Traite l'entrée et renvoie `(adresse << 32) | longueur` d'un résultat JSON.
#[no_mangle]
pub extern "C" fn process(ptr: i32, len: i32) -> i64 {
    if ptr <= 0 || len < 0 {
        let result = failure_result(&Fail::new("INPUT_FORMAT", "pointeur ou longueur invalide"));
        let bytes = result.into_bytes();
        let address = bytes.as_ptr() as u64;
        let length = bytes.len() as u64;
        std::mem::forget(bytes);
        return ((address << 32) | length) as i64;
    }
    let input = unsafe { std::slice::from_raw_parts(ptr as *const u8, len as usize) };
    let result = run_host(input).into_bytes();
    let address = result.as_ptr() as u64;
    let length = result.len() as u64;
    std::mem::forget(result);
    ((address << 32) | length) as i64
}

#[cfg(test)]
mod tests {
    use super::*;

    struct CollectSink {
        deposits: Vec<(String, Vec<u8>)>,
    }

    impl DepositSink for CollectSink {
        fn put(&mut self, name: &str, data: &[u8]) -> Result<(), Fail> {
            self.deposits.push((name.to_string(), data.to_vec()));
            Ok(())
        }
    }

    fn zip_bytes(entries: &[(&str, Vec<u8>)]) -> Vec<u8> {
        use zip::write::SimpleFileOptions;
        let mut writer = zip::ZipWriter::new(Cursor::new(Vec::new()));
        for (name, data) in entries {
            writer
                .start_file(*name, SimpleFileOptions::default().compression_method(zip::CompressionMethod::Deflated))
                .unwrap();
            std::io::Write::write_all(&mut writer, data).unwrap();
        }
        writer.finish().unwrap().into_inner()
    }

    fn corpus(name: &str) -> Vec<u8> {
        let path = format!(
            "{}/../../resources/overlay/zip-reader/corpus/{name}",
            env!("CARGO_MANIFEST_DIR")
        );
        std::fs::read(path).unwrap()
    }

    fn png(width: u32, height: u32) -> Vec<u8> {
        let mut data = b"\x89PNG\r\n\x1a\n\0\0\0\rIHDR".to_vec();
        data.extend_from_slice(&width.to_be_bytes());
        data.extend_from_slice(&height.to_be_bytes());
        data.extend_from_slice(&[8, 2, 0, 0, 0]);
        data
    }

    fn minimal_docx() -> Vec<u8> {
        docx_with_body("<w:p><w:r><w:t>Bonjour ZIP</w:t></w:r></w:p>")
    }

    fn docx_with_body(body: &str) -> Vec<u8> {
        zip_bytes(&[
            (
                "[Content_Types].xml",
                br#"<?xml version="1.0"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"/>"#.to_vec(),
            ),
            (
                "word/document.xml",
                format!(
                    "<?xml version=\"1.0\"?><w:document xmlns:w=\"urn:w\"><w:body>{body}</w:body></w:document>"
                )
                .into_bytes(),
            ),
        ])
    }

    fn minimal_pdf(text: &str) -> Vec<u8> {
        let content = format!("BT /F1 12 Tf 20 100 Td ({text}) Tj ET").into_bytes();
        pdf_with_content(content, 1)
    }

    fn pdf_with_content(content: Vec<u8>, declared_pages: usize) -> Vec<u8> {
        let objects = [
            "<< /Type /Catalog /Pages 2 0 R >>".to_string(),
            format!("<< /Type /Pages /Kids [3 0 R] /Count {declared_pages} >>"),
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R >>".to_string(),
            format!("<< /Length {} >>\nstream\n", content.len()),
            "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>".to_string(),
        ];
        let mut pdf = b"%PDF-1.4\n".to_vec();
        let mut offsets = vec![0usize];
        for (index, object) in objects.iter().enumerate() {
            offsets.push(pdf.len());
            pdf.extend_from_slice(format!("{} 0 obj\n{}\nendobj\n", index + 1, object).as_bytes());
            if index == 3 {
                pdf.extend_from_slice(&content);
                pdf.extend_from_slice(b"\nendstream\nendobj\n");
            }
        }
        let xref = pdf.len();
        pdf.extend_from_slice(format!("xref\n0 {}\n", objects.len() + 1).as_bytes());
        pdf.extend_from_slice(b"0000000000 65535 f \n");
        for offset in offsets.iter().skip(1) {
            pdf.extend_from_slice(format!("{offset:010} 00000 n \n").as_bytes());
        }
        pdf.extend_from_slice(
            format!(
                "trailer\n<< /Size {} /Root 1 0 R >>\nstartxref\n{}\n%%EOF\n",
                objects.len() + 1,
                xref
            )
            .as_bytes(),
        );
        pdf
    }

    fn valid_archive() -> Vec<u8> {
        zip_bytes(&[
            ("metadata.json", br#"{"reference":"DEMO-1"}"#.to_vec()),
            ("photo.png", png(1200, 900)),
            ("word/notice.docx", minimal_docx()),
            ("docs/facture.pdf", minimal_pdf("Facture 2026")),
        ])
    }

    #[test]
    fn zip_valide_depose_tout_et_extrait_le_texte() {
        let mut sink = CollectSink { deposits: Vec::new() };
        let result = execute(&valid_archive(), &mut sink).unwrap();
        assert!(result.contains("\"ok\":true"));
        assert!(sink.deposits.iter().any(|(name, _)| name == "metadata.json"));
        assert!(sink.deposits.iter().any(|(name, _)| name == "photo.png"));
        assert!(sink
            .deposits
            .iter()
            .find(|(name, _)| name == "text/word/notice.docx.txt")
            .unwrap()
            .1
            .windows(12)
            .any(|window| window == b"Bonjour ZIP\n"));
        let pdf_text = String::from_utf8(
            sink.deposits
                .iter()
                .find(|(name, _)| name == "text/docs/facture.pdf.txt")
                .unwrap()
                .1
                .clone(),
        )
        .unwrap();
        assert!(pdf_text.contains("Facture 2026"), "{pdf_text:?}");
    }

    #[test]
    fn entree_json_base64_est_acceptee() {
        let archive = valid_archive();
        let encoded = {
            const TABLE: &[u8] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
            let mut out = String::new();
            for chunk in archive.chunks(3) {
                let b = [chunk[0], *chunk.get(1).unwrap_or(&0), *chunk.get(2).unwrap_or(&0)];
                out.push(TABLE[(b[0] >> 2) as usize] as char);
                out.push(TABLE[((b[0] & 3) << 4 | b[1] >> 4) as usize] as char);
                out.push(if chunk.len() > 1 { TABLE[((b[1] & 15) << 2 | b[2] >> 6) as usize] as char } else { '=' });
                out.push(if chunk.len() > 2 { TABLE[(b[2] & 63) as usize] as char } else { '=' });
            }
            out
        };
        let json = serde_json::to_vec(&encoded).unwrap();
        let mut sink = CollectSink { deposits: Vec::new() };
        let result = execute(&json, &mut sink).unwrap();
        assert!(result.contains("\"ok\":true"));
        assert_eq!(sink.deposits.len(), 6);
    }

    #[test]
    fn zip_slip_et_noms_dangereux_refuses_sans_depot() {
        for name in ["../x", "/etc/x", "..\\x", "C:/x", "a/../../x", "a/./b", "a//b"] {
            let archive = zip_bytes(&[("metadata.json", b"{}".to_vec()), (name, b"x".to_vec())]);
            let mut sink = CollectSink { deposits: Vec::new() };
            let error = execute(&archive, &mut sink).unwrap_err();
            assert_eq!(error.code, "ZIP_SLIP", "{name}");
            assert!(sink.deposits.is_empty(), "{name}");
        }
    }

    #[test]
    fn doublons_unicode_casse_refuses_sans_depot() {
        let archive = zip_bytes(&[
            ("metadata.json", b"{}".to_vec()),
            ("Caf\u{00e9}.pdf", minimal_pdf("a")),
            ("cafe\u{0301}.pdf", minimal_pdf("b")),
        ]);
        let mut sink = CollectSink { deposits: Vec::new() };
        assert_eq!(execute(&archive, &mut sink).unwrap_err().code, "ZIP_DUPLICATE");
        assert!(sink.deposits.is_empty());
    }

    #[test]
    fn image_trop_grande_refusee_sans_depot() {
        for (width, height) in [(30_000, 30_000), (10_000, 5_000)] {
            let archive = zip_bytes(&[
                ("metadata.json", b"{}".to_vec()),
                ("photo.png", png(width, height)),
            ]);
            let mut sink = CollectSink { deposits: Vec::new() };
            assert_eq!(execute(&archive, &mut sink).unwrap_err().code, "IMAGE_TOO_LARGE");
            assert!(sink.deposits.is_empty());
        }
    }

    #[test]
    fn json_invalide_et_absent_refuses_sans_depot() {
        for entries in [
            vec![("metadata.json", b"pas du json".to_vec())],
            vec![("photo.png", png(10, 10))],
        ] {
            let archive = zip_bytes(&entries);
            let mut sink = CollectSink { deposits: Vec::new() };
            let code = execute(&archive, &mut sink).unwrap_err().code;
            assert!(code == "JSON_INVALID" || code == "ZIP_NO_METADATA");
            assert!(sink.deposits.is_empty());
        }
    }

    #[test]
    fn docx_xxe_et_bombe_refuses_sans_depot() {
        let xxe = zip_bytes(&[
            ("metadata.json", b"{}".to_vec()),
            (
                "bad.docx",
                zip_bytes(&[(
                    "word/document.xml",
                    br#"<?xml version="1.0"?><!DOCTYPE w:document [<!ENTITY xxe SYSTEM "file:///etc/passwd">]><w:document xmlns:w="urn:w"><w:body><w:p><w:r><w:t>&xxe;</w:t></w:r></w:p></w:body></w:document>"#.to_vec(),
                )]),
            ),
        ]);
        let mut sink = CollectSink { deposits: Vec::new() };
        assert_eq!(execute(&xxe, &mut sink).unwrap_err().code, "DOCX_XXE");
        assert!(sink.deposits.is_empty());

        let bomb = zip_bytes(&[
            ("metadata.json", b"{}".to_vec()),
            (
                "bad.docx",
                zip_bytes(&[("word/document.xml", vec![b' '; MAX_XML_BYTES as usize + 1])]),
            ),
        ]);
        let mut sink = CollectSink { deposits: Vec::new() };
        assert_eq!(execute(&bomb, &mut sink).unwrap_err().code, "DOCX_BOMB");
        assert!(sink.deposits.is_empty());
    }

    #[test]
    fn corpus_pieges_refuses_sans_depot() {
        let cases = [
            ("zip-slip.zip", "ZIP_SLIP"),
            ("bomb-declared.zip", "ZIP_BOMB"),
            ("bomb-lying.zip", "ZIP_BOMB"),
            ("too-many.zip", "ZIP_TOO_MANY"),
            ("docx-xxe.zip", "DOCX_XXE"),
            ("docx-bomb.zip", "DOCX_BOMB"),
            ("pdf-flate-bomb.zip", "PDF_STREAM_BOMB"),
            ("image-large.zip", "IMAGE_TOO_LARGE"),
            ("no-metadata.zip", "ZIP_NO_METADATA"),
            ("unexpected-type.zip", "ZIP_UNEXPECTED_TYPE"),
            ("name-format.zip", "ZIP_SLIP"),
            ("name-unassigned.zip", "ZIP_SLIP"),
            ("name-utf16-long.zip", "ZIP_SLIP"),
            ("name-prefix.zip", "ZIP_DUPLICATE"),
            ("name-generated-long.zip", "ZIP_SLIP"),
            ("name-generated-collision.zip", "ZIP_DUPLICATE"),
            ("pdf-pages.zip", "PDF_TOO_MANY_PAGES"),
        ];
        for (name, expected) in cases {
            let mut sink = CollectSink { deposits: Vec::new() };
            let error = execute(&corpus(name), &mut sink).unwrap_err();
            assert_eq!(error.code, expected, "{name}");
            assert!(sink.deposits.is_empty(), "{name}");
        }
    }

    #[test]
    fn corpus_textes_vides_et_controles_respectent_le_contrat_hote() {
        for name in ["docx-empty.zip", "pdf-empty.zip"] {
            let mut sink = CollectSink { deposits: Vec::new() };
            let result = execute(&corpus(name), &mut sink).unwrap();
            assert!(result.contains("\"ok\":true"), "{name}: {result}");
            assert!(result.contains("\"text\":[]"), "{name}: {result}");
            assert!(result.contains("\"textExtracted\":false"), "{name}: {result}");
            assert!(!sink.deposits.iter().any(|(name, _)| name.starts_with("text/")), "{name}");
        }

        let mut sink = CollectSink { deposits: Vec::new() };
        let result = execute(&corpus("pdf-utf16-nul.zip"), &mut sink).unwrap();
        assert!(result.contains("\"ok\":true"), "{result}");
        let (_, data) = sink
            .deposits
            .iter()
            .find(|(name, _)| name == "text/docs/facture.pdf.txt")
            .unwrap();
        let text = String::from_utf8(data.clone()).unwrap();
        assert!(!text.as_bytes().contains(&0), "{text:?}");
        assert!(text.contains("Facture UTF-16"), "{text:?}");
        assert!(text.contains("A B"), "{text:?}");
    }

    #[test]
    fn base64_invalide_refuse_sans_depot() {
        let mut sink = CollectSink { deposits: Vec::new() };
        let error = execute(br#""***""#, &mut sink).unwrap_err();
        assert_eq!(error.code, "INPUT_BASE64");
        assert!(sink.deposits.is_empty());
    }

    #[test]
    fn textes_vides_ne_sont_pas_deposes() {
        for (name, source) in [
            ("empty.docx", docx_with_body("")),
            ("empty.pdf", pdf_with_content(b"BT ET".to_vec(), 1)),
        ] {
            let archive = zip_bytes(&[("metadata.json", b"{}".to_vec()), (name, source)]);
            let mut sink = CollectSink { deposits: Vec::new() };
            let result = execute(&archive, &mut sink).unwrap();
            assert!(result.contains("\"text\":[]"), "{result}");
            assert!(result.contains("\"textExtracted\":false"), "{result}");
            assert!(!sink.deposits.iter().any(|(name, _)| name.starts_with("text/")), "{name}");
        }
    }

    #[test]
    fn texte_pdf_utf16_et_nul_est_normalise_avant_depot() {
        let mut content = b"BT /F1 12 Tf 20 100 Td (".to_vec();
        content.extend_from_slice(&[0xfe, 0xff]);
        for unit in "Facture UTF-16".encode_utf16() {
            content.extend_from_slice(&unit.to_be_bytes());
        }
        content.extend_from_slice(b") Tj (A\0B) Tj ET");
        let archive = zip_bytes(&[
            ("metadata.json", b"{}".to_vec()),
            ("docs/facture.pdf", pdf_with_content(content, 1)),
        ]);
        let mut sink = CollectSink { deposits: Vec::new() };
        let result = execute(&archive, &mut sink).unwrap();
        assert!(result.contains("\"textExtracted\":true"), "{result}");
        let (_, data) = sink
            .deposits
            .iter()
            .find(|(name, _)| name == "text/docs/facture.pdf.txt")
            .unwrap();
        let text = String::from_utf8(data.clone()).unwrap();
        assert!(!text.as_bytes().contains(&0), "{text:?}");
        assert!(text.contains("Facture UTF-16"), "{text:?}");
        assert!(text.contains("A B"), "{text:?}");
    }

    #[test]
    fn noms_unicode_et_longueurs_utf16_suivent_l_hote() {
        for name in [
            "facture\u{0378}.pdf",   // UNASSIGNED
            "facture\u{13430}.pdf",  // FORMAT
            "facture\u{2028}.pdf",   // LINE_SEPARATOR
            "facture\u{e000}.pdf",   // PRIVATE_USE
        ] {
            assert!(!safe_deposit_name(name), "{name}");
            let archive = zip_bytes(&[("metadata.json", b"{}".to_vec()), (name, b"x".to_vec())]);
            let mut sink = CollectSink { deposits: Vec::new() };
            let error = execute(&archive, &mut sink).unwrap_err();
            assert_eq!(error.code, "ZIP_SLIP", "{name}");
            assert!(sink.deposits.is_empty(), "{name}");
        }

        let at_limit = format!("{}.pdf", "\u{1f600}".repeat(48)); // 100 unités UTF-16
        assert!(safe_deposit_name(&at_limit));
        let too_long = format!("{}.pdf", "\u{1f600}".repeat(49)); // 102 unités UTF-16
        assert!(!safe_deposit_name(&too_long));
        let archive = zip_bytes(&[("metadata.json", b"{}".to_vec()), (too_long.as_str(), b"x".to_vec())]);
        let mut sink = CollectSink { deposits: Vec::new() };
        assert_eq!(execute(&archive, &mut sink).unwrap_err().code, "ZIP_SLIP");
    }

    #[test]
    fn noms_fichier_dossier_et_texte_genere_ne_collisent_pas() {
        let mut names = DepositNames::new();
        assert!(names.add("a/b"));
        assert!(!names.add("a"));
        let mut names = DepositNames::new();
        assert!(names.add("a"));
        assert!(!names.add("a/b"));

        let archive = zip_bytes(&[
            ("metadata.json", b"{}".to_vec()),
            ("dossier", b"x".to_vec()),
            ("dossier/child.json", b"{}".to_vec()),
        ]);
        let mut sink = CollectSink { deposits: Vec::new() };
        assert_eq!(execute(&archive, &mut sink).unwrap_err().code, "ZIP_DUPLICATE");

        let long_pdf = format!("{}.pdf", "a".repeat(96));
        assert!(safe_deposit_name(&long_pdf));
        assert!(!safe_deposit_name(&text_name(&long_pdf)));
        let archive = zip_bytes(&[
            ("metadata.json", b"{}".to_vec()),
            (long_pdf.as_str(), minimal_pdf("x")),
        ]);
        let mut sink = CollectSink { deposits: Vec::new() };
        assert_eq!(execute(&archive, &mut sink).unwrap_err().code, "ZIP_SLIP");

        let archive = zip_bytes(&[
            ("metadata.json", b"{}".to_vec()),
            ("docs/facture.pdf", minimal_pdf("x")),
            ("text/docs/facture.pdf.txt/child.json", b"{}".to_vec()),
        ]);
        let mut sink = CollectSink { deposits: Vec::new() };
        assert_eq!(execute(&archive, &mut sink).unwrap_err().code, "ZIP_DUPLICATE");
    }

    #[test]
    fn taille_reelle_differente_de_la_taille_declaree_refusee() {
        for data in [b"a".as_slice(), b"abc".as_slice()] {
            let error = read_entry_capped(data, 10, 2).unwrap_err();
            assert_eq!(error.code, "ZIP_BOMB");
            assert!(error.message.contains("différente"), "{}", error.message);
        }
    }

    #[test]
    fn pdf_count_excessif_est_refuse_avant_l_arbre_des_pages() {
        let pdf = pdf_with_content(
            b"BT /F1 12 Tf 20 100 Td (x) Tj ET".to_vec(),
            MAX_PDF_PAGES + 1,
        );
        let error = pdf_text(&pdf).unwrap_err();
        assert_eq!(error.code, "PDF_TOO_MANY_PAGES");
    }
}
