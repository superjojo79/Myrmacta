package be.myrmacta.infrastructure.overlay;

import be.myrmacta.domain.overlay.model.DepositNameSet;
import be.myrmacta.domain.overlay.model.OverlayDeposit;
import be.myrmacta.domain.overlay.model.OverlayFailure;
import be.myrmacta.domain.overlay.model.OverlayLimits;
import be.myrmacta.domain.overlay.model.OverlayManifest;
import be.myrmacta.domain.overlay.model.OverlayNames;
import be.myrmacta.domain.overlay.model.OverlayResult;
import be.myrmacta.domain.overlay.port.out.OverlayRuntimePort;
import com.dylibso.chicory.compiler.InterpreterFallback;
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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.function.IntFunction;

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
 * volume, doublon, y compris par la casse ou la normalisation Unicode) abandonne l'appel à l'instant même ({@code
 * DEPOSIT_REFUSED}) : un invité ne peut ni ignorer le refus, ni continuer à calculer pour rien.
 *
 * <p>Contrat de l'invité (API hôte v1) : exports {@code memory}, {@code alloc(i32)->i32}, {@code dealloc(i32,i32)} et
 * {@code process(i32,i32)->i64} ; le résultat est {@code (adresse << 32) | longueur}. Import unique
 * {@code env.put(nom_ptr, nom_len, données_ptr, données_len)->i32} (rend 0 ; un refus n'est pas rendu, il abandonne l'appel).
 */
public final class ChicoryOverlayRuntime implements OverlayRuntimePort, AutoCloseable {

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
            TABLE_TOO_LARGE,
            TOO_MANY_GLOBALS,
            ALREADY_LOADED,
            FUNCTION_TOO_LARGE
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

    private record Loaded(
            OverlayManifest manifest, WasmModule module, Function<Instance, Machine> machine, int declaredPages, Semaphore own) {}

    /** Une table ou une variable globale n'est pas de la mémoire linéaire : elle échappe au plafond de pages, donc elle a le sien. */
    static final int MAX_TABLE_ENTRIES = 65_536;

    static final int MAX_GLOBALS = 1_000;

    private final Map<String, Loaded> loaded = new ConcurrentHashMap<>();
    /**
     * Créneau par identifiant, jamais retiré : un retrait suivi d'un rechargement ne remet pas le compteur à zéro, donc ne
     * permet pas de dépasser le plafond de simultanéité de l'overlay avec les appels encore en cours de l'ancien chargement.
     */
    private final Map<String, Semaphore> ownSlots = new ConcurrentHashMap<>();
    private final Semaphore slots;
    private final int maxPerOverlay;
    private final ExecutorService workers;

    /** Un overlay peut occuper au plus un créneau, quel que soit le budget de l'instance. */
    public static final int DEFAULT_MAX_PER_OVERLAY = 1;

    /** @param maxConcurrent nombre maximal d'appels simultanés, tous overlays confondus */
    public ChicoryOverlayRuntime(int maxConcurrent) {
        this(maxConcurrent, DEFAULT_MAX_PER_OVERLAY);
    }

    /**
     * @param maxConcurrent nombre maximal d'appels simultanés, tous overlays confondus
     * @param maxPerOverlay nombre maximal d'appels simultanés d'un même overlay : un overlay lent ou appelé en rafale ne prend
     *     jamais tout le budget de l'instance (le budget d'instance reste le plafond de la somme)
     */
    public ChicoryOverlayRuntime(int maxConcurrent, int maxPerOverlay) {
        this(maxConcurrent, maxPerOverlay, Executors.newCachedThreadPool(runnable -> {
            Thread t = new Thread(runnable, "overlay-call");
            t.setDaemon(true);
            return t;
        }));
    }

    /** Variante des tests : le pool de fils d'appel est fourni (pour le rendre lent, occupé ou fermé). */
    ChicoryOverlayRuntime(int maxConcurrent, ExecutorService workers) {
        this(maxConcurrent, DEFAULT_MAX_PER_OVERLAY, workers);
    }

