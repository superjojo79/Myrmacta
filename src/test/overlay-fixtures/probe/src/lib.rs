//! Overlay de test (TODO §163) : un comportement par premier octet de l'entrée.
//! Reconstruction : voir ../README.md ; le binaire est versionné dans src/test/resources/overlay/probe.wasm.
#[link(wasm_import_module = "env")]
extern "C" {
    fn put(name_ptr: *const u8, name_len: usize, data_ptr: *const u8, data_len: usize) -> i32;
}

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

fn out(s: &str) -> u64 {
    let mut b = s.as_bytes().to_vec();
    b.shrink_to_fit();
    let (p, n) = (b.as_mut_ptr() as u64, b.len() as u64);
    std::mem::forget(b);
    (p << 32) | n
}

fn deposit(name: &str, data: &[u8]) -> i32 {
    unsafe { put(name.as_ptr(), name.len(), data.as_ptr(), data.len()) }
}

/// E echo : dépose le reste de l'entrée sous « out/echo.txt », résultat {"ok":true}
/// S spin : boucle infinie
/// G grow : alloue des blocs de 1 Mio jusqu'à refus, résultat = nombre de blocs obtenus
/// M many : 1 000 dépôts de « out/NNNN.txt »
/// N nom  : dépôt sous le nom « ../evil »
/// B big  : résultat de 100 Ko
/// T trap : abandon (unreachable)
/// R refus: dépôt de 3 Mio, résultat = code de retour de l'hôte
/// P put brut : octets 1..17 = nom_ptr, nom_len, données_ptr, données_len (u32 petit-boutiste) transmis à l'hôte ;
///   un pointeur à 0 est remplacé par l'adresse d'un nom valide (« ok.txt », 6 octets) ou d'un contenu valide (1 octet)
/// D doublon : deux dépôts sous le même nom « out/dup.txt »
/// C compteur : variable statique incrémentée à chaque appel (une instance neuve par appel donne toujours 1)
/// K collision : dépôts « out/A.txt » puis « out/a.txt » (même dépôt sur un système insensible à la casse)
/// L longueur : dépôt sous un nom de n caractères « a » (n = octet 1)
/// Z taille : dépôt d'un contenu de n octets (n = u32 petit-boutiste, octets 1..5)
/// X adresse : résultat dont l'adresse est hors de la mémoire
/// U nom UTF-8 invalide : dépôt sous le nom d'octets 0xFF 0xFE
/// W boucles imbriquées : deux boucles finies mais astronomiques (aucune boucle « infinie » que le compilateur reconnaîtrait)
/// Y appels en boucle : boucle infinie dont chaque tour appelle une fonction non inlinée
/// Q allocations en boucle : boucle infinie qui alloue et libère sans fin (passe par `alloc`/`dealloc` du module)
/// { écho JSON : rend l'entrée telle quelle comme résultat (une entrée JSON objet commence par « { »)
/// F préfixe : dépôts « out/a » (un fichier) puis « out/a/b » (sous le même nom, vu comme un dossier)
/// g préfixe inverse : dépôts « out/a/b » puis « out/a » (le fichier prend le nom d'un dossier existant)
#[inline(never)]
fn step(x: u64) -> u64 { std::hint::black_box(x.wrapping_mul(6364136223846793005).wrapping_add(1)) }

