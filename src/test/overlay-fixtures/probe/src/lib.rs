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
        Some(b'T') => std::process::abort(),
        Some(b'R') => { let big = vec![7u8; 3 << 20]; let rc = deposit("out/big.bin", &big); out(&format!("{{\"ok\":true,\"rc\":{}}}", rc)) }
        _ => out("{\"ok\":false}"),
    }
}
