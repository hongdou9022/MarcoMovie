package com.cloud.movie.tv;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Set;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicInteger;

/** Invokes the actual dialog request path without constructing Android views. */
public final class TvLiveEpgRecoveryChecks {
    private static int checks;

    private static Object allocate(Class<?> type) throws Exception {
        Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
        Field singleton = unsafeClass.getDeclaredField("theUnsafe");
        singleton.setAccessible(true);
        return unsafeClass
                .getMethod("allocateInstance", Class.class)
                .invoke(singleton.get(null), type);
    }

    private static void field(Object owner, String name, Object value) throws Exception {
        Field field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(owner, value);
    }

    private static void check(boolean value, String label) {
        if (!value) throw new AssertionError(label);
        checks++;
    }

    private static Object call(Object target, String name, Class<?>[] types, Object... args)
            throws Exception {
        Method method = target.getClass().getDeclaredMethod(name, types);
        method.setAccessible(true);
        return method.invoke(target, args);
    }

    public static void main(String[] args) throws Exception {
        Object dialog = allocate(TvLiveEpgDialog.class);
        Set<Integer> fetched = new HashSet<>();
        field(dialog, "diypFetchedDays", fetched);
        field(dialog, "refusedDays", new HashSet<Integer>());
        for (String name : new String[] {"diypPendingDays", "diypFailedDays"}) {
            try {
                field(dialog, name, new HashSet<Integer>());
            } catch (NoSuchFieldException beforeFix) {
            }
        }
        field(dialog, "modal", allocate(TvLiveModal.class));
        Method fetch =
                TvLiveEpgDialog.class.getDeclaredMethod(
                        "fetchPerChannelDay", int.class, boolean.class);
        fetch.setAccessible(true);
        fetch.invoke(dialog, 2, false);
        check(
                !fetched.contains(2),
                "a rejected channel EPG request must not mark the dialog date fetched");
        fetch.invoke(dialog, 2, false);
        check(!fetched.contains(2), "returning to a failed date must remain retryable");
        check(
                !(Boolean) call(dialog, "shouldFetchPerChannelDay", new Class<?>[] {int.class}, 2),
                "a failure render does not start an automatic retry loop");
        check(
                "节目单加载失败，可重试"
                        .equals(
                                call(
                                        dialog,
                                        "perChannelDayMessage",
                                        new Class<?>[] {int.class},
                                        2)),
                "failed dates expose the retry message rather than an empty schedule");
        call(dialog, "selectPerChannelDay", new Class<?>[] {int.class}, 2);
        check(
                (Boolean) call(dialog, "shouldFetchPerChannelDay", new Class<?>[] {int.class}, 2),
                "switching back to a failed date permits another request");
        check(
                (Boolean)
                        call(
                                dialog,
                                "beginPerChannelDay",
                                new Class<?>[] {int.class, boolean.class},
                                2,
                                false),
                "a failed date can begin a new request");
        check(
                !(Boolean)
                        call(
                                dialog,
                                "beginPerChannelDay",
                                new Class<?>[] {int.class, boolean.class},
                                2,
                                true),
                "repeated retry presses cannot duplicate an in-flight date request");
        call(
                dialog,
                "completePerChannelDay",
                new Class<?>[] {int.class, LiveEpgService.ChannelProgramsResult.class},
                2,
                LiveEpgService.ChannelProgramsResult.success(Collections.emptyList()));
        check(
                fetched.contains(2),
                "only a successful result marks its date fetched, including valid empty data");
        check(
                !(Boolean) call(dialog, "shouldFetchPerChannelDay", new Class<?>[] {int.class}, 2),
                "a successful empty date does not repeatedly request the provider");
        check(
                (Boolean)
                        call(
                                dialog,
                                "beginPerChannelDay",
                                new Class<?>[] {int.class, boolean.class},
                                2,
                                true),
                "the explicit retry action can refresh a completed date");
        call(
                dialog,
                "completePerChannelDay",
                new Class<?>[] {int.class, LiveEpgService.ChannelProgramsResult.class},
                2,
                LiveEpgService.ChannelProgramsResult.failure("failed"));
        check(
                !fetched.contains(2),
                "a failed refresh removes completed status so recovery remains possible");
        call(
                dialog,
                "completePerChannelDay",
                new Class<?>[] {int.class, LiveEpgService.ChannelProgramsResult.class},
                2,
                LiveEpgService.ChannelProgramsResult.failure(LiveEpgService.Issue.REFUSED.label));
        check(
                ((String) call(dialog, "perChannelDayMessage", new Class<?>[] {int.class}, 2))
                        .contains("授权"),
                "rejected schedule offers an authorized alternative and a manual retry");
        check(
                (Boolean)
                        call(
                                dialog,
                                "beginPerChannelDay",
                                new Class<?>[] {int.class, boolean.class},
                                2,
                                true),
                "manual retry still works after a denial");
        LiveEpgService.Guide guide = new LiveEpgService.Guide();
        check(
                TvLiveEpgDialog.scheduleStatus(false, false, false, null, null, true)
                        .contains("未提供"),
                "missing declaration is a distinct state");
        check(
                TvLiveEpgDialog.scheduleStatus(true, false, false, null, guide, true)
                        .contains("没有记录"),
                "empty XMLTV is distinct from a failed request");
        guide.addProgram("one", new LiveEpgService.Program("A", "", 1L, 2L));
        check(
                TvLiveEpgDialog.scheduleStatus(true, false, false, null, guide, true)
                        .contains("匹配"),
                "unmatched channel is distinct from an empty date");
        check(
                TvLiveEpgDialog.scheduleStatus(true, false, false, null, guide, false)
                        .contains("日期"),
                "matched channel communicates selected-day gaps");
        check(
                TvLiveEpgDialog.scheduleStatus(false, false, false, "内嵌", null, true)
                        .contains("内嵌"),
                "inline programme survives an absent XMLTV declaration");
        check(
                TvLiveEpgDialog.retainedNotice(true, true, true, false).contains("拒绝")
                        && TvLiveEpgDialog.retainedNotice(true, true, true, false).contains("保留")
                        && TvLiveEpgDialog.retainedNotice(true, false, false, false).isEmpty(),
                "403 with existing rows explains retention and clears after recovery");
        check(
                TvLiveEpgDialog.retainedNotice(false, true, true, false).isEmpty()
                        && TvLiveEpgDialog.retainedNotice(true, false, false, true).contains("截断"),
                "no duplicate empty-state warning and preview remains labelled");
        controllerResults();
        System.out.println("PASS " + checks + " TV EPG dialog recovery checks");
    }

