package be.myrmacta.infrastructure.overlay;

import be.myrmacta.domain.promotion.port.out.UiValidator;
import com.dylibso.chicory.compiler.InterpreterFallback;
import com.dylibso.chicory.compiler.MachineFactoryCompiler;
import com.dylibso.chicory.runtime.Instance;
import com.dylibso.chicory.runtime.Machine;
import com.dylibso.chicory.wasm.Parser;
import com.dylibso.chicory.wasm.WasmModule;
import com.dylibso.chicory.wasm.types.ExternalType;
import com.dylibso.chicory.wasm.types.FunctionType;
import com.dylibso.chicory.wasm.types.MemoryLimits;
import com.dylibso.chicory.wasm.types.ValType;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Validateur d'interface applicative embarqué : un module WebAssembly fourni à l'exploitation (jamais commité), exécuté par Chicory
 * en bytecode (AOT), une instance neuve par appel. Même contrat d'ABI que les overlays, sans manifeste ni signature : exports
 * {@code memory}, {@code alloc(i32)->i32}, {@code dealloc(i32,i32)}, {@code process(i32,i32)->i64}, aucun import.
 *
 * <p>Entrée : {@code {"files": {chemin: texte}}}. Sortie : {@code {"valid": bool, "diagnostics": [{severity, code, file, line,
 * column, message}]}}. Échec fermé : une panne, un délai dépassé, une réponse illisible ou une entrée trop grande donnent une
 * interface refusée avec un message fixe, jamais un message du module ni un contenu de l'entrée.
 */
public final class ChicoryUiValidator implements UiValidator, AutoCloseable {

    public static final int MAX_DIAGNOSTICS = 20;
    public static final int MAX_DIAGNOSTIC_CHARS = 300;
    private static final int MAX_RESULT_BYTES = 1024 * 1024;
    private static final int MAX_TABLE_ENTRIES = 65_536;
    private static final int MAX_GLOBALS = 1_000;
    private static final int PAGE_BYTES = 65_536;

    private static final FunctionType ALLOC = FunctionType.of(List.of(ValType.I32), List.of(ValType.I32));
    private static final FunctionType DEALLOC = FunctionType.of(List.of(ValType.I32, ValType.I32), List.of());
    private static final FunctionType PROCESS = FunctionType.of(List.of(ValType.I32, ValType.I32), List.of(ValType.I64));

    /** Plafonds d'un appel (mémoire en pages de 64 Kio) et du module. */
    public record Limits(int memoryPages, long timeoutMillis, int maxConcurrent, int maxModuleBytes, int maxInputBytes) {

        public Limits(int memoryPages, long timeoutMillis, int maxConcurrent, int maxModuleBytes) {
            this(memoryPages, timeoutMillis, maxConcurrent, maxModuleBytes, 16 * 1024 * 1024);
        }
    }

    private final ObjectMapper mapper = JsonMapper.builder().build();
    private final WasmModule module;
    private final Function<Instance, Machine> machine;
    private final int declaredPages;
    private final Limits limits;
    private final Semaphore slots;
    private final ExecutorService workers;