    ChicoryOverlayRuntime(int maxConcurrent, int maxPerOverlay, ExecutorService workers) {
        this(maxConcurrent, maxPerOverlay, workers, Semaphore::new);
    }

    /** Variante des tests : le sémaphore d'instance est fourni (pour observer l'instant où un créneau est rendu). */
    ChicoryOverlayRuntime(int maxConcurrent, int maxPerOverlay, ExecutorService workers, IntFunction<Semaphore> instanceSlots) {
        if (maxConcurrent < 1 || maxConcurrent > 64) {
            throw new IllegalArgumentException("maxConcurrent must be between 1 and 64");
        }
        if (maxPerOverlay < 1 || maxPerOverlay > 64) {
            throw new IllegalArgumentException("maxPerOverlay must be between 1 and 64");
        }
        this.maxPerOverlay = maxPerOverlay;
        this.slots = instanceSlots.apply(maxConcurrent);
        this.workers = workers;
    }

    /** Créneaux d'appel libres à cet instant. */
    int availableSlots() {
        return slots.availablePermits();
    }

    /**
     * Une {@code ChicoryException} de compilation dont la cause (directe ou enveloppée) est une méthode JVM trop grande :
     * repli {@code FAIL} sur une fonction du module, ou méthode générée trop grande. Les autres causes (saut arrière
     * inattendu, opcode non géré par le compilateur — source Chicory 1.7.5) ne sont pas ce motif.
     */
    static boolean isFunctionTooLargeForJvmMethod(Throwable e) {
        for (Throwable c = e; c != null; c = c.getCause()) {
            if (c instanceof org.objectweb.asm.MethodTooLargeException) {
                return true;
            }
        }
        return false;
    }

    /** Arrête les fils d'appel (interrompt ceux en cours) ; plus aucun appel n'est accepté ensuite. */
    @Override
    public void close() {
        workers.shutdownNow();
    }

    /** Contrôle le module, le compile en bytecode et l'installe ; ne le remplace jamais en place. */
    public synchronized void load(VerifiedOverlay overlay) {
        String id = overlay.manifest().id();
        if (loaded.containsKey(id)) {
            throw new ModuleRejection(ModuleRejection.Code.ALREADY_LOADED);
        }
        try {
            WasmModule module = Parser.parse(overlay.wasm());
            checkImports(module);
            checkExports(module);
            checkTablesAndGlobals(module);
            int declared = declaredMemoryPages(module);
            if (declared > overlay.manifest().limits().memoryPages()) {
                throw new ModuleRejection(ModuleRejection.Code.MEMORY_DECLARED_TOO_LARGE);
            }
            Function<Instance, Machine> machine;
            try {
                machine = MachineFactoryCompiler.builder(module)
                        // l'interpréteur n'est jamais utilisé : un module qu'on ne peut pas compiler entièrement en bytecode
                        // (fonction trop grande pour une méthode JVM) est refusé au chargement, pas replié sur l'interpréteur
                        .withInterpreterFallback(InterpreterFallback.FAIL)
                        .compile();
            } catch (com.dylibso.chicory.wasm.ChicoryException e) {
                // motif distinct pour l'opérateur : le module est un WASM valide, c'est sa taille qui dépasse les limites JVM.
                // Les autres refus du compilateur (saut arrière inattendu, opcode non géré) ne portent pas ce motif et
                // restent des modules refusés (MODULE_INVALID) par le garde-fou général.
                if (isFunctionTooLargeForJvmMethod(e)) {
                    throw new ModuleRejection(ModuleRejection.Code.FUNCTION_TOO_LARGE);
                }
                throw e;
            }
            loaded.put(id, new Loaded(overlay.manifest(), module, machine, declared, ownSlots.computeIfAbsent(id, k -> new Semaphore(maxPerOverlay))));
        } catch (ModuleRejection r) {
            throw r;
        } catch (RuntimeException | LinkageError | StackOverflowError e) {
            // Un module signé mais mal formé (index hors bornes, compilation impossible) est refusé, jamais propagé :
            // le chargement ne doit pas pouvoir faire échouer le démarrage de l'instance.
            throw new ModuleRejection(ModuleRejection.Code.MODULE_INVALID);
        }
    }

