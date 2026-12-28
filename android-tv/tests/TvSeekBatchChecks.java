package com.cloud.movie.tv;

public final class TvSeekBatchChecks {
    private static int checks;

    private static void check(boolean value, String description) {
        if (!value) throw new AssertionError(description);
        checks++;
    }

    public static void main(String[] args) {
        Object player = new Object(), other = new Object();
        TvSeekBatch batch = new TvSeekBatch();
        check(TvSeekBatch.IDLE_MS > 0, "finite idle window");
        check(batch.take(player, 1) == -1, "empty batch");

        // Consecutive physical taps use the pending target while the decoder is still at 60s.
        SeekGesture gesture = new SeekGesture();
        for (int i = 0; i < 6; i++) {
            gesture.begin(1, batch.position(player, 1, 60000), 600000, i * 100);
            gesture.advance(i * 100 + 50);
            batch.offer(player, 1, gesture.target, 600000);
            gesture.cancel();
        }
        check(batch.position(player, 1, 60000) == 150000, "six physical taps accumulate");
        check(batch.take(player, 1) == 150000, "one final physical seek");
        check(batch.take(player, 1) == -1, "no duplicate dispatch");

        for (int i = 0; i < 6; i++)
            check(
                    batch.relative(player, 1, 60000, 10000, 600000) == 70000 + i * 10000,
                    "phone deltas accumulate before decoder moves");
        check(batch.relative(player, 1, 60000, -20000, 600000) == 100000, "direction reversal");
        check(batch.take(player, 1) == 100000, "one final phone seek");
        check(batch.take(player, 1) == -1, "phone duplicate dispatch suppressed");

        gesture.begin(-1, 90000, 600000, 1000);
        gesture.advance(4500);
        check(gesture.target < 75000 && gesture.speed(4500) > 0, "held key accelerates");
        batch.offer(player, 1, gesture.target, 600000);
        int heldTarget = gesture.target;
        gesture.cancel();
        check(
                batch.relative(player, 1, 90000, 10000, 600000) == heldTarget + 10000,
                "phone delta follows held-key target");
        check(batch.take(other, 2) == -1, "late flush cannot seek a different player");
        check(batch.take(player, 1) == -1, "stale ownership discarded");
        batch.offer(player, 1, 10000, 600000);
        check(batch.take(player, 2) == -1, "reused player in new session is protected");
        check(batch.relative(player, 3, 5000, Long.MIN_VALUE, 600000) == 0, "lower bound");
        check(batch.take(player, 3) == 0, "zero seek is valid");
        check(batch.relative(player, 3, 5000, Long.MAX_VALUE, 600000) == 600000, "upper bound");
        check(batch.relative(player, 3, 5000, 1, 0) == -1, "unknown duration rejected");
        check(batch.take(player, 3) == 600000, "invalid request cannot erase prior intent");
        check(batch.relative(player, 3, 0, -10000, 600000) == 0, "lower bound no-op");
        check(batch.take(player, 3) == -1, "no-op does not trigger a seek");
        check(batch.relative(player, 3, 600000, 10000, 600000) == 600000, "upper bound no-op");
        check(batch.take(player, 3) == -1, "upper bound produces no extra save");
        System.out.println("PASS TvSeekBatchChecks (" + checks + " checks)");
    }
}