    public ChicoryUiValidator(byte[] wasm, Limits limits) {
        this.limits = limits;
        if (wasm == null || wasm.length == 0 || wasm.length > limits.maxModuleBytes()) {
            throw new IllegalStateException("the interface validator module is empty or larger than " + limits.maxModuleBytes() + " bytes");
        }
        try {
            this.module = Parser.parse(wasm);
            checkNoImports(module);
            checkExports(module);
            checkTablesAndGlobals(module);
            this.declaredPages = declaredMemoryPages(module);
            if (declaredPages > limits.memoryPages()) {
                throw new IllegalStateException("the interface validator module declares more memory than allowed");
            }
            // l'interpréteur n'est jamais utilisé : un module qu'on ne peut pas compiler entièrement en bytecode est refusé
            this.machine = MachineFactoryCompiler.builder(module).withInterpreterFallback(InterpreterFallback.FAIL).compile();
        } catch (IllegalStateException e) {
            throw e;
        } catch (com.dylibso.chicory.wasm.ChicoryException e) {
            if (ChicoryOverlayRuntime.isFunctionTooLargeForJvmMethod(e)) {
                // motif distinct : le module est un WASM valide, c'est une fonction trop grande pour une méthode JVM
                throw new IllegalStateException("the interface validator module has a function too large to compile to Java bytecode (the interpreter is never used)", e);
            }
            throw new IllegalStateException("the interface validator module is not a valid WebAssembly module", e);
        } catch (RuntimeException | LinkageError | StackOverflowError e) {
            throw new IllegalStateException("the interface validator module is not a valid WebAssembly module", e);
        }
        this.slots = new Semaphore(limits.maxConcurrent());
        this.workers = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "ui-validator");
            t.setDaemon(true);
            return t;
        });
    }

    @Override
    public void close() {
        workers.shutdownNow();
    }

    @Override
    public Result validate(Map<String, String> files) {
        byte[] input;
        try {
            input = mapper.writeValueAsBytes(Map.of("files", files));
        } catch (RuntimeException e) {
            return failure("the interface could not be encoded");
        }
        if (input.length > limits.maxInputBytes()) {
            return failure("the interface is too large for the validator");
        }
        if (!slots.tryAcquire()) {
            return failure("the validator is busy");
        }
        Future<byte[]> call;
        try {
            call = workers.submit(() -> {
                try {
                    return run(input);
                } finally {
                    slots.release();
                }
            });
        } catch (RuntimeException e) {
            slots.release();
            return failure("the validator is not running");
        }
        try {
            return parse(call.get(limits.timeoutMillis(), TimeUnit.MILLISECONDS));
        } catch (TimeoutException e) {
            call.cancel(true);
            return failure("the validator exceeded its time limit");
        } catch (InterruptedException e) {
            call.cancel(true);
            Thread.currentThread().interrupt();
            return failure("the validator was interrupted");
        } catch (ExecutionException | RuntimeException e) {
            return failure("the validator failed");
        }
    }

    private byte[] run(byte[] input) {
        Instance instance = Instance.builder(module)
                .withMemoryLimits(new MemoryLimits(declaredPages, limits.memoryPages()))
                .withMachineFactory(machine)
                .build();
        int ptr = (int) instance.export("alloc").apply(input.length)[0];
        if (ptr == 0) {
            throw new IllegalStateException("allocation refused");
        }
        instance.memory().write(ptr, input);
        long packed = instance.export("process").apply(ptr, input.length)[0];
        long address = packed >>> 32;
        long length = packed & 0xFFFFFFFFL;
        long memoryBytes = (long) instance.memory().pages() * PAGE_BYTES;
        if (length > MAX_RESULT_BYTES || address + length > memoryBytes) {
            throw new IllegalStateException("invalid result bounds");
        }
        return instance.memory().readBytes((int) address, (int) length);
    }

    private Result parse(byte[] answer) {
        JsonNode root;
        try {
            root = mapper.readTree(answer);
        } catch (RuntimeException e) {
            return failure("the validator answer is not readable");
        }
        if (root == null || !root.path("valid").isBoolean() || !root.path("diagnostics").isArray()) {
            return failure("the validator answer is not readable");
        }
        List<String> errors = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        for (JsonNode d : root.get("diagnostics")) {
            // Seuls « warning » et « info » sont des avertissements : toute autre valeur (absente, inconnue, autre casse) bloque.
            String severity = d.path("severity").asString("");
            boolean error = !("warning".equals(severity) || "info".equals(severity));
            List<String> target = error ? errors : warnings;
            if (target.size() < MAX_DIAGNOSTICS) {
                target.add(format(d));
            }
        }
        if (!root.get("valid").asBoolean(false) && errors.isEmpty()) {
            errors.add("the validator refused the interface");
        }
        return errors.isEmpty() ? Result.valid(warnings) : new Result(true, errors, warnings);
    }

    private static String format(JsonNode d) {
        StringBuilder text = new StringBuilder(d.path("code").asString(""));
        String file = d.path("file").asString("");
        if (!file.isEmpty()) {
            text.append(' ').append(file);
            int line = d.path("line").asInt(0);
            if (line > 0) {
                text.append(':').append(line).append(':').append(d.path("column").asInt(0));
            }
        }
        String message = d.path("message").asString("");
        if (!message.isEmpty()) {
            text.append(' ').append(message);
        }
        String clean = text.toString().replaceAll("[\\p{Cc}\\p{Cf}]", " ").strip();
        return clean.length() > MAX_DIAGNOSTIC_CHARS ? clean.substring(0, MAX_DIAGNOSTIC_CHARS) : clean;
    }

    private static Result failure(String reason) {
        return Result.invalid(List.of("the interface validator failed: " + reason));
    }

    private static void checkNoImports(WasmModule module) {
        var imports = module.importSection();
        if (imports != null && imports.importCount() > 0) {
            throw new IllegalStateException("the interface validator module must not import anything");
        }
    }

    private static void checkExports(WasmModule module) {
        var exports = module.exportSection();
        Set<String> found = new HashSet<>();
        Map<String, FunctionType> expected = new LinkedHashMap<>();
        expected.put("alloc", ALLOC);
        expected.put("dealloc", DEALLOC);
        expected.put("process", PROCESS);
        for (int i = 0; i < exports.exportCount(); i++) {
            var export = exports.getExport(i);
            if (export.exportType() == ExternalType.MEMORY && export.name().equals("memory")) {
                found.add("memory");
            } else if (export.exportType() == ExternalType.FUNCTION && expected.containsKey(export.name())) {
                FunctionType actual = module.functionSection().getFunctionType(export.index(), module.typeSection());
                if (expected.get(export.name()).typesMatch(actual)) {
                    found.add(export.name());
                }
            }
        }
        if (!found.containsAll(Set.of("memory", "alloc", "dealloc", "process"))) {
            throw new IllegalStateException("the interface validator module lacks an expected export");
        }
    }

    private static void checkTablesAndGlobals(WasmModule module) {
        var tables = module.tableSection();
        long entries = 0;
        if (tables != null) {
            for (int i = 0; i < tables.tableCount(); i++) {
                var table = tables.getTable(i).limits();
                entries += Math.max(table.min(), table.max());
                if (table.max() < table.min() || entries > MAX_TABLE_ENTRIES) {
                    throw new IllegalStateException("the interface validator module declares too large a table");
                }
            }
        }
        var globals = module.globalSection();
        if (globals != null && globals.globalCount() > MAX_GLOBALS) {
            throw new IllegalStateException("the interface validator module declares too many globals");
        }
    }

    private static int declaredMemoryPages(WasmModule module) {
        var memories = module.memorySection();
        if (memories.isEmpty() || memories.get().memoryCount() != 1) {
            throw new IllegalStateException("the interface validator module must declare exactly one memory");
        }
        return memories.get().getMemory(0).limits().initialPages();
    }
}
