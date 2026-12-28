import static org.junit.Assert.*;

import java.util.Arrays;
import java.util.Collections;

import org.junit.Test;

/**
 * "keep splitting while paused" (AppRoute.hold, F-Droid build only). The pure helpers that decide whether the
 * routing rule stays on, when the router exits, and how a failing registration is retried.
 */
public class HoldRuleTest {
    static final long S = 1000, MIN = 60 * S;

    @Test public void wantRuleTruthTable() {
        // hold not in effect = the old rule: target, no call, played within 15 s
        assertTrue(AppRoute.wantRule(true, false, 0, false));
        assertTrue(AppRoute.wantRule(true, false, 14999, false));
        assertFalse(AppRoute.wantRule(true, false, 15000, false));   // 15 s boundary
        assertFalse(AppRoute.wantRule(true, false, 10 * MIN, false));
        // hold in effect: paused for any time still keeps the rule
        assertTrue(AppRoute.wantRule(true, false, 15000, true));
        assertTrue(AppRoute.wantRule(true, false, 90 * MIN, true));
        // a call always drops the rule
        assertFalse(AppRoute.wantRule(true, true, 0, false));
        assertFalse(AppRoute.wantRule(true, true, 0, true));
        // no target device: never
        assertFalse(AppRoute.wantRule(false, false, 0, false));
        assertFalse(AppRoute.wantRule(false, false, 0, true));
    }

    @Test public void hasExternalCases() {
        assertFalse(AppRoute.hasExternal(Collections.singletonList("speaker")));            // speaker only
        assertTrue(AppRoute.hasExternal(Arrays.asList("speaker", "bt")));                     // speaker + Bluetooth
        assertTrue(AppRoute.hasExternal(Collections.singletonList("bt")));                    // Bluetooth only
        assertTrue(AppRoute.hasExternal(Collections.singletonList("wired")));                 // wired / USB
        assertFalse(AppRoute.hasExternal(Collections.<String>emptyList()));                   // empty
        assertFalse(AppRoute.hasExternal(null));
        // external disconnected mid-way: the next tick's list no longer has it
        assertTrue(AppRoute.hasExternal(Arrays.asList("speaker", "bt")));
        assertFalse(AppRoute.hasExternal(Collections.singletonList("speaker")));
    }

    /** the exit test exactly as both loops write it */
    static boolean exits(long now, long lastPlay, long startAt, boolean holdEff) {
        return now - Math.max(lastPlay, startAt) > AppRoute.idleExitMs(holdEff);
    }

    static boolean holdEff(boolean hold, String... kinds) { return hold && AppRoute.hasExternal(Arrays.asList(kinds)); }

    @Test public void idleExit() {
        long t0 = 1_000_000_000L;
        // hold on but only the speaker is a target -> not in effect -> 10 min exit
        boolean he = holdEff(true, "speaker");
        assertFalse(he);
        assertFalse(exits(t0 + 10 * MIN, t0, t0, he));
        assertTrue(exits(t0 + 10 * MIN + 1, t0, t0, he));
        // hold in effect (Bluetooth target): no exit before 2 h, exit after
        he = holdEff(true, "speaker", "bt");
        assertTrue(he);
        assertFalse(exits(t0 + 11 * MIN, t0, t0, he));
        assertFalse(exits(t0 + 120 * MIN, t0, t0, he));
        assertTrue(exits(t0 + 120 * MIN + 1, t0, t0, he));
        // external gone -> back to 10 min (already idle 11 min -> exits on that tick)
        he = holdEff(true, "speaker");
        assertTrue(exits(t0 + 11 * MIN, t0, t0, he));
        // hold off = old behaviour regardless of targets
        he = holdEff(false, "speaker", "bt");
        assertFalse(he);
        assertEquals(600000L, AppRoute.idleExitMs(he));
        assertTrue(exits(t0 + 10 * MIN + 1, t0, t0, he));
        assertEquals(2 * 3600000L, AppRoute.idleExitMs(true));
    }

