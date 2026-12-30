package com.github.xfalcon.vhosts.core;

/**
 * Queryable service state shared by the activity, notification, tile, widget
 * and settings. It is intentionally a single immutable snapshot so UI
 * components never infer state from one-shot broadcasts alone.
 */
public final class VpnStatus {
    public enum State {
        STOPPED,
        PREPARING,
        STARTING,
        RUNNING,
        STOPPING,
        ERROR
    }

    public final State state;
    public final long sessionId;
    public final String message;
    public final int enabledRuleCount;
    public final long savedRevision;
    public final long appliedRevision;
    public final String upstreamDescription;
    public final String networkDescription;
    public final String appScopeDescription;
    public final String retryStatus;
    public final boolean canRetry;

    public VpnStatus(State state, long sessionId, String message, int enabledRuleCount,
                     long savedRevision, long appliedRevision, String upstreamDescription,
                     String networkDescription, String appScopeDescription,
                     String retryStatus, boolean canRetry) {
        this.state = state == null ? State.STOPPED : state;
        this.sessionId = sessionId;
        this.message = message == null ? "" : message;
        this.enabledRuleCount = enabledRuleCount;
        this.savedRevision = savedRevision;
        this.appliedRevision = appliedRevision;
        this.upstreamDescription = upstreamDescription == null ? "" : upstreamDescription;
        this.networkDescription = networkDescription == null ? "" : networkDescription;
        this.appScopeDescription = appScopeDescription == null ? "" : appScopeDescription;
        this.retryStatus = retryStatus == null ? "" : retryStatus;
        this.canRetry = canRetry;
    }

    public static VpnStatus stopped(String message) {
        return new VpnStatus(State.STOPPED, 0L, message, 0, -1L, -1L,
                "", "", "", "", false);
    }

    public VpnStatus withState(State newState, String newMessage) {
        return new VpnStatus(newState, sessionId, newMessage, enabledRuleCount,
                savedRevision, appliedRevision, upstreamDescription, networkDescription,
                appScopeDescription, retryStatus, canRetry);
    }

    public VpnStatus withSession(long newSessionId) {
        return new VpnStatus(state, newSessionId, message, enabledRuleCount,
                savedRevision, appliedRevision, upstreamDescription, networkDescription,
                appScopeDescription, retryStatus, canRetry);
    }

    public VpnStatus withVersions(long saved, long applied) {
        return new VpnStatus(state, sessionId, message, enabledRuleCount,
                saved, applied, upstreamDescription, networkDescription,
                appScopeDescription, retryStatus, canRetry);
    }

    public VpnStatus withRuntimeInfo(String upstream, String network, String appScope,
                                     String retry, boolean retryAllowed) {
        return new VpnStatus(state, sessionId, message, enabledRuleCount,
                savedRevision, appliedRevision, upstream, network, appScope,
                retry, retryAllowed);
    }

    public VpnStatus withEnabledCount(int count) {
        return new VpnStatus(state, sessionId, message, count, savedRevision,
                appliedRevision, upstreamDescription, networkDescription,
                appScopeDescription, retryStatus, canRetry);
    }

    public boolean isRunning() {
        return state == State.RUNNING;
    }

    public String describeState() {
        switch (state) {
            case PREPARING:
                return "等待 VPN 授权";
            case STARTING:
                return "正在启动";
            case RUNNING:
                return "解析服务运行中";
            case STOPPING:
                return "正在停止";
            case ERROR:
                return "服务异常";
            default:
                return "解析服务已停止";
        }
    }
}