    private static void controllerResults() {
        LiveCatalog.Channel channel = new LiveCatalog.Channel();
        channel.id = "one";
        channel.name = "Test";
        LiveSession session = new LiveSession(new LiveCatalog.Source(), new LiveCatalog.Catalog());
        LiveEpgService.Guide guide = new LiveEpgService.Guide();
        guide.markPerChannelOnDemand();
        session.epgGuide = guide;
        AtomicInteger delivered = new AtomicInteger();
        LiveEpgService.ChannelProgramsResult failure =
                LiveEpgService.ChannelProgramsResult.failure("failed");
        check(
                LiveController.publishChannelEpgResult(
                                session,
                                session,
                                channel,
                                guide,
                                failure,
                                result -> {
                                    check(
                                            !result.success && !result.error.isEmpty(),
                                            "Controller delivers explicit failure to the dialog");
                                    delivered.incrementAndGet();
                                })
                        && guide.isEmpty()
                        && delivered.get() == 1,
                "failed EPG leaves the session guide available for retry");
        LiveEpgService.ChannelProgramsResult good =
                LiveEpgService.ChannelProgramsResult.success(
                        Collections.singletonList(
                                new LiveEpgService.Program("Recovered", "", 1L, 2L)));
        check(
                LiveController.publishChannelEpgResult(
                                session,
                                session,
                                channel,
                                guide,
                                good,
                                result -> delivered.incrementAndGet())
                        && !guide.isEmpty(),
                "Controller merges recovered rows before publishing success");
        check(
                !LiveController.publishChannelEpgResult(
                                session,
                                new LiveSession(
                                        new LiveCatalog.Source(), new LiveCatalog.Catalog()),
                                channel,
                                guide,
                                good,
                                result -> delivered.incrementAndGet())
                        && delivered.get() == 2,
                "a late old-session result cannot update the current dialog");
        session.epgGuide = new LiveEpgService.Guide();
        check(
                !LiveController.publishChannelEpgResult(
                                session,
                                session,
                                channel,
                                guide,
                                good,
                                result -> delivered.incrementAndGet())
                        && session.epgGuide.isEmpty()
                        && delivered.get() == 2,
                "a replaced guide rejects a stale result before merge and UI delivery");
    }
}
