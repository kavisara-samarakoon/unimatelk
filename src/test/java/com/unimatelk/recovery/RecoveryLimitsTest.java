package com.unimatelk.recovery;

import org.junit.jupiter.api.Test;

import java.time.Clock;

import static org.junit.jupiter.api.Assertions.*;

class RecoveryLimitsTest {
    @Test
    void accountDestinationSourceAndGlobalLimitsAreIndependent() {
        var limits = new RecoveryLimits(Clock.systemUTC(), Long.MAX_VALUE, 3, 1, 1, 1);
        assertTrue(limits.admit("source1", "destination1", 1L));
        assertFalse(limits.admit("source1", "destination2", 2L));
        assertFalse(limits.admit("source2", "destination1", 2L));
        assertFalse(limits.admit("source2", "destination2", 1L));
        assertTrue(limits.admit("source2", "destination2", 2L));
        assertTrue(limits.admit("source3", "destination3", 3L));
        assertFalse(limits.admit("source4", "destination4", 4L));
    }
}
