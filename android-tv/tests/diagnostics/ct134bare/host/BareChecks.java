package com.cloud.movie.tv;

public final class BareChecks {
    private static int checks;

    private static void check(boolean ok) {
        if (!ok) throw new AssertionError("check " + (checks + 1));
        checks++;
    }

    private static void reject(String target, String probe, String consent, int api, String engine, String mode) {
        try {
            BareTiming.source(target, probe, consent, api, engine, mode);
            throw new AssertionError("unexpected route");
        } catch (IllegalArgumentException expected) {
            checks++;
        }
    }

    public static void main(String[] args) {
        String target = "local.ct139.tv", probe = "local.ct134bare.probe", consent = "ct134bare";
        for (int api : new int[]{23, 24, 32}) {
            for (String engine : new String[]{"exo", "movie"}) {
                for (String mode : new String[]{"audio", "video"}) {
                    String file = "audio".equals(mode) ? "a" : "v";
                    check(BareTiming.source(target, probe, consent, api, engine, mode)
                            .equals("http://127.0.0.1:18127/ct127-" + file + ".mp4"));
                }
            }
        }
        reject("other", probe, consent, 23, "movie", "audio");
        reject(target, "other", consent, 23, "movie", "audio");
        reject(target, probe, null, 23, "movie", "audio");
        reject(target, probe, consent, 25, "movie", "audio");
        reject(target, probe, consent, 23, "other", "audio");
        reject(target, probe, consent, 23, "exo", "mutedTrack");
        check(BareTiming.reached(true, 1, true, 50, 15001, 16000));
        check(BareTiming.reached(false, 0, true, 50, 15001, 16000));
        check(!BareTiming.reached(true, 0, true, 50, 15001, 16000));
        check(!BareTiming.reached(false, -1, true, 50, 15001, 16000));
        check(!BareTiming.reached(true, 1, false, 50, 15001, 16000));
        check(!BareTiming.reached(true, 1, true, -1, 15001, 16000));
        check(!BareTiming.reached(true, 1, true, 50, 15000, 16000));
        check(!BareTiming.reached(true, 1, true, 50, 15001, BareTiming.LIMIT + 1));

        BareTiming ui = new BareTiming(), play = new BareTiming();
        ui.sample(0, 100);
        check(ui.post(0) && !ui.post(1));
        ui.sample(50, 105);
        check(ui.post(500) && play.post(500));
        play.sample(502, 10);
        check(!ui.post(1000) && play.post(1000));
        play.sample(1001, 14);
        check(ui.report(1500).contains("delivered=1 wait=50 sentAt=0 waitGap=50 waitCpu=5 pending=1000"));
        ui.sample(15500, 112);
        check(ui.post(15999));
        ui.sample(16000, 120);
        check(ui.report(16000).equals("gap=15450 gapAt=50 gapCpu=7 cpu=20 from=0 to=16000 delivered=3"
                + " wait=15000 sentAt=500 waitGap=15450 waitCpu=7 pending=-1"));
        check(play.report(16000).equals("gap=499 gapAt=502 gapCpu=4 cpu=4 from=502 to=1001 delivered=2"
                + " wait=2 sentAt=500 waitGap=-1 waitCpu=-1 pending=-1"));
        BareTiming worker = new BareTiming();
        check(worker.report(0).contains("cpu=-1 from=-1 to=-1"));
        worker.sample(100, 1);
        check(worker.report(100).contains("cpu=-1 from=100 to=100"));
        worker.sample(3500, 4);
        check(worker.report(3500).equals("gap=3400 gapAt=100 gapCpu=3 cpu=3 from=100 to=3500"));
        System.out.println("PASS bare routes, output and independent clocks (" + checks + " checks)");
    }
}
