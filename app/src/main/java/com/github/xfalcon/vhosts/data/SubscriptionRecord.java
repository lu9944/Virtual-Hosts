package com.github.xfalcon.vhosts.data;

/** Persistent remote subscription metadata and last valid payloads. */
public final class SubscriptionRecord {
    public final long id;
    public final long profileId;
    public final String profileName;
    public final String name;
    public final String url;
    public final boolean enabled;
    public final String lastEtag;
    public final String lastModified;
    public final long lastAttemptAt;
    public final long lastSuccessAt;
    public final String lastError;
    public final String lastValidPayload;
    public final String lastValidHash;
    public final String previousPayload;
    public final String previousHash;
    public final long previousSavedAt;

    public SubscriptionRecord(long id, long profileId, String profileName, String name,
                              String url, boolean enabled, String lastEtag,
                              String lastModified, long lastAttemptAt, long lastSuccessAt,
                              String lastError, String lastValidPayload,
                              String lastValidHash, String previousPayload,
                              String previousHash, long previousSavedAt) {
        this.id = id;
        this.profileId = profileId;
        this.profileName = profileName;
        this.name = name;
        this.url = url;
        this.enabled = enabled;
        this.lastEtag = lastEtag;
        this.lastModified = lastModified;
        this.lastAttemptAt = lastAttemptAt;
        this.lastSuccessAt = lastSuccessAt;
        this.lastError = lastError;
        this.lastValidPayload = lastValidPayload;
        this.lastValidHash = lastValidHash;
        this.previousPayload = previousPayload;
        this.previousHash = previousHash;
        this.previousSavedAt = previousSavedAt;
    }

    public boolean hasPreviousVersion() {
        return previousPayload != null && !previousPayload.isEmpty();
    }
}