#[no_mangle]
pub extern "C" fn process(ptr: *const u8, len: usize) -> u64 {
    let input = unsafe { std::slice::from_raw_parts(ptr, len) };
    match input.first().copied() {
        Some(b'E') => { deposit("out/echo.txt", &input[1..]); out("{\"ok\":true}") }
        Some(b'S') => { let mut x: u32 = 0; loop { x = unsafe { std::ptr::read_volatile(&x) }.wrapping_add(1); } }
        Some(b'G') => {
            let mut keep: Vec<Vec<u8>> = Vec::new();
            loop {
                let mut v: Vec<u8> = Vec::new();
                if v.try_reserve_exact(1 << 20).is_err() { break; }
                v.resize(1 << 20, 1);
                keep.push(v);
                if keep.len() > 100_000 { break; }
            }
            out(&format!("{{\"ok\":true,\"blocks\":{}}}", keep.len()))
        }
        Some(b'M') => { let mut last = 0; for i in 0..1000 { last = deposit(&format!("out/{:04}.txt", i), b"x"); if last != 0 { break; } } out(&format!("{{\"ok\":true,\"last\":{}}}", last)) }
        Some(b'N') => { let rc = deposit("../evil", b"x"); out(&format!("{{\"ok\":true,\"rc\":{}}}", rc)) }
        Some(b'B') => out(&"x".repeat(100_000)),
        Some(b'P') => {
            let w = |i: usize| u32::from_le_bytes([input[i], input[i + 1], input[i + 2], input[i + 3]]) as usize;
            let np = if w(1) == 0 { b"ok.txt".as_ptr() as usize } else { w(1) };
            let dp = if w(9) == 0 { b"x".as_ptr() as usize } else { w(9) };
            let rc = unsafe { put(np as *const u8, w(5), dp as *const u8, w(13)) };
            out(&format!("{{\"ok\":true,\"rc\":{}}}", rc))
        }
        Some(b'D') => { deposit("out/dup.txt", b"1"); let rc = deposit("out/dup.txt", b"2"); out(&format!("{{\"ok\":true,\"rc\":{}}}", rc)) }
        Some(b'C') => { static mut COUNT: u32 = 0; let n = unsafe { COUNT += 1; COUNT }; out(&format!("{{\"ok\":true,\"count\":{}}}", n)) }
        Some(b'K') => { deposit("out/A.txt", b"1"); let rc = deposit("out/a.txt", b"2"); out(&format!("{{\"ok\":true,\"rc\":{}}}", rc)) }
        Some(b'L') => { let name = "a".repeat(input[1] as usize); let rc = deposit(&name, b"x"); out(&format!("{{\"ok\":true,\"rc\":{}}}", rc)) }
        Some(b'Z') => { let n = u32::from_le_bytes([input[1], input[2], input[3], input[4]]) as usize; let data = vec![1u8; n]; let rc = deposit("out/size.bin", &data); out(&format!("{{\"ok\":true,\"rc\":{}}}", rc)) }
        Some(b'X') => (0x7FFF_FFF0u64 << 32) | 10,
        Some(b'U') => { let name = [0xFFu8, 0xFE]; let rc = unsafe { put(name.as_ptr(), 2, b"x".as_ptr(), 1) }; out(&format!("{{\"ok\":true,\"rc\":{}}}", rc)) }
        Some(b'W') => {
            let mut total: u64 = 0;
            for i in 0..u64::MAX { for j in 0..u64::MAX { total = std::hint::black_box(total.wrapping_add(i ^ j)); } }
            out(&format!("{{\"ok\":true,\"n\":{}}}", total))
        }
        Some(b'Y') => { let mut x: u64 = 0; loop { x = step(x); } }
        Some(b'Q') => { loop { let v: Vec<u8> = Vec::with_capacity(64); std::hint::black_box(&v); } }
        Some(b'F') => { deposit("out/a", b"1"); let rc = deposit("out/a/b", b"2"); out(&format!("{{\"ok\":true,\"rc\":{}}}", rc)) }
        Some(b'g') => { deposit("out/a/b", b"1"); let rc = deposit("out/a", b"2"); out(&format!("{{\"ok\":true,\"rc\":{}}}", rc)) }
        Some(b'{') => out(&String::from_utf8_lossy(input)),
        Some(b'T') => std::process::abort(),
        Some(b'R') => { let big = vec![7u8; 3 << 20]; let rc = deposit("out/big.bin", &big); out(&format!("{{\"ok\":true,\"rc\":{}}}", rc)) }
        _ => out("{\"ok\":false}"),
    }
}
