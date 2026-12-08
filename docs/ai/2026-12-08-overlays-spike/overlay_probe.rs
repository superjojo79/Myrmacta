#![no_std]
#[panic_handler] fn p(_: &core::panic::PanicInfo) -> ! { loop {} }
#[link(wasm_import_module = "env")] extern "C" { fn host_get(i: i32) -> i32; }
#[no_mangle] pub extern "C" fn add(a: i32, b: i32) -> i32 { a.wrapping_add(b) }
#[no_mangle] pub extern "C" fn spin() -> i32 { let mut x: i32 = 0; loop { x = unsafe { core::ptr::read_volatile(&x) }.wrapping_add(1); } }
#[no_mangle] pub extern "C" fn fib(n: i32) -> i32 { if n < 2 { n } else { fib(n-1).wrapping_add(fib(n-2)) } }
#[no_mangle] pub extern "C" fn grow(pages: i32) -> i32 { core::arch::wasm32::memory_grow(0, pages as usize) as i32 }
#[no_mangle] pub extern "C" fn call_host(i: i32) -> i32 { unsafe { host_get(i) } }
#[no_mangle] #[inline(never)] pub extern "C" fn deep(n: i32) -> i32 { if n == 0 { 0 } else { 1 + deep(n-1) + unsafe{core::ptr::read_volatile(&n)}*0 } }
