package be.myrmacta.infrastructure.overlay;

import be.myrmacta.domain.overlay.model.OverlayDeposit;
import be.myrmacta.domain.overlay.model.OverlayFailure;
import be.myrmacta.domain.overlay.model.OverlayLimits;
import be.myrmacta.domain.overlay.model.OverlayManifest;
import be.myrmacta.domain.overlay.model.OverlayNames;
import be.myrmacta.domain.overlay.model.OverlayResult;
import be.myrmacta.domain.overlay.port.out.OverlayRuntimePort;
import com.dylibso.chicory.compiler.MachineFactoryCompiler;
import com.dylibso.chicory.runtime.HostFunction;
import com.dylibso.chicory.runtime.ImportValues;
import com.dylibso.chicory.runtime.Instance;
import com.dylibso.chicory.runtime.Machine;
import com.dylibso.chicory.wasm.Parser;
import com.dylibso.chicory.wasm.WasmModule;
import com.dylibso.chicory.wasm.types.ExternalType;
import com.dylibso.chicory.wasm.types.FunctionImport;
import com.dylibso.chicory.wasm.types.FunctionType;
import com.dylibso.chicory.wasm.types.MemoryLimits;
import com.dylibso.chicory.wasm.types.ValType;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;

/**
 * TODO §163 (D-OVERLAY-RUNTIME) — exécute les overlays WebAssembly dans la JVM avec Chicory, compilés en bytecode (AOT)
 * une fois au chargement : l'interpréteur est trop lent pour cet usage (mesuré 100 fois, issue #200) et n'est jamais utilisé.
 *
 * <p>Confinement : le module n'importe que {@code env.put} (API hôte v1) ; un import non fourni refuse l'instanciation.
 * Chaque appel a sa propre instance (aucun état entre deux appels), une mémoire plafonnée par les plafonds du manifeste
 * (un module qui déclare plus que le plafond est refusé au chargement : une instance ne doit jamais allouer plus que
 * prévu), un délai dur (interruption du fil, mesurée à moins d'une milliseconde) et des dépôts bornés en nombre, en octets
 * et en nom. Le nombre d'appels simultanés est borné ; au-delà, l'appel est refusé tout de suite ({@code BUSY}).
 *
 * <p>Tout ou rien : les dépôts ne sont rendus que si l'appel se termine normalement. Un dépôt hors règles (nom, nombre,
 * volume, doublon) fait échouer l'appel entier, même si l'overlay ignore le code de retour.
 *
 * <p>Contrat de l'invité (API hôte v1) : exports {@code memory}, {@code alloc(i32)->i32}, {@code dealloc(i32,i32)} et
 * {@code process(i32,i32)->i64} ; le résultat est {@code (adresse << 32) | longueur}. Import unique
 * {@code env.put(nom_ptr, nom_len, données_ptr, données_len)->i32} (0 = accepté).
 */
public final class ChicoryOverlayRuntime implements OverlayRuntimePort {

    static final String HOST_MODULE = "env";
    static final String PUT = "put";
    private static final FunctionType PUT_TYPE =
            FunctionType.of(List.of(ValType.I32, ValType.I32, ValType.I32, ValType.I32), List.of(ValType.I32));
    private static final FunctionType ALLOC_TYPE = FunctionType.of(List.of(ValType.I32), List.of(ValType.I32));
    private static final FunctionType DEALLOC_TYPE = FunctionType.of(List.of(ValType.I32, ValType.I32), List.of());
    private static final FunctionType PROCESS_TYPE = FunctionType.of(List.of(ValType.I32, ValType.I32), List.of(ValType.I64));

    /** Refus d'un module au chargement ; le message est fixe et ne recopie rien du module. */
    public static final class ModuleRejection extends RuntimeException {

        /** Raison du refus. */
        public enum Code {
            MODULE_INVALID,
            IMPORT_NOT_ALLOWED,
            EXPORT_MISSING,
            MEMORY_DECLARED_TOO_LARGE,
            ALREADY_LOADED
        }

        private final Code code;

        ModuleRejection(Code code) {
            super("overlay module rejected: " + code);
            this.code = code;
        }

        public Code code() {
            return code;
        }
    }

    private record Loaded(OverlayManifest manifest, WasmModule module, Function<Instance, Machine> machine, int declaredPages) {}

    private final Map<String, Loaded> loaded = new ConcurrentHashMap<>();
    private final Semaphore slots;
    private final ExecutorService workers = Executors.newCachedThreadPool(runnable -> {
        Thread t = new Thread(runnable, "overlay-call");
        t.setDaemon(true);
        return t;
    });

