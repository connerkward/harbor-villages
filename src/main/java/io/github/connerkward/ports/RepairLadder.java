package io.github.connerkward.ports;

/**
 * Graded repair for a port footprint that would land on water (pure). A candidate whose land side is short of dry ground is not
 * thrown away at once; it climbs a ladder, cheapest change first:
 * <ol>
 *   <li>SHIFT: move the whole template up to {@link #MAX_SHIFT} blocks inland, one block at a time;</li>
 *   <li>SWAP: replace it by the next smaller tier (same side), trying each smaller tier unshifted, then shifted;</li>
 *   <li>DROP: nothing fits on this side; the caller gives the side up and retries another one.</li>
 * </ol>
 * A port is one template, so "the piece and its children" are the whole port. The probe answers "does this tier at this inland
 * shift fit?" and is the caller's own check (the real fit test in {@link PortManager}, a stub in tests).
 */
final class RepairLadder {
    private RepairLadder() {}

    static final int MAX_SHIFT = 3;

    enum Rung { SHIFT, SWAP, DROP }

    /** The rung reached, the tier and inland shift that fit (tier 0 for DROP), and the probe's value for them. */
    record Outcome<T>(Rung rung, int tier, int shift, T fit) {}

    interface Probe<T> {
        /** @return the fit for {@code tier} moved {@code shift} blocks inland, or null if it does not fit. */
        T fit(int tier, int shift);
    }

    /**
     * Rung 1: the first inland shift (1..maxShift) at which {@code tier} fits, or null. Rung 2 (swap to the next smaller tier)
     * is the caller's next tier iteration on the same side; rung 3 (drop) is that loop running out of tiers.
     */
    static <T> Outcome<T> shiftInland(int tier, int maxShift, Probe<T> probe) {
        for (int s = 1; s <= maxShift; s++) {
            T f = probe.fit(tier, s);
            if (f != null) return new Outcome<>(Rung.SHIFT, tier, s, f);
        }
        return null;
    }

    /** The whole ladder in one call, for a caller that holds every tier at one spot: shift, then swap smaller, then DROP. */
    static <T> Outcome<T> climb(int tier, int maxShift, Probe<T> probe) {
        Outcome<T> o = shiftInland(tier, maxShift, probe);
        if (o != null) return o;
        for (int t = tier - 1; t >= 1; t--) {
            for (int s = 0; s <= maxShift; s++) {
                T f = probe.fit(t, s);
                if (f != null) return new Outcome<>(Rung.SWAP, t, s, f);
            }
        }
        return new Outcome<>(Rung.DROP, 0, 0, null);
    }
}
