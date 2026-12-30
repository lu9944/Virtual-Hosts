package com.github.xfalcon.vhosts.core;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

public class VpnStateMachineTest {
    @Test
    public void duplicateStartRequestsMergeAndOldSessionIsIsolated() {
        VpnStateMachine machine = new VpnStateMachine();
        long first = machine.beginStart();
        assertTrue(first > 0);
        assertEquals(first, machine.beginStart());
        assertTrue(machine.markRunning(first));
        assertTrue(machine.beginStop());
        assertTrue(machine.markStopped());
        assertEquals(VpnStatus.State.STOPPED, machine.getState());
        long second = machine.beginStart();
        assertNotEquals(first, second);
        assertFalse(machine.markRunning(first));
        assertFalse(machine.markError(first, false));
        assertTrue(machine.markRunning(second));
        assertTrue(machine.isCurrentSession(second));
        assertFalse(machine.isCurrentSession(first));
    }

    @Test
    public void prepareCanBeCancelledAndStopIsIdempotent() {
        VpnStateMachine machine = new VpnStateMachine();
        machine.beginPrepare();
        assertEquals(VpnStatus.State.PREPARING, machine.getState());
        assertTrue(machine.cancelPrepare());
        assertEquals(VpnStatus.State.STOPPED, machine.getState());
        assertFalse(machine.cancelPrepare());
        assertFalse(machine.beginStop());
        long session = machine.beginStart();
        assertTrue(machine.markError(session, false));
        assertEquals(VpnStatus.State.ERROR, machine.getState());
        long next = machine.beginStart();
        assertNotEquals(session, next);
        assertEquals(VpnStatus.State.STARTING, machine.getState());
    }
}
