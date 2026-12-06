package be.myrmacta.infrastructure.document;

import java.lang.reflect.Method;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.InvocationInterceptor;
import org.junit.jupiter.api.extension.ReflectiveInvocationContext;
import org.opentest4j.AssertionFailedError;

/**
 * Borne chaque test : un mutant qui boucle (curseur qui recule, garde-fou retiré) fait échouer le test par une
 * assertion, avant le délai de PIT. Le fil est démon et arrêté : il ne reste pas à tourner dans le minion.
 */
public final class BoundedTestExecution implements InvocationInterceptor {

    /** Sous le délai constant de PIT (4 s) : l'échec est une assertion, pas un {@code TIMED_OUT}. */
    static final long LIMIT_MILLIS = 2_000L;

    @Override
    public void interceptTestMethod(
            Invocation<Void> invocation,
            ReflectiveInvocationContext<Method> invocationContext,
            ExtensionContext extensionContext)
            throws Throwable {
        bound(invocation);
    }

    @Override
    public void interceptTestTemplateMethod(
            Invocation<Void> invocation,
            ReflectiveInvocationContext<Method> invocationContext,
            ExtensionContext extensionContext)
            throws Throwable {
        bound(invocation);
    }

    @SuppressWarnings("deprecation") // Thread.stop arrête un mutant qui ignore l'interruption
    private static void bound(Invocation<Void> invocation) throws Throwable {
        Throwable[] error = new Throwable[1];
        Thread worker = new Thread(() -> {
            try {
                invocation.proceed();
            } catch (Throwable thrown) {
                error[0] = thrown;
            }
        }, "bounded-test");
        worker.setDaemon(true);
        worker.start();
        worker.join(LIMIT_MILLIS);
        if (worker.isAlive()) {
            worker.interrupt();
            try {
                worker.stop();
            } catch (UnsupportedOperationException jdk20Plus) {
                // JDK 20+ : Thread.stop n'existe plus ; le fil démon reste, mais l'échec reste franc.
            }
            worker.join(200L);
            throw new AssertionFailedError(
                    "le test n'a pas terminé en " + LIMIT_MILLIS + " ms");
        }
        if (error[0] != null) {
            throw error[0];
        }
    }
}