    /**
     * Retire de la mémoire l'overlay de cet identifiant ; rend faux s'il n'est pas chargé. Les appels en cours vont à leur
     * terme avec l'ancien chargement ; aucun nouvel appel ne le trouve.
     */
    public synchronized boolean unload(String overlayId) {
        return loaded.remove(overlayId) != null;
    }

    /** Retire de la mémoire tout overlay dont le manifeste satisfait le critère ; rend leurs identifiants, triés. */
    public synchronized List<String> unloadWhere(java.util.function.Predicate<OverlayManifest> criterion) {
        List<String> removed = new ArrayList<>();
        for (Loaded l : List.copyOf(loaded.values())) {
            if (criterion.test(l.manifest()) && loaded.remove(l.manifest().id(), l)) {
                removed.add(l.manifest().id());
            }
        }
        java.util.Collections.sort(removed);
        return List.copyOf(removed);
    }

    private static void checkTablesAndGlobals(WasmModule module) {
        var tables = module.tableSection();
        long entries = 0;
        if (tables != null) {
            for (int i = 0; i < tables.tableCount(); i++) {
                var limits = tables.getTable(i).limits();
                // le maximum compte : une table peut grandir jusqu'à lui à l'exécution (table.grow)
                entries += Math.max(limits.min(), limits.max());
                if (limits.max() < limits.min() || entries > MAX_TABLE_ENTRIES) {
                    throw new ModuleRejection(ModuleRejection.Code.TABLE_TOO_LARGE);
                }
            }
        }
        var globals = module.globalSection();
        if (globals != null && globals.globalCount() > MAX_GLOBALS) {
            throw new ModuleRejection(ModuleRejection.Code.TOO_MANY_GLOBALS);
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
        // Créneau de l'overlay d'abord : un refus ne prend alors rien au budget de l'instance.
        if (!overlay.own().tryAcquire()) {
            throw new OverlayFailure(OverlayFailure.Code.BUSY);
        }
        if (!slots.tryAcquire()) {
            overlay.own().release();
            throw new OverlayFailure(OverlayFailure.Code.BUSY);
        }
        // Le créneau est rendu quand le fil de l'appel a vraiment fini, pas à l'échéance : un invité qui tarde à
        // s'arrêter ne permet donc jamais de dépasser le nombre d'appels simultanés prévu. Si l'appel est annulé avant que
        // son fil ait démarré (pool occupé, démarrage à froid), le fil n'exécutera jamais son « finally » : c'est alors
        // l'appelant qui rend le créneau. Le drapeau désigne, une seule fois, qui le rend.
        AtomicBoolean claimed = new AtomicBoolean();
        Future<OverlayResult> call;
        try {
            call = workers.submit(() -> {
                if (!claimed.compareAndSet(false, true)) {
                    return null;
                }
                try {
                    return run(overlay, limits, input);
                } finally {
                    release(overlay);
                }
            });
        } catch (RuntimeException e) {
            release(overlay);
            throw new OverlayFailure(OverlayFailure.Code.BUSY);
        }
        try {
            return call.get(limits.timeoutMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            cancel(call, claimed, overlay);
            throw new OverlayFailure(OverlayFailure.Code.TIMEOUT);
        } catch (InterruptedException e) {
            cancel(call, claimed, overlay);
            Thread.currentThread().interrupt();
            throw new OverlayFailure(OverlayFailure.Code.TIMEOUT);
        } catch (ExecutionException e) {
            throw map(e.getCause());
        }
    }

    private void cancel(Future<OverlayResult> call, AtomicBoolean claimed, Loaded overlay) {
        call.cancel(true);
        if (claimed.compareAndSet(false, true)) {
            release(overlay);
        }
    }

    /**
     * Ordre significatif : l'overlay d'abord, l'instance ensuite. Un créneau d'instance visible comme libre garantit ainsi
     * que l'overlay qui l'occupait accepte déjà un nouvel appel (l'ordre inverse laissait une fenêtre de {@code BUSY}).
     */
    private void release(Loaded overlay) {
        overlay.own().release();
        slots.release();
    }

    private static OverlayFailure map(Throwable cause) {
        for (Throwable t = cause; t != null; t = t.getCause()) {
            if (t instanceof OverlayFailure f) {
                return f;
            }
            if (t instanceof OutOfMemoryError) {
                return new OverlayFailure(OverlayFailure.Code.MEMORY);
            }
            if (t instanceof com.dylibso.chicory.runtime.ChicoryInterruptedException) {
                return new OverlayFailure(OverlayFailure.Code.TIMEOUT);
            }
            if (t.getCause() == t) {
                break;
            }
        }
        return new OverlayFailure(OverlayFailure.Code.TRAP);
    }

    private OverlayResult run(Loaded overlay, OverlayLimits limits, byte[] input) {
        Deposits deposits = new Deposits(limits);
        HostFunction put = new HostFunction(HOST_MODULE, PUT, PUT_TYPE, (instance, args) -> {
            deposits.accept(instance.memory(), (int) args[0], (int) args[1], (int) args[2], (int) args[3]);
            return new long[] {0};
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
        return new OverlayResult(result, deposits.collected());
    }

    /** Zone de transit d'un appel : applique les règles de dépôt et se souvient d'un refus. */
    private static final class Deposits {
        private final OverlayLimits limits;
        private final List<OverlayDeposit> items = new ArrayList<>();
        private final DepositNameSet names = new DepositNameSet();
        private long bytes;

        Deposits(OverlayLimits limits) {
            this.limits = limits;
        }

        /** Accepte le dépôt ou abandonne l'appel entier : un invité qui ignore un refus ne continue pas à calculer pour rien. */
        void accept(com.dylibso.chicory.runtime.Memory memory, int namePtr, int nameLen, int dataPtr, int dataLen) {
            long memoryBytes = (long) memory.pages() * 65_536L;
            long nameEnd = (namePtr & 0xFFFFFFFFL) + (nameLen & 0xFFFFFFFFL);
            long dataEnd = (dataPtr & 0xFFFFFFFFL) + (dataLen & 0xFFFFFFFFL);
            long dataSize = dataLen & 0xFFFFFFFFL;
            if ((nameLen & 0xFFFFFFFFL) > OverlayNames.MAX_LENGTH * 4L
                    || nameEnd > memoryBytes
                    || dataEnd > memoryBytes
                    || items.size() >= limits.maxDeposits()
                    || bytes + dataSize > limits.maxDepositBytes()) {
                throw new OverlayFailure(OverlayFailure.Code.DEPOSIT_REFUSED);
            }
            // décodage strict : un nom en UTF-8 invalide est refusé, pas « réparé » par des U+FFFD
            String name;
            try {
                name = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(memory.readBytes(namePtr, nameLen))).toString();
            } catch (java.nio.charset.CharacterCodingException e) {
                throw new OverlayFailure(OverlayFailure.Code.DEPOSIT_REFUSED);
            }
            if (!OverlayNames.isSafeDepositName(name) || !names.add(name)) {
                throw new OverlayFailure(OverlayFailure.Code.DEPOSIT_REFUSED);
            }
            items.add(new OverlayDeposit(name, memory.readBytes(dataPtr, dataLen)));
            bytes += dataSize;
        }

        List<OverlayDeposit> collected() {
            return List.copyOf(items);
        }
    }
}
