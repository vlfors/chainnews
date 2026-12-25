package dev.vlfors.chainnews;

/**
 * Idle only when nothing is pending and nothing is in flight. Runnable work that stops
 * changing becomes STALLED. Leased work is in flight and is neither idle nor a stall.
 */
final class BenchmarkProgress {
    static final int QUIET_POLLS = 6;
    /**
     * Four minutes at the benchmark's ten-second poll. The provider budget is three
     * attempts of sixty seconds, so a shorter plateau declares that retry a stall.
     */
    static final int PLATEAU_POLLS = 24;

    private int quiet;
    private int plateau;

    /**
     * {@code runnable} is work that can be claimed now. {@code leased} is in flight and is neither idle nor a stall.
     */
    String observe(long runnable, long leased, long unextracted, boolean changed) {
        if (runnable == 0 && leased == 0 && unextracted == 0 && !changed) {
            quiet++;
            plateau = 0;
            return quiet >= QUIET_POLLS ? "IDLE" : "CONTINUE";
        }
        quiet = 0;
        if (runnable > 0 && !changed) {
            plateau++;
            return plateau >= PLATEAU_POLLS ? "STALLED" : "CONTINUE";
        }
        plateau = 0;
        return "CONTINUE";
    }
}
