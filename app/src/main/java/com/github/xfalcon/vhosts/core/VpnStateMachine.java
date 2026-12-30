package com.github.xfalcon.vhosts.core;

/**
 * Session-aware lifecycle transitions. Old session IDs cannot publish running
 * or error states over a newer session.
 */
public final class VpnStateMachine {
    private VpnStatus.State state = VpnStatus.State.STOPPED;
    private long sessionId = 0L;
    private long nextSessionId = 0L;

    public synchronized VpnStatus.State getState() {
        return state;
    }

    public synchronized long getSessionId() {
        return sessionId;
    }

    public synchronized long beginPrepare() {
        if (state == VpnStatus.State.STOPPED || state == VpnStatus.State.ERROR) {
            state = VpnStatus.State.PREPARING;
        }
        return sessionId;
    }

    public synchronized boolean cancelPrepare() {
        if (state == VpnStatus.State.PREPARING) {
            state = VpnStatus.State.STOPPED;
            sessionId = 0L;
            return true;
        }
        return false;
    }

    /** Starts a new session unless already starting/running (duplicate requests merge). */
    public synchronized long beginStart() {
        if (state == VpnStatus.State.STARTING || state == VpnStatus.State.RUNNING) {
            return sessionId;
        }
        nextSessionId++;
        sessionId = nextSessionId;
        state = VpnStatus.State.STARTING;
        return sessionId;
    }

    public synchronized boolean markRunning(long targetSession) {
        if (targetSession == sessionId && state == VpnStatus.State.STARTING) {
            state = VpnStatus.State.RUNNING;
            return true;
        }
        return false;
    }

    public synchronized boolean beginStop() {
        if (state == VpnStatus.State.STOPPED) {
            return false;
        }
        state = VpnStatus.State.STOPPING;
        return true;
    }

    public synchronized boolean markStopped() {
        if (state == VpnStatus.State.STOPPED) {
            return false;
        }
        sessionId = 0L;
        state = VpnStatus.State.STOPPED;
        return true;
    }

    public synchronized boolean markError(long targetSession, boolean allowCurrent) {
        if (targetSession == sessionId || allowCurrent) {
            state = VpnStatus.State.ERROR;
            return true;
        }
        return false;
    }

    public synchronized boolean isCurrentSession(long targetSession) {
        return targetSession != 0L && targetSession == sessionId;
    }
}