    /** @param maxConcurrent nombre maximal d'appels simultanés, tous overlays confondus */
    public ChicoryOverlayRuntime(int maxConcurrent) {
        if (maxConcurrent < 1 || maxConcurrent > 64) {
            throw new IllegalArgumentException("maxConcurrent must be between 1 and 64");
        }
        this.slots = new Semaphore(maxConcurrent);
    }

    /** Contrôle le module, le compile en bytecode et l'installe ; ne le remplace jamais en place. */
    public void load(VerifiedOverlay overlay) {
        String id = overlay.manifest().id();
        if (loaded.containsKey(id)) {
            throw new ModuleRejection(ModuleRejection.Code.ALREADY_LOADED);
        }
        WasmModule module;
        try {
            module = Parser.parse(overlay.wasm());
        } catch (RuntimeException e) {
            throw new ModuleRejection(ModuleRejection.Code.MODULE_INVALID);
        }
        checkImports(module);
        checkExports(module);
        int declared = declaredMemoryPages(module);
        if (declared > overlay.manifest().limits().memoryPages()) {
            throw new ModuleRejection(ModuleRejection.Code.MEMORY_DECLARED_TOO_LARGE);
        }
        Function<Instance, Machine> machine;
        try {
            machine = MachineFactoryCompiler.compile(module);
        } catch (RuntimeException e) {
            throw new ModuleRejection(ModuleRejection.Code.MODULE_INVALID);
        }
        if (loaded.putIfAbsent(id, new Loaded(overlay.manifest(), module, machine, declared)) != null) {
            throw new ModuleRejection(ModuleRejection.Code.ALREADY_LOADED);
        }
    }

    private static void checkImports(WasmModule module) {
        var imports = module.importSection();
        for (int i = 0; i < imports.importCount(); i++) {
            var imp = imports.getImport(i);
            boolean allowed = imp.importType() == ExternalType.FUNCTION
                    && HOST_MODULE.equals(imp.module())
                    && PUT.equals(imp.name())
                    && imp instanceof FunctionImport f
                    && PUT_TYPE.typesMatch(module.typeSection().getType(f.typeIndex()));
            if (!allowed) {
                throw new ModuleRejection(ModuleRejection.Code.IMPORT_NOT_ALLOWED);
            }
        }
    }

    private static void checkExports(WasmModule module) {
        var exports = module.exportSection();
        int importedFunctions = module.importSection().count(ExternalType.FUNCTION);
        Set<String> found = new HashSet<>();
        for (int i = 0; i < exports.exportCount(); i++) {
            var ex = exports.getExport(i);
            switch (ex.exportType()) {
                case MEMORY -> {
                    if (ex.name().equals("memory")) {
                        found.add("memory");
                    }
                }
                case FUNCTION -> {
                    FunctionType expected = switch (ex.name()) {
                        case "alloc" -> ALLOC_TYPE;
                        case "dealloc" -> DEALLOC_TYPE;
                        case "process" -> PROCESS_TYPE;
                        default -> null;
                    };
                    if (expected != null && ex.index() >= importedFunctions) {
                        FunctionType actual = module.functionSection().getFunctionType(ex.index() - importedFunctions, module.typeSection());
                        if (expected.typesMatch(actual)) {
                            found.add(ex.name());
                        }
                    }
                }
                default -> {
                    // autres exports ignorés : ils ne sont jamais appelés par l'hôte
                }
            }
        }
        if (!found.containsAll(Set.of("memory", "alloc", "dealloc", "process"))) {
            throw new ModuleRejection(ModuleRejection.Code.EXPORT_MISSING);
        }
    }

    private static int declaredMemoryPages(WasmModule module) {
        var memories = module.memorySection();
        if (memories.isEmpty() || memories.get().memoryCount() != 1) {
            throw new ModuleRejection(ModuleRejection.Code.EXPORT_MISSING);
        }
        return memories.get().getMemory(0).limits().initialPages();
    }

    @Override
    public Optional<OverlayManifest> manifest(String overlayId) {
        return Optional.ofNullable(loaded.get(overlayId)).map(Loaded::manifest);
    }

    @Override
    public List<OverlayManifest> installed() {
        List<OverlayManifest> all = new ArrayList<>();
        loaded.values().forEach(l -> all.add(l.manifest()));
        all.sort(Comparator.comparing(OverlayManifest::id));
        return List.copyOf(all);
    }

