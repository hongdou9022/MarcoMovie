package com.cloud.movie.tv;

public final class TvBufferRecoveryClockChecks {
    private static int checks;

    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError(label);
        checks++;
    }

    public static void main(String[] args) {
        TvBufferRecoveryClock clock = new TvBufferRecoveryClock();
        check(!clock.observe(0, 10000, true, 0), "start at elapsed time zero");
        check(!clock.observe(7999, 10000, true, 0), "default threshold not reached");
        check(clock.observe(8000, 10000, true, 0), "default stall detected");
        clock.suspend();

        clock.observe(0, 10000, true, 1);
        check(clock.observe(5000, 10000, true, 1), "short threshold");
        clock.suspend();
        clock.observe(0, 10000, true, 2);
        check(!clock.observe(14999, 10000, true, 2), "long threshold");
        check(clock.observe(15000, 10000, true, 2), "long stall detected");
        check(!clock.observe(30000, 10000, true, 3), "disabled mode");

        clock.observe(0, 10000, true, 0);
        check(!clock.observe(8000, 16000, true, 0), "progress restarts observation");
        check(!clock.observe(15999, 16000, true, 0), "new window remains active");
        check(clock.observe(16000, 16000, true, 0), "later stall is detected");
        clock.suspend();
        clock.observe(0, 50000, true, 0);
        check(!clock.observe(7000, 50000, false, 0), "pause or seek suspends");
        check(!clock.observe(30000, 50000, true, 0), "resume starts a new window");
        check(!clock.observe(37000, 1000, true, 0), "backward seek restarts window");
        check(clock.observe(45000, 1000, true, 0), "stall after backward seek");
        clock.suspend();

        clock.observe(0, 0, true, 0);
        clock.end(3000, true);
        clock.observe(4000, 0, true, 0);
        clock.end(7000, true);
        clock.observe(8000, 0, true, 0);
        check(!clock.observe(10000, 0, true, 0), "rolling threshold is strict");
        check(!clock.observe(10001, 0, true, 0), "minimum three seconds for the current stall");
        check(clock.observe(11000, 0, true, 0), "repeated short stalls trigger recovery");
        clock.end(11000, false);
        clock.observe(12000, 0, true, 0);
        check(!clock.observe(17000, 0, true, 0), "ineligible interval clears history");
        clock.end(18000, true);
        clock.observe(80000, 0, true, 0);
        check(!clock.observe(85000, 0, true, 0), "expired history cannot trigger");
        check(!clock.observe(1, 0, true, 0), "clock reset starts a new window");
        System.out.println("PASS TV buffer recovery clock (" + checks + " checks)");
    }
}
