package be.myrmacta.infrastructure.overlay;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Assembleur minimal d'un module WebAssembly qui respecte le contrat du validateur embarqué (exports {@code memory}, {@code alloc},
 * {@code dealloc}, {@code process}, aucun import) et répond toujours le même JSON : aucun outil externe, aucun binaire commité.
 */
public final class UiValidatorTestModules {

    private static final int ANSWER_OFFSET = 1024;
    private static final int INPUT_OFFSET = 65536;

    private UiValidatorTestModules() {}

    /** Module qui répond {@code answer} quelle que soit l'entrée (mémoire de 4 pages, entrée écrite à 64 Kio). */
    public static byte[] answering(String answer) {
        return build(answer, false, false, false);
    }

    /** Module dont {@code alloc} refuse toujours (rend 0). */
    static byte[] refusingAlloc() {
        return build("{}", false, false, false, 0);
    }

    /** Module qui boucle sans fin dans {@code process}. */
    static byte[] looping() {
        return build("{}", true, false, false);
    }

    /** Module qui importe {@code env.net_connect} : refusé au chargement. */
    static byte[] withForeignImport() {
        return build("{}", false, true, false);
    }

    /** Module sans l'export {@code process} : refusé au chargement. */
    static byte[] withoutProcess() {
        return build("{}", false, false, true);
    }

    private static byte[] build(String answer, boolean loop, boolean foreignImport, boolean missingProcess) {
        return build(answer, loop, foreignImport, missingProcess, INPUT_OFFSET);
    }

    private static byte[] build(String answer, boolean loop, boolean foreignImport, boolean missingProcess, int allocAt) {
        byte[] data = answer.getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(new byte[] {0, 'a', 's', 'm', 1, 0, 0, 0});
        // types : 0 = (i32)->i32 ; 1 = (i32,i32)->() ; 2 = (i32,i32)->i64 ; 3 = ()->i32
        section(out, 1, bytes(4, 0x60, 1, 0x7f, 1, 0x7f, 0x60, 2, 0x7f, 0x7f, 0, 0x60, 2, 0x7f, 0x7f, 1, 0x7e, 0x60, 0, 1, 0x7f));
        int imported = 0;
        if (foreignImport) {
            ByteArrayOutputStream imp = new ByteArrayOutputStream();
            imp.write(1);
            name(imp, "env");
            name(imp, "net_connect");
            imp.writeBytes(bytes(0, 3));
            section(out, 2, imp.toByteArray());
            imported = 1;
        }
        int functions = missingProcess ? 2 : 3;
        ByteArrayOutputStream fn = new ByteArrayOutputStream();
        fn.write(functions);
        fn.write(0);
        fn.write(1);
        if (!missingProcess) {
            fn.write(2);
        }
        section(out, 3, fn.toByteArray());
        section(out, 5, bytes(1, 0, 4)); // une mémoire, minimum 4 pages
        ByteArrayOutputStream ex = new ByteArrayOutputStream();
        ex.write(missingProcess ? 3 : 4);
        name(ex, "memory");
        ex.writeBytes(bytes(2, 0));
        name(ex, "alloc");
        ex.writeBytes(bytes(0, imported));
        name(ex, "dealloc");
        ex.writeBytes(bytes(0, imported + 1));
        if (!missingProcess) {
            name(ex, "process");
            ex.writeBytes(bytes(0, imported + 2));
        }
        section(out, 7, ex.toByteArray());
        ByteArrayOutputStream code = new ByteArrayOutputStream();
        code.write(functions);
        ByteArrayOutputStream alloc = new ByteArrayOutputStream();
        alloc.write(0);
        alloc.write(0x41);
        writeSignedLeb(alloc, allocAt);
        alloc.write(0x0b);
        body(code, alloc);
        body(code, new ByteArrayOutputStream() {{ write(0); write(0x0b); }});
        if (!missingProcess) {
            ByteArrayOutputStream process = new ByteArrayOutputStream();
            process.write(0);
            if (loop) {
                process.writeBytes(bytes(0x03, 0x40, 0x0c, 0x00, 0x0b, 0x42, 0x00, 0x0b)); // loop { br 0 } ; i64.const 0
            } else {
                process.write(0x42);
                writeSignedLeb(process, ((long) ANSWER_OFFSET << 32) | data.length);
                process.write(0x0b);
            }
            body(code, process);
        }
        section(out, 10, code.toByteArray());
        ByteArrayOutputStream seg = new ByteArrayOutputStream();
        seg.write(1);
        seg.writeBytes(bytes(0, 0x41));
        writeSignedLeb(seg, ANSWER_OFFSET);
        seg.write(0x0b);
        writeLeb(seg, data.length);
        seg.writeBytes(data);
        section(out, 11, seg.toByteArray());
        return out.toByteArray();
    }

    private static void body(ByteArrayOutputStream code, ByteArrayOutputStream body) {
        writeLeb(code, body.size());
        code.writeBytes(body.toByteArray());
    }

    private static void section(ByteArrayOutputStream out, int id, byte[] content) {
        out.write(id);
        writeLeb(out, content.length);
        out.writeBytes(content);
    }

    private static void name(ByteArrayOutputStream out, String text) {
        byte[] b = text.getBytes(StandardCharsets.UTF_8);
        writeLeb(out, b.length);
        out.writeBytes(b);
    }

    private static void writeLeb(ByteArrayOutputStream out, long value) {
        long v = value;
        do {
            int b = (int) (v & 0x7f);
            v >>>= 7;
            out.write(v != 0 ? b | 0x80 : b);
        } while (v != 0);
    }

    private static void writeSignedLeb(ByteArrayOutputStream out, long value) {
        long v = value;
        boolean more = true;
        while (more) {
            int b = (int) (v & 0x7f);
            v >>= 7;
            more = !((v == 0 && (b & 0x40) == 0) || (v == -1 && (b & 0x40) != 0));
            out.write(more ? b | 0x80 : b);
        }
    }

    private static byte[] bytes(int... values) {
        byte[] b = new byte[values.length];
        for (int i = 0; i < values.length; i++) {
            b[i] = (byte) values[i];
        }
        return b;
    }
}
