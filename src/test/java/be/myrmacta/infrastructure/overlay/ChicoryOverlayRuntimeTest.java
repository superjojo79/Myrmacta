package be.myrmacta.infrastructure.overlay;

import static be.myrmacta.infrastructure.overlay.OverlayTestSupport.probeWasm;
import static be.myrmacta.infrastructure.overlay.OverlayTestSupport.sha256;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import be.myrmacta.domain.overlay.model.OverlayFailure;
import be.myrmacta.domain.overlay.model.OverlayLimits;
import be.myrmacta.domain.overlay.model.OverlayManifest;
import be.myrmacta.domain.overlay.model.OverlayResult;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/** TODO §163 (D-OVERLAY-RUNTIME) — exécution confinée d'un overlay : délai, mémoire, dépôts, résultat, simultanéité. */
class ChicoryOverlayRuntimeTest {

    private static final byte[] WASM = probeWasm();

    private static OverlayLimits limits(int pages, long timeout, int in, int deposits, long depositBytes, int result) {
        return new OverlayLimits(pages, timeout, in, deposits, depositBytes, result);
    }

    private static final OverlayLimits ROOMY = limits(1_024, 5_000, 1_000_000, 50, 10_000_000, 65_536);

    private static VerifiedOverlay overlay(String id, OverlayLimits l) {
        return new VerifiedOverlay(new OverlayManifest(id, "1.0.0", 1, "acme", sha256(WASM), "", l), WASM);
    }

    private static ChicoryOverlayRuntime runtime(int maxConcurrent, OverlayLimits l) {
        ChicoryOverlayRuntime rt = new ChicoryOverlayRuntime(maxConcurrent);
        rt.load(overlay("probe", l));
        return rt;
    }