    @Override
    public OverlayResult invoke(String overlayId, byte[] input) {
        Loaded overlay = loaded.get(overlayId);
        if (overlay == null) {
            throw new OverlayFailure(OverlayFailure.Code.NOT_LOADED);
        }
        OverlayLimits limits = overlay.manifest().limits();
        if (input.length > limits.maxInputBytes()) {
            throw new OverlayFailure(OverlayFailure.Code.INPUT_TOO_LARGE);
        }
        if (!slots.tryAcquire()) {
            throw new OverlayFailure(OverlayFailure.Code.BUSY);
        }
        Future<OverlayResult> call;
        try {
            // Le créneau est rendu quand le fil de l'appel a vraiment fini, pas à l'échéance : un invité qui tarde à
            // s'arrêter ne permet donc jamais de dépasser le nombre d'appels simultanés prévu.
            call = workers.submit(() -> {
                try {
                    return run(overlay, limits, input);
                } finally {
                    slots.release();
                }
            });
        } catch (RuntimeException e) {
            slots.release();
            throw new OverlayFailure(OverlayFailure.Code.BUSY);
        }
        try {
            return call.get(limits.timeoutMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            call.cancel(true);
            throw new OverlayFailure(OverlayFailure.Code.TIMEOUT);
        } catch (InterruptedException e) {
            call.cancel(true);
            Thread.currentThread().interrupt();
            throw new OverlayFailure(OverlayFailure.Code.TIMEOUT);
        } catch (ExecutionException e) {
            throw map(e.getCause());
        }
    }

    private static OverlayFailure map(Throwable cause) {
        if (cause instanceof OverlayFailure f) {
            return f;
        }
        if (cause instanceof OutOfMemoryError) {
            return new OverlayFailure(OverlayFailure.Code.MEMORY);
        }
        if (cause instanceof com.dylibso.chicory.runtime.ChicoryInterruptedException) {
            return new OverlayFailure(OverlayFailure.Code.TIMEOUT);
        }
        return new OverlayFailure(OverlayFailure.Code.TRAP);
    }

    private OverlayResult run(Loaded overlay, OverlayLimits limits, byte[] input) {
        Deposits deposits = new Deposits(limits);
        HostFunction put = new HostFunction(HOST_MODULE, PUT, PUT_TYPE, (instance, args) -> {
            int rc = deposits.accept(instance.memory(), (int) args[0], (int) args[1], (int) args[2], (int) args[3]);
            return new long[] {rc};
        });
        Instance instance = Instance.builder(overlay.module())
                .withImportValues(ImportValues.builder().addFunction(put).build())
                .withMemoryLimits(new MemoryLimits(overlay.declaredPages(), limits.memoryPages()))
                .withMachineFactory(overlay.machine())
                .build();
        int ptr = (int) instance.export("alloc").apply(input.length)[0];
        instance.memory().write(ptr, input);
        long packed = instance.export("process").apply(ptr, input.length)[0];
        long address = packed >>> 32;
        long length = packed & 0xFFFFFFFFL;
        long memoryBytes = (long) instance.memory().pages() * 65_536L;
        if (length > limits.maxResultBytes() || address + length > memoryBytes) {
            throw new OverlayFailure(OverlayFailure.Code.RESULT_INVALID);
        }
        byte[] result = instance.memory().readBytes((int) address, (int) length);
        if (deposits.refused()) {
            throw new OverlayFailure(OverlayFailure.Code.DEPOSIT_REFUSED);
        }
        return new OverlayResult(result, deposits.collected());
    }

    /** Zone de transit d'un appel : applique les règles de dépôt et se souvient d'un refus. */
    private static final class Deposits {
        private final OverlayLimits limits;
        private final List<OverlayDeposit> items = new ArrayList<>();
        private final Set<String> names = new HashSet<>();
        private long bytes;
        private boolean refused;

        Deposits(OverlayLimits limits) {
            this.limits = limits;
        }

        int accept(com.dylibso.chicory.runtime.Memory memory, int namePtr, int nameLen, int dataPtr, int dataLen) {
            long memoryBytes = (long) memory.pages() * 65_536L;
            long nameEnd = (namePtr & 0xFFFFFFFFL) + (nameLen & 0xFFFFFFFFL);
            long dataEnd = (dataPtr & 0xFFFFFFFFL) + (dataLen & 0xFFFFFFFFL);
            long dataSize = dataLen & 0xFFFFFFFFL;
            if (refused
                    || (nameLen & 0xFFFFFFFFL) > OverlayNames.MAX_LENGTH * 4L
                    || nameEnd > memoryBytes
                    || dataEnd > memoryBytes
                    || items.size() >= limits.maxDeposits()
                    || bytes + dataSize > limits.maxDepositBytes()) {
                refused = true;
                return 1;
            }
            String name = new String(memory.readBytes(namePtr, nameLen), StandardCharsets.UTF_8);
            if (!OverlayNames.isSafeDepositName(name) || !names.add(name)) {
                refused = true;
                return 1;
            }
            items.add(new OverlayDeposit(name, memory.readBytes(dataPtr, dataLen)));
            bytes += dataSize;
            return 0;
        }

        boolean refused() {
            return refused;
        }

        List<OverlayDeposit> collected() {
            return List.copyOf(items);
        }
    }
}
