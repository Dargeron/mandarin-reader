package com.dargeron.mandarinreader.engine;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.dargeron.mandarinreader.engine.EngineFailure.Kind;

import org.junit.Test;

public class ThrottleTest {
    private static EngineSpec spec(int parallel, int perMinute, int tokens) {
        return new EngineSpec("x", "X", EngineSpec.Protocol.CHAT, "x", "", "m", "{}", 50, parallel, perMinute, tokens, 0,
                EngineSpec.Reset.ROLLING, true);
    }

    @Test public void staysInsideTheMinute() {
        Throttle throttle = new Throttle(spec(9, 3, 0));
        for (int i = 0; i < 3; i++) assertEquals(0, throttle.tryStart(1, 1_000 + i));
        assertEquals(61_000 - 3, throttle.tryStart(1, 1_003));
        assertEquals(0, throttle.tryStart(1, 62_000));
    }

    @Test public void countsTokensAndNeverBlocksASingleLargeRequest() {
        Throttle throttle = new Throttle(spec(9, 0, 8_000));
        assertEquals(0, throttle.tryStart(9_000, 0));
        assertTrue(throttle.tryStart(100, 10) > 60_000);
        assertEquals(0, throttle.tryStart(100, 61_000));
    }

    @Test public void backsOffAndRecovers() {
        Throttle throttle = new Throttle(spec(4, 0, 0));
        for (int i = 0; i < 4; i++) assertEquals(0, throttle.tryStart(1, 0));
        assertEquals(-1, throttle.tryStart(1, 0));
        throttle.failed(new EngineFailure(Kind.BUSY, "", 5_000, ""), 0);
        assertEquals(5_250, throttle.tryStart(1, 0));
        for (int i = 0; i < 3; i++) throttle.succeeded();
        assertEquals(0, throttle.tryStart(1, 6_000));
        assertEquals(0, throttle.tryStart(1, 6_000));
        assertEquals("half as many at once after a refusal", -1, throttle.tryStart(1, 6_000));
        for (int i = 0; i < 2; i++) throttle.succeeded();
        for (int i = 0; i < 8; i++) {
            assertEquals(0, throttle.tryStart(1, 6_000));
            throttle.succeeded();
        }
        int started = 0;
        while (throttle.tryStart(1, 6_000) == 0) started++;
        assertEquals(4, started);
    }
}
