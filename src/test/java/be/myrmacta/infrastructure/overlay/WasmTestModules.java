package be.myrmacta.infrastructure.overlay;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/** Assembleur minimal de modules WebAssembly pour les tests des contrôles de chargement (aucun outil externe). */
final class WasmTestModules {

    private WasmTestModules() {}

    /** Module conforme : exports {@code alloc}, {@code dealloc}, {@code process} et {@code memory}, sans import. */
    static byte[] valid(int initialPages) {
        return build(initialPages, false, true, true, true, -1, -1);
    }

    /** Variante qui importe {@code env.net_connect}. */
    static byte[] withForeignImport(int initialPages) {
        return build(initialPages, true, true, true, true, -1, -1);
    }

    static byte[] withoutProcess(int initialPages) {
        return build(initialPages, false, false, true, true, -1, -1);
    }

    static byte[] withoutMemoryExport(int initialPages) {
        return build(initialPages, false, true, false, true, -1, -1);
    }

    static byte[] withWrongProcessType(int initialPages) {
        return build(initialPages, false, true, true, false, -1, -1);
    }

    /** Module conforme avec une table de {@code min} entrées au départ et {@code max} au plus ({@code -1} : sans maximum). */
    static byte[] withTable(int min, int max) {
        return build(1, false, true, true, true, min, max);
    }

    /**
     * Module conforme dont le corps de {@code process} est trop grand pour une méthode JVM : Chicory ne peut pas le
     * compiler en bytecode et doit le refuser au chargement (jamais de repli vers l'interpréteur, D-OVERLAY-RUNTIME).
     */
    static byte[] withHugeProcess(int instructions) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(new byte[] {0, 'a', 's', 'm', 1, 0, 0, 0});
        // types : 0 = (i32)->i32 ; 1 = (i32,i32)->() ; 2 = (i32,i32)->i64
        section(out, 1, bytes(3, 0x60, 1, 0x7f, 1, 0x7f, 0x60, 2, 0x7f, 0x7f, 0, 0x60, 2, 0x7f, 0x7f, 1, 0x7e));
        section(out, 3, bytes(3, 0, 1, 2));
        section(out, 5, bytes(1, 0, 1));
        ByteArrayOutputStream ex = new ByteArrayOutputStream();
        ex.write(4);
        name(ex, "alloc");
        ex.writeBytes(bytes(0, 0));
        name(ex, "dealloc");
        ex.writeBytes(bytes(0, 1));
        name(ex, "process");
        ex.writeBytes(bytes(0, 2));
        name(ex, "memory");
        ex.writeBytes(bytes(2, 0));
        section(out, 7, ex.toByteArray());
        ByteArrayOutputStream process = new ByteArrayOutputStream();
        process.write(0); // aucune déclaration de locale
        for (int i = 0; i < instructions; i++) {
            process.writeBytes(bytes(0x20, 0x00, 0x1a)); // local.get 0 ; drop
        }
        process.writeBytes(bytes(0x42, 0x00, 0x0b)); // i64.const 0 ; end
        ByteArrayOutputStream code = new ByteArrayOutputStream();
        code.write(3);
        code.writeBytes(bytes(4, 0, 0x41, 0, 0x0b)); // alloc : i32.const 0
        code.writeBytes(bytes(2, 0, 0x0b)); // dealloc
        writeLeb(code, process.size());
        code.writeBytes(process.toByteArray());
        section(out, 10, code.toByteArray());
        return out.toByteArray();
    }

    /** Module conforme déclarant {@code count} variables globales. */
    static byte[] withGlobals(int count) {
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        writeLeb(body, count);
        for (int i = 0; i < count; i++) {
            body.writeBytes(bytes(0x7f, 0, 0x41, 0, 0x0b)); // i32 immuable = 0
        }
        return build(1, false, true, true, true, -1, -1, body.toByteArray());
    }

    private static byte[] build(int pages, boolean foreignImport, boolean process, boolean exportMemory, boolean processTypeOk, int tableMin, int tableMax) {
        return build(pages, foreignImport, process, exportMemory, processTypeOk, tableMin, tableMax, null);
    }

    private static byte[] build(
            int pages, boolean foreignImport, boolean process, boolean exportMemory, boolean processTypeOk, int tableMin, int tableMax, byte[] globals) {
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
        if (tableMin >= 0) {
            ByteArrayOutputStream tb = new ByteArrayOutputStream();
            tb.write(1);
            tb.write(0x70);
            tb.write(tableMax >= 0 ? 1 : 0);
            writeLeb(tb, tableMin);
            if (tableMax >= 0) {
                writeLeb(tb, tableMax);
            }
            section(out, 4, tb.toByteArray());
        }
        section(out, 5, bytes(1, 0, pages));
        if (globals != null) {
            section(out, 6, globals);
        }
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

    private static void writeLeb(ByteArrayOutputStream out, int value) {
        int v = value;
        do {
            int b = v & 0x7f;
            v >>>= 7;
            out.write(v != 0 ? b | 0x80 : b);
        } while (v != 0);
    }

    private static void section(ByteArrayOutputStream out, int id, byte[] body) {
        out.write(id);
        writeLeb(out, body.length);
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
