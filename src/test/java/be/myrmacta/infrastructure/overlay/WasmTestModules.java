package be.myrmacta.infrastructure.overlay;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/** Assembleur minimal de modules WebAssembly pour les tests des contrôles de chargement (aucun outil externe). */
final class WasmTestModules {

    private WasmTestModules() {}

    /** Module conforme : exports {@code alloc}, {@code dealloc}, {@code process} et {@code memory}, sans import. */
    static byte[] valid(int initialPages) {
        return build(initialPages, false, true, true, true);
    }

    /** Variante qui importe {@code env.net_connect}. */
    static byte[] withForeignImport(int initialPages) {
        return build(initialPages, true, true, true, true);
    }

    static byte[] withoutProcess(int initialPages) {
        return build(initialPages, false, false, true, true);
    }

    static byte[] withoutMemoryExport(int initialPages) {
        return build(initialPages, false, true, false, true);
    }

    static byte[] withWrongProcessType(int initialPages) {
        return build(initialPages, false, true, true, false);
    }

    private static byte[] build(int pages, boolean foreignImport, boolean process, boolean exportMemory, boolean processTypeOk) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(new byte[] {0, 'a', 's', 'm', 1, 0, 0, 0});
        // types : 0 = (i32)->i32 ; 1 = (i32,i32)->() ; 2 = (i32,i32)->i64 ; 3 = ()->i32
        section(out, 1, bytes(4, 0x60, 1, 0x7f, 1, 0x7f, 0x60, 2, 0x7f, 0x7f, 0, 0x60, 2, 0x7f, 0x7f, 1, 0x7e, 0x60, 0, 1, 0x7f));
        int base = 0;
        if (foreignImport) {
            ByteArrayOutputStream imp = new ByteArrayOutputStream();
            imp.write(1);
            name(imp, "env");
            name(imp, "net_connect");
            imp.writeBytes(bytes(0, 3));
            section(out, 2, imp.toByteArray());
            base = 1;
        }
        int functions = process ? 3 : 2;
        ByteArrayOutputStream fn = new ByteArrayOutputStream();
        fn.write(functions);
        fn.write(0);
        fn.write(1);
        if (process) {
            fn.write(processTypeOk ? 2 : 0);
        }
        section(out, 3, fn.toByteArray());
        section(out, 5, bytes(1, 0, pages));
        ByteArrayOutputStream ex = new ByteArrayOutputStream();
        ex.write(functions + (exportMemory ? 1 : 0));
        name(ex, "alloc");
        ex.writeBytes(bytes(0, base));
        name(ex, "dealloc");
        ex.writeBytes(bytes(0, base + 1));
        if (process) {
            name(ex, "process");
            ex.writeBytes(bytes(0, base + 2));
        }
        if (exportMemory) {
            name(ex, "memory");
            ex.writeBytes(bytes(2, 0));
        }
        section(out, 7, ex.toByteArray());
        ByteArrayOutputStream code = new ByteArrayOutputStream();
        code.write(functions);
        code.writeBytes(bytes(4, 0, 0x41, 0, 0x0b)); // alloc : i32.const 0
        code.writeBytes(bytes(2, 0, 0x0b)); // dealloc
        if (process) {
            if (processTypeOk) {
                code.writeBytes(bytes(4, 0, 0x42, 0, 0x0b)); // process : i64.const 0
            } else {
                code.writeBytes(bytes(4, 0, 0x41, 0, 0x0b)); // process (type i32->i32) : i32.const 0
            }
        }
        section(out, 10, code.toByteArray());
        return out.toByteArray();
    }

    private static void section(ByteArrayOutputStream out, int id, byte[] body) {
        out.write(id);
        out.write(body.length);
        out.writeBytes(body);
    }

    private static void name(ByteArrayOutputStream out, String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        out.write(b.length);
        out.writeBytes(b);
    }

    private static byte[] bytes(int... values) {
        byte[] b = new byte[values.length];
        for (int i = 0; i < values.length; i++) {
            b[i] = (byte) values[i];
        }
        return b;
    }
}