    private static byte[] in(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private static String text(byte[] b) {
        return new String(b, StandardCharsets.UTF_8);
    }

    private static OverlayFailure.Code failureOf(ChicoryOverlayRuntime rt, String input) {
        AtomicReference<OverlayFailure> failure = new AtomicReference<>();
        assertThatThrownBy(() -> rt.invoke("probe", in(input))).isInstanceOf(OverlayFailure.class).satisfies(e -> failure.set((OverlayFailure) e));
        return failure.get().code();
    }

    @Test
    void echoesTheInputAsADepositAndReturnsAResult() {
        OverlayResult r = runtime(2, ROOMY).invoke("probe", in("Ehello"));
        assertThat(text(r.result())).isEqualTo("{\"ok\":true}");
        assertThat(r.deposits()).hasSize(1);
        assertThat(r.deposits().get(0).name()).isEqualTo("out/echo.txt");
        assertThat(text(r.deposits().get(0).content())).isEqualTo("hello");
    }

    @Test
    void anOverlayLevelRefusalIsAResultNotAnException() {
        OverlayResult r = runtime(2, ROOMY).invoke("probe", in("?"));
        assertThat(text(r.result())).isEqualTo("{\"ok\":false}");
        assertThat(r.deposits()).isEmpty();
    }

    @Test
    void listsTheInstalledManifests() {
        ChicoryOverlayRuntime rt = runtime(2, ROOMY);
        assertThat(rt.installed()).extracting(OverlayManifest::id).containsExactly("probe");
        assertThat(rt.manifest("probe")).isPresent();
        assertThat(rt.manifest("absent")).isEmpty();
        assertThatThrownBy(() -> rt.invoke("absent", in("E"))).isInstanceOf(OverlayFailure.class)
                .satisfies(e -> assertThat(((OverlayFailure) e).code()).isEqualTo(OverlayFailure.Code.NOT_LOADED));
    }

    @Test
    void boundsTheInputSizeAtNAndNPlusOne() {
        ChicoryOverlayRuntime rt = runtime(2, limits(1_024, 5_000, 100, 50, 10_000_000, 65_536));
        assertThat(text(rt.invoke("probe", in("E" + "x".repeat(99))).result())).isEqualTo("{\"ok\":true}");
        assertThat(failureOf(rt, "E" + "x".repeat(100))).isEqualTo(OverlayFailure.Code.INPUT_TOO_LARGE);
    }

    @Test
    void interruptsAnInfiniteLoopAtTheDeadlineAndStaysUsable() {
        ChicoryOverlayRuntime rt = runtime(1, limits(1_024, 300, 1_000, 50, 10_000_000, 65_536));
        long t0 = System.nanoTime();
        assertThat(failureOf(rt, "S")).isEqualTo(OverlayFailure.Code.TIMEOUT);
        assertThat(Duration.ofNanos(System.nanoTime() - t0)).isLessThan(Duration.ofSeconds(5));
        awaitFreeSlot(rt);
        assertThat(text(rt.invoke("probe", in("Ex")).result())).isEqualTo("{\"ok\":true}");
    }

    @Test
    void capsTheMemoryOfOneCall() {
        ChicoryOverlayRuntime small = runtime(2, limits(64, 5_000, 1_000, 50, 10_000_000, 65_536));
        String r = text(small.invoke("probe", in("G")).result());
        int blocks = Integer.parseInt(r.replaceAll("\\D+(\\d+)\\D*", "$1"));
        assertThat(blocks).isBetween(1, 3); // 64 pages = 4 Mio : au plus 3 blocs de 1 Mio après le tas initial
        ChicoryOverlayRuntime roomy = runtime(2, limits(512, 5_000, 1_000, 50, 10_000_000, 65_536));
        int more = Integer.parseInt(text(roomy.invoke("probe", in("G")).result()).replaceAll("\\D+(\\d+)\\D*", "$1"));
        assertThat(more).isGreaterThan(blocks).isLessThanOrEqualTo(31);
    }

    @Test
    void failsTheWholeCallWhenADepositBreaksTheRules() {
        assertThat(failureOf(runtime(2, limits(1_024, 5_000, 1_000, 10, 10_000_000, 65_536)), "M")).isEqualTo(OverlayFailure.Code.DEPOSIT_REFUSED);
        assertThat(failureOf(runtime(2, ROOMY), "N")).isEqualTo(OverlayFailure.Code.DEPOSIT_REFUSED);
        assertThat(failureOf(runtime(2, limits(1_024, 5_000, 1_000, 50, 1_000_000, 65_536)), "R")).isEqualTo(OverlayFailure.Code.DEPOSIT_REFUSED);
    }

    @Test
    void boundsTheNumberOfDepositsAtNAndNPlusOne() {
        // « M » dépose 1 000 pièces et s'arrête au premier refus : exactement N acceptés, l'appel échoue au N+1.
        assertThat(runtime(2, limits(1_024, 5_000, 1_000, 1_000, 10_000_000, 65_536)).invoke("probe", in("M")).deposits()).hasSize(1_000);
        assertThat(failureOf(runtime(2, limits(1_024, 5_000, 1_000, 999, 10_000_000, 65_536)), "M")).isEqualTo(OverlayFailure.Code.DEPOSIT_REFUSED);
    }

    @Test
    void boundsTheResultSizeAtNAndNPlusOne() {
        assertThat(runtime(2, limits(1_024, 5_000, 1_000, 50, 10_000_000, 100_000)).invoke("probe", in("B")).result()).hasSize(100_000);
        assertThat(failureOf(runtime(2, limits(1_024, 5_000, 1_000, 50, 10_000_000, 99_999)), "B")).isEqualTo(OverlayFailure.Code.RESULT_INVALID);
    }

    @Test
    void anAbortedCallReturnsNoDepositAndNoGuestMessage() {
        AtomicReference<OverlayFailure> failure = new AtomicReference<>();
        assertThatThrownBy(() -> runtime(2, ROOMY).invoke("probe", in("T"))).isInstanceOf(OverlayFailure.class).satisfies(e -> failure.set((OverlayFailure) e));
        assertThat(failure.get().code()).isEqualTo(OverlayFailure.Code.TRAP);
        assertThat(failure.get().getCause()).isNull();
        assertThat(failure.get().getMessage()).isEqualTo("overlay call aborted");
    }

    @Test
    void refusesACallWhenTheConcurrencyBudgetIsSpent() throws Exception {
        ChicoryOverlayRuntime rt = runtime(1, limits(1_024, 1_500, 1_000, 50, 10_000_000, 65_536));
        CountDownLatch started = new CountDownLatch(1);
        AtomicReference<OverlayFailure.Code> first = new AtomicReference<>();
        Thread t = new Thread(() -> {
            started.countDown();
            try {
                rt.invoke("probe", in("S"));
            } catch (OverlayFailure f) {
                first.set(f.code());
            }
        });
        t.start();
        started.await();
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (rt.availableSlots() > 0 && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertThat(rt.availableSlots()).isZero();
        assertThat(failureOf(rt, "E")).isEqualTo(OverlayFailure.Code.BUSY);
        t.join(10_000);
        assertThat(first.get()).isEqualTo(OverlayFailure.Code.TIMEOUT);
        awaitFreeSlot(rt);
        assertThat(text(rt.invoke("probe", in("Ex")).result())).isEqualTo("{\"ok\":true}");
    }

    /** Le créneau n'est rendu que lorsque le fil interrompu a réellement fini : on l'attend (borné), sans pause fixe. */
    private static void awaitFreeSlot(ChicoryOverlayRuntime rt) {
        long giveUp = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (rt.availableSlots() < 1 && System.nanoTime() < giveUp) {
            Thread.onSpinWait();
        }
        assertThat(rt.availableSlots()).isEqualTo(1);
    }

    private static byte[] raw(char command, long a, long b, long c, long d) {
        java.nio.ByteBuffer buf = java.nio.ByteBuffer.allocate(17).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        buf.put((byte) command).putInt((int) a).putInt((int) b).putInt((int) c).putInt((int) d);
        return buf.array();
    }

    @Test
    void refusesHostCallsWhoseAddressesOrLengthsAreOutOfRangeOrUnsigned() {
        ChicoryOverlayRuntime rt = runtime(2, ROOMY);
        // contrôle positif : mêmes pointeurs par défaut, valeurs valides → accepté (sinon les refus ci-dessous ne prouveraient rien)
        assertThat(rt.invoke("probe", raw('P', 0, 6, 0, 1)).deposits()).extracting(d -> d.name()).containsExactly("ok.txt");
        long[][] bad = {
            {0xFFFFFFF0L, 6, 0, 1}, // nom hors mémoire (adresse haute, non signée)
            {0xFFFFFFFFL, 2, 0, 1}, // adresse + longueur déborde 32 bits
            {0, 801, 0, 1}, // nom de plus de 800 octets
            {0, 6, 0x7FFFFFF0L, 0x100}, // données hors mémoire
            {0, 6, 0, 0x80000000L}, // longueur de données négative si lue en signé
            {0, 6, 0xFFFFFFFFL, 1}, // données à la dernière adresse
        };
        for (long[] b : bad) {
            assertThatThrownBy(() -> rt.invoke("probe", raw('P', b[0], b[1], b[2], b[3])))
                    .as("put(%d, %d, %d, %d)", b[0], b[1], b[2], b[3])
                    .isInstanceOf(OverlayFailure.class)
                    .satisfies(e -> assertThat(((OverlayFailure) e).code()).isEqualTo(OverlayFailure.Code.DEPOSIT_REFUSED));
        }
    }

    @Test
    void refusesDuplicateNamesIncludingCaseAndInvalidUtf8() {
        ChicoryOverlayRuntime rt = runtime(2, ROOMY);
        for (String cmd : new String[] {"D", "K", "U", "F", "g"}) {
            assertThat(failureOf(rt, cmd)).as(cmd).isEqualTo(OverlayFailure.Code.DEPOSIT_REFUSED);
        }
    }

    @Test
    void boundsTheNameLengthAndTheDepositVolumeAtNAndNPlusOne() {
        ChicoryOverlayRuntime rt = runtime(2, limits(1_024, 5_000, 1_000, 50, 1_000, 65_536));
        // un segment de 100 caractères passe, de 101 est refusé
        assertThat(failureOf(rt, new String(new char[] {'L', (char) 101}))).isEqualTo(OverlayFailure.Code.DEPOSIT_REFUSED);
        assertThat(rt.invoke("probe", in(new String(new char[] {'L', (char) 100}))).deposits()).hasSize(1);
        byte[] atLimit = {'Z', (byte) 0xE8, 0x03, 0, 0}; // 1 000 octets
        byte[] over = {'Z', (byte) 0xE9, 0x03, 0, 0}; // 1 001 octets
        assertThat(rt.invoke("probe", atLimit).deposits().get(0).size()).isEqualTo(1_000);
        assertThatThrownBy(() -> rt.invoke("probe", over)).isInstanceOf(OverlayFailure.class)
                .satisfies(e -> assertThat(((OverlayFailure) e).code()).isEqualTo(OverlayFailure.Code.DEPOSIT_REFUSED));
    }

    @Test
    void refusesAResultWhoseAddressIsOutsideTheMemory() {
        assertThat(failureOf(runtime(2, ROOMY), "X")).isEqualTo(OverlayFailure.Code.RESULT_INVALID);
    }

    @Test
    void everyCallGetsAFreshInstanceWithoutStateFromThePreviousOne() {
        ChicoryOverlayRuntime rt = runtime(2, ROOMY);
        assertThat(text(rt.invoke("probe", in("C")).result())).contains("\"count\":1");
        assertThat(text(rt.invoke("probe", in("C")).result())).contains("\"count\":1");
    }

    @Test
    void aCallCancelledBeforeItsThreadStartsGivesItsSlotBack() throws Exception {
        // Le fil de l'appel ne démarre pas avant l'échéance (pool occupé) : le créneau ne doit pas être perdu pour toujours.
        ExecutorService busy = Executors.newSingleThreadExecutor();
        CountDownLatch release = new CountDownLatch(1);
        busy.submit(() -> {
            release.await();
            return null;
        });
        ChicoryOverlayRuntime rt = new ChicoryOverlayRuntime(1, busy);
        rt.load(overlay("probe", limits(1_024, 100, 1_000, 50, 10_000_000, 65_536)));
        assertThat(failureOf(rt, "E")).isEqualTo(OverlayFailure.Code.TIMEOUT);
        assertThat(rt.availableSlots()).isEqualTo(1);
        release.countDown();
        assertThat(text(rt.invoke("probe", in("Ex")).result())).isEqualTo("{\"ok\":true}");
        busy.shutdownNow();
    }

    @Test
    void closingTheRuntimeStopsItsWorkers() {
        ChicoryOverlayRuntime rt = runtime(1, limits(1_024, 5_000, 1_000, 50, 10_000_000, 65_536));
        rt.invoke("probe", in("Ex"));
        rt.close();
        assertThat(failureOf(rt, "E")).isEqualTo(OverlayFailure.Code.BUSY);
    }

    // --- Interruption du code compilé en bytecode (AOT) : quelle que soit la forme de la boucle, le délai l'arrête. ---

    @Test
    void interruptsEveryShapeOfRunawayLoopAtTheDeadlineAndStaysUsable() {
        // W : boucles imbriquées ; Y : chaque tour appelle une fonction ; Q : chaque tour passe par l'allocateur du module
        for (String cmd : new String[] {"W", "Y", "Q"}) {
            ChicoryOverlayRuntime rt = runtime(1, limits(1_024, 300, 1_000, 50, 10_000_000, 65_536));
            long t0 = System.nanoTime();
            assertThat(failureOf(rt, cmd)).as(cmd).isEqualTo(OverlayFailure.Code.TIMEOUT);
            assertThat(Duration.ofNanos(System.nanoTime() - t0)).as(cmd).isLessThan(Duration.ofSeconds(5));
            awaitFreeSlot(rt);
            assertThat(text(rt.invoke("probe", in("Ex")).result())).as(cmd).isEqualTo("{\"ok\":true}");
        }
    }

    @Test
    void aCallerThatIsInterruptedStopsTheGuestAndGivesItsSlotBack() {
        ChicoryOverlayRuntime rt = runtime(1, limits(1_024, 30_000, 1_000, 50, 10_000_000, 65_536));
        Thread.currentThread().interrupt();
        try {
            assertThat(failureOf(rt, "S")).isEqualTo(OverlayFailure.Code.TIMEOUT);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
        awaitFreeSlot(rt);
        assertThat(text(rt.invoke("probe", in("Ex")).result())).isEqualTo("{\"ok\":true}");
    }

    @Test
    void interruptsManyRunawayCallsInARowWithoutLeakingSlotsOrThreads() {
        ChicoryOverlayRuntime rt = runtime(1, limits(1_024, 100, 1_000, 50, 10_000_000, 65_536));
        for (int i = 0; i < 10; i++) {
            assertThat(failureOf(rt, "S")).isEqualTo(OverlayFailure.Code.TIMEOUT);
            awaitFreeSlot(rt);
        }
        assertThat(text(rt.invoke("probe", in("Ex")).result())).isEqualTo("{\"ok\":true}");
    }

    // --- Plafond de simultanéité par overlay : un overlay lent ne prend pas tout le budget de l'instance. ---

    private static ChicoryOverlayRuntime twoOverlays(int maxConcurrent, int perOverlay, OverlayLimits l) {
        ChicoryOverlayRuntime rt = new ChicoryOverlayRuntime(maxConcurrent, perOverlay);
        rt.load(overlay("probe", l));
        rt.load(overlay("other", l));
        return rt;
    }

    @Test
    void anOverlayCannotTakeMoreThanItsOwnShareOfTheConcurrencyBudget() throws Exception {
        ChicoryOverlayRuntime rt = twoOverlays(2, 1, limits(1_024, 2_000, 1_000, 50, 10_000_000, 65_536));
        Thread slow = new Thread(() -> {
            try {
                rt.invoke("probe", in("S"));
            } catch (OverlayFailure ignored) {
                // TIMEOUT attendu
            }
        });
        slow.start();
        long giveUp = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (rt.availableSlots() > 1 && System.nanoTime() < giveUp) {
            Thread.sleep(10);
        }
        assertThat(rt.availableSlots()).isEqualTo(1);
        // le même overlay est refusé alors qu'il reste un créneau d'instance...
        assertThatThrownBy(() -> rt.invoke("probe", in("Ex"))).isInstanceOf(OverlayFailure.class)
                .satisfies(e -> assertThat(((OverlayFailure) e).code()).isEqualTo(OverlayFailure.Code.BUSY));
        // ...et un autre overlay passe avec ce créneau
        assertThat(text(rt.invoke("other", in("Ex")).result())).isEqualTo("{\"ok\":true}");
        slow.join(10_000);
        awaitFreeSlots(rt, 2);
        assertThat(text(rt.invoke("probe", in("Ex")).result())).isEqualTo("{\"ok\":true}");
    }

    @Test
    void aRefusedCallOnABusyOverlayDoesNotConsumeAnInstanceSlot() throws Exception {
        ChicoryOverlayRuntime rt = twoOverlays(2, 1, limits(1_024, 1_500, 1_000, 50, 10_000_000, 65_536));
        Thread slow = new Thread(() -> {
            try {
                rt.invoke("probe", in("S"));
            } catch (OverlayFailure ignored) {
                // TIMEOUT attendu
            }
        });
        slow.start();
        long giveUp = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (rt.availableSlots() > 1 && System.nanoTime() < giveUp) {
            Thread.sleep(10);
        }
        for (int i = 0; i < 20; i++) {
            assertThat(failureOf(rt, "E")).isEqualTo(OverlayFailure.Code.BUSY);
        }
        assertThat(rt.availableSlots()).isEqualTo(1);
        slow.join(10_000);
        awaitFreeSlots(rt, 2);
    }

    @Test
    void theOverlayCapCanBeRaisedButNeverAboveTheInstanceBudget() {
        assertThatThrownBy(() -> new ChicoryOverlayRuntime(2, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ChicoryOverlayRuntime(2, 65)).isInstanceOf(IllegalArgumentException.class);
        ChicoryOverlayRuntime rt = new ChicoryOverlayRuntime(2, 5); // plafond d'overlay > budget : le budget d'instance reste maître
        rt.load(overlay("probe", ROOMY));
        assertThat(rt.availableSlots()).isEqualTo(2);
    }

    @Test
    void theOverlayIsFreeAgainByTheTimeItsInstanceSlotIsGivenBack() {
        // L'appel suivant est lancé à l'instant exact où le créneau d'instance est rendu : l'overlay ne doit plus être occupé.
        AtomicReference<ChicoryOverlayRuntime> rt = new AtomicReference<>();
        AtomicBoolean probed = new AtomicBoolean();
        AtomicReference<Object> next = new AtomicReference<>();
        ExecutorService workers = Executors.newCachedThreadPool();
        rt.set(new ChicoryOverlayRuntime(1, 1, workers, permits -> new Semaphore(permits) {
            @Override
            public void release() {
                super.release();
                if (probed.compareAndSet(false, true)) {
                    try {
                        next.set(text(rt.get().invoke("probe", in("Ex")).result()));
                    } catch (OverlayFailure f) {
                        next.set(f.code());
                    }
                }
            }
        }));
        rt.get().load(overlay("probe", ROOMY));
        rt.get().invoke("probe", in("Ex"));
        workers.close(); // attend la fin du fil qui rend le créneau
        assertThat(next.get()).isEqualTo("{\"ok\":true}");
    }

    private static void awaitFreeSlots(ChicoryOverlayRuntime rt, int expected) {
        long giveUp = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (rt.availableSlots() < expected && System.nanoTime() < giveUp) {
            Thread.onSpinWait();
        }
        assertThat(rt.availableSlots()).isEqualTo(expected);
    }

    // --- Retrait à chaud (D-OVERLAY-ADMIN) ---

    @Test
    void unloadMakesTheOverlayUnavailableAndIsFalseTheSecondTime() {
        ChicoryOverlayRuntime rt = runtime(2, ROOMY);
        assertThat(rt.unload("probe")).isTrue();
        assertThat(rt.installed()).isEmpty();
        assertThat(failureOf(rt, "Ex")).isEqualTo(OverlayFailure.Code.NOT_LOADED);
        assertThat(rt.unload("probe")).isFalse();
    }

    @Test
    void unloadWhereRemovesOnlyTheMatchingOverlaysSortedById() {
        ChicoryOverlayRuntime rt = twoOverlays(2, 1, ROOMY);
        assertThat(rt.unloadWhere(m -> m.id().equals("nobody"))).isEmpty();
        assertThat(rt.unloadWhere(m -> m.signer().equals("acme"))).containsExactly("other", "probe");
        assertThat(rt.installed()).isEmpty();
    }

    @Test
    void anOverlayReloadedAfterAnUnloadKeepsItsConcurrencyCounter() throws Exception {
        ChicoryOverlayRuntime rt = runtime(2, limits(1_024, 2_000, 1_000, 50, 10_000_000, 65_536));
        Thread slow = new Thread(() -> {
            try {
                rt.invoke("probe", in("S"));
            } catch (OverlayFailure ignored) {
                // TIMEOUT attendu
            }
        });
        slow.start();
        long giveUp = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (rt.availableSlots() > 1 && System.nanoTime() < giveUp) {
            Thread.sleep(10);
        }
        // l'ancien chargement est encore en cours : retirer puis recharger ne doit pas donner un second créneau à l'overlay
        assertThat(rt.unload("probe")).isTrue();
        rt.load(overlay("probe", limits(1_024, 2_000, 1_000, 50, 10_000_000, 65_536)));
        assertThat(failureOf(rt, "Ex")).isEqualTo(OverlayFailure.Code.BUSY);
        slow.join(10_000);
        awaitFreeSlots(rt, 2);
        assertThat(text(rt.invoke("probe", in("Ex")).result())).isEqualTo("{\"ok\":true}");
    }
}
