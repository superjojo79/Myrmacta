package be.myrmacta.infrastructure.document;

import java.util.function.LongSupplier;

/** Horloge figée : les tests avancent les nanosecondes, sans {@link Thread#sleep}. */
public final class ManualClock implements LongSupplier {

    private long now;

    public ManualClock(long now) {
        this.now = now;
    }

    public void advance(long nanos) {
        now += nanos;
    }

    @Override
    public long getAsLong() {
        return now;
    }
}