    @Test public void registrationBackoff() {
        // without hold: every tick may try, every failure is logged (old behaviour)
        assertTrue(AppRoute.regDue(false, 1000, 999));
        assertTrue(AppRoute.regLogFail(false, "java.lang.Exception: x", "java.lang.Exception: x"));
        // with hold: 30 s back-off after a failure
        assertTrue(AppRoute.regDue(true, 5000, 0));
        assertFalse(AppRoute.regDue(true, 1000 + 29999, 1000));
        assertTrue(AppRoute.regDue(true, 1000 + 30000, 1000));
        // with hold: the same error is logged only once, a new one again
        assertTrue(AppRoute.regLogFail(true, null, "e1"));
        assertFalse(AppRoute.regLogFail(true, "e1", "e1"));
        assertTrue(AppRoute.regLogFail(true, "e1", "e2"));
    }

    @Test public void playingFailureRetriesNextTick() {
        // back-off only in idle hold (hold in effect and nothing played for PLAY_GRACE_MS)
        assertFalse(AppRoute.idleHold(false, 1_000_000_000L));
        assertFalse(AppRoute.idleHold(true, 0));
        assertFalse(AppRoute.idleHold(true, AppRoute.PLAY_GRACE_MS - 1));
        assertTrue(AppRoute.idleHold(true, AppRoute.PLAY_GRACE_MS));
        // playing with hold on: a failure at t=1000 is retried on the next ~2 s tick, and logged every time
        assertTrue(AppRoute.regDue(AppRoute.idleHold(true, 500), 3000, 1000));
        assertTrue(AppRoute.regLogFail(AppRoute.idleHold(true, 500), "e1", "e1"));
        // idle hold: still 30 s back-off
        assertFalse(AppRoute.regDue(AppRoute.idleHold(true, 60000), 3000, 1000));
    }

    @Test public void consecutiveFailuresLogOnce() {
        boolean saved = AppRoute.hold;
        java.io.PrintStream out = System.out;
        java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
        try {
            System.setOut(new java.io.PrintStream(buf));
            AppRoute.hold = true; AppRoute.regOk();
            AppRoute.regFailed(1000, new IllegalStateException("boom"), true);
            AppRoute.regFailed(31000, new IllegalStateException("boom"), true);
            AppRoute.regFailed(61000, new IllegalStateException("boom"), true);
            AppRoute.regFailed(91000, new IllegalStateException("other"), true);
        } finally {
            System.setOut(out);
            AppRoute.hold = saved; AppRoute.regOk();
        }
        String log = buf.toString();
        assertEquals(2, log.split("register fail", -1).length - 1);
    }

    private static void quietFail(long now, String msg) {
        java.io.PrintStream out = System.out;
        try { System.setOut(new java.io.PrintStream(new java.io.ByteArrayOutputStream())); AppRoute.regFailed(now, new RuntimeException(msg), false); }
        finally { System.setOut(out); }
    }

    @Test public void backoffSequenceCapsAt60s() {
        assertEquals(0L, AppRoute.regBackoffMs(0));
        assertEquals(2000L, AppRoute.regBackoffMs(1));
        assertEquals(4000L, AppRoute.regBackoffMs(2));
        assertEquals(8000L, AppRoute.regBackoffMs(3));
        assertEquals(32000L, AppRoute.regBackoffMs(5));
        assertEquals(60000L, AppRoute.regBackoffMs(6));
        assertEquals(60000L, AppRoute.regBackoffMs(500));
    }

    @Test public void failureSetsBackoffAndRegReply() {
        AppRoute.regOk();
        assertEquals("ok", AppRoute.regStatus());
        quietFail(1000, "registerAudioPolicy=-1");
        assertEquals("fail:1:-1", AppRoute.regStatus());
        assertFalse(AppRoute.regReady(1000 + 1999));
        assertTrue(AppRoute.regReady(1000 + 2000));
        quietFail(3000, "registerAudioPolicy=-1");
        assertEquals("fail:2:-1", AppRoute.regStatus());
        assertFalse(AppRoute.regReady(3000 + 3999));
        assertTrue(AppRoute.regReady(3000 + 4000));
        AppRoute.regOk();
        assertEquals("ok", AppRoute.regStatus());
        assertTrue(AppRoute.regReady(0));
    }

    @Test public void kickKeepsFailureButRetriesNow() {
        AppRoute.regOk();
        AppRoute.regKick();   // zero failures: no-op
        assertEquals("ok", AppRoute.regStatus());
        quietFail(1000, "registerAudioPolicy=-1");
        quietFail(3000, "registerAudioPolicy=-1");
        AppRoute.regKick();
        assertTrue(AppRoute.regStatus().startsWith("fail:"));
        assertEquals("fail:2:-1", AppRoute.regStatus());
        assertTrue(AppRoute.regDue(true, 3001, 0));
        assertTrue(AppRoute.regDue(true, 3001, AppRoute.regFailAt));
        assertTrue(AppRoute.regReady(3001));
        quietFail(3001, "registerAudioPolicy=-1");   // fails again: the sequence goes on (3rd failure = 8 s), not from 2 s
        assertEquals("fail:3:-1", AppRoute.regStatus());
        assertFalse(AppRoute.regReady(3001 + 7999));
        AppRoute.regOk();
    }

    @Test public void resetClearsAndKeyChangeResets() {
        AppRoute.regOk();
        quietFail(1000, "registerAudioPolicy=-1");
        AppRoute.regReset();
        assertEquals("ok", AppRoute.regStatus());
        // Simple mode key (speaker + Bluetooth ids) and Custom mode key both go through regKeyApply
        assertEquals("spk=2;bt=7", AppRoute.regKeyOf(2, 7));
        quietFail(1000, "registerAudioPolicy=-1");
        assertFalse(AppRoute.regKeyApply("spk=2;bt=7", AppRoute.regKeyOf(2, 7)));
        assertTrue(AppRoute.regStatus().startsWith("fail:"));      // same key: the refusal stays
        assertTrue(AppRoute.regKeyApply("spk=2;bt=7", AppRoute.regKeyOf(2, 9)));
        assertEquals("ok", AppRoute.regStatus());                  // key changed: cleared
        quietFail(1000, "registerAudioPolicy=-1");
        assertTrue(AppRoute.regKeyApply("bt=4;", "bt=4;speaker=2;"));   // mapMain style key
        assertEquals("ok", AppRoute.regStatus());
    }

    @Test public void statLineIsOneLine() {
        assertEquals("focus_stack=ok anon_uid=0 dev=- uids=0", AppRoute.statLine(false, false, "-", 0));
        assertEquals("focus_stack=unsupported anon_uid=1 dev=2,7 uids=31", AppRoute.statLine(true, true, "2,7", 31));
        assertFalse(AppRoute.statLine(true, true, null, 1).contains("\n"));
        assertEquals("ok", AppRoute.volCmd("retry").equals("ok") ? "ok" : "no");   // control port answers ok (flag only)
        AppRoute.retryFlag = false;
        assertTrue(AppRoute.volCmd("stat").startsWith("focus_stack="));
        assertTrue(AppRoute.volCmd("reg").equals("ok") || AppRoute.volCmd("reg").startsWith("fail:"));
    }

    @Test public void anonymousUidsCountAsMusicInSimpleModeOnly() {
        java.util.Set<Integer> music = new java.util.HashSet<>(java.util.Arrays.asList(10001));
        assertTrue(AppRoute.allAnon(java.util.Arrays.asList(-1, -1)));
        assertFalse(AppRoute.allAnon(java.util.Arrays.asList(-1, 10050)));
        assertFalse(AppRoute.allAnon(new java.util.ArrayList<Integer>()));
        assertTrue(AppRoute.playingMatch(java.util.Arrays.asList(-1), music, true));
        assertFalse(AppRoute.playingMatch(java.util.Arrays.asList(-1), music, false));
        assertFalse(AppRoute.playingMatch(java.util.Arrays.asList(10050), music, true));
        assertTrue(AppRoute.playingMatch(java.util.Arrays.asList(10001, 10050), music, true));
        assertTrue(AppRoute.playingMatch(java.util.Arrays.asList(10050), null, false));
        assertFalse(AppRoute.playingMatch(new java.util.ArrayList<Integer>(), null, true));
    }

    @Test public void holdEnvPrefix() {
        assertEquals("SPLITAUDIO_HOLD=1 ", app.splitaudio.Route.INSTANCE.holdPrefix(true));
        assertEquals("SPLITAUDIO_HOLD=0 ", app.splitaudio.Route.INSTANCE.holdPrefix(false));
    }
}
