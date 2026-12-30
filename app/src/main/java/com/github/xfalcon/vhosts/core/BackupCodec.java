package com.github.xfalcon.vhosts.core;

import com.github.xfalcon.vhosts.data.HostRule;
import com.github.xfalcon.vhosts.data.HostRuleValidator;
import com.github.xfalcon.vhosts.data.MissingPolicy;
import com.github.xfalcon.vhosts.data.RuleAddress;
import com.github.xfalcon.vhosts.data.RuleKind;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Lossless JSON backup codec (formatVersion 1). Profiles, kinds, addresses,
 * TTL, missing policy, enabled flag and timestamps are preserved. Higher
 * unknown format versions are rejected.
 */
public final class BackupCodec {
    public static final int FORMAT_VERSION = 1;

    public static final class BackupFormatException extends Exception {
        public BackupFormatException(String message) {
            super(message);
        }

        public BackupFormatException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    public static final class BackupRule {
        public final String name;
        public final RuleKind kind;
        public final boolean enabled;
        public final List<RuleAddress> addresses;
        public final int ttlSec;
        public final MissingPolicy missingPolicy;
        public final long createdAt;
        public final long updatedAt;

        public BackupRule(String name, RuleKind kind, boolean enabled,
                          List<RuleAddress> addresses, int ttlSec,
                          MissingPolicy missingPolicy, long createdAt, long updatedAt) {
            this.name = name;
            this.kind = kind;
            this.enabled = enabled;
            this.addresses = Collections.unmodifiableList(new ArrayList<>(addresses));
            this.ttlSec = ttlSec;
            this.missingPolicy = missingPolicy;
            this.createdAt = createdAt;
            this.updatedAt = updatedAt;
        }
    }

    public static final class BackupProfile {
        public final String name;
        public final List<BackupRule> rules;

        public BackupProfile(String name, List<BackupRule> rules) {
            this.name = name;
            this.rules = Collections.unmodifiableList(new ArrayList<>(rules));
        }
    }

    public static final class InvalidRule {
        public final String location;
        public final String reason;

        public InvalidRule(String location, String reason) {
            this.location = location;
            this.reason = reason;
        }
    }

    public static final class BackupData {
        public final int formatVersion;
        public final List<BackupProfile> profiles;
        public final List<InvalidRule> invalidRules;

        public BackupData(int formatVersion, List<BackupProfile> profiles,
                          List<InvalidRule> invalidRules) {
            this.formatVersion = formatVersion;
            this.profiles = Collections.unmodifiableList(new ArrayList<>(profiles));
            this.invalidRules = Collections.unmodifiableList(new ArrayList<>(invalidRules));
        }

        public int totalRuleCount() {
            int count = 0;
            for (BackupProfile profile : profiles) {
                count += profile.rules.size();
            }
            return count;
        }
    }

    private BackupCodec() {
    }

    public static String encode(List<BackupProfile> profiles) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("formatVersion", FORMAT_VERSION);
        List<Object> profileArray = new ArrayList<>();
        if (profiles != null) {
            for (BackupProfile profile : profiles) {
                Map<String, Object> profileMap = new LinkedHashMap<>();
                profileMap.put("name", profile.name);
                List<Object> ruleArray = new ArrayList<>();
                for (BackupRule rule : profile.rules) {
                    Map<String, Object> ruleMap = new LinkedHashMap<>();
                    ruleMap.put("name", rule.name);
                    ruleMap.put("kind", rule.kind.name());
                    ruleMap.put("enabled", rule.enabled);
                    List<Object> addresses = new ArrayList<>();
                    for (RuleAddress address : rule.addresses) {
                        Map<String, Object> addressMap = new LinkedHashMap<>();
                        addressMap.put("rrtype", address.getRrtype());
                        addressMap.put("address", address.getAddress());
                        addresses.add(addressMap);
                    }
                    ruleMap.put("addresses", addresses);
                    ruleMap.put("ttlSec", rule.ttlSec);
                    ruleMap.put("missingPolicy", rule.missingPolicy.name());
                    ruleMap.put("createdAt", rule.createdAt);
                    ruleMap.put("updatedAt", rule.updatedAt);
                    ruleArray.add(ruleMap);
                }
                profileMap.put("rules", ruleArray);
                profileArray.add(profileMap);
            }
        }
        root.put("profiles", profileArray);
        return MiniJson.write(root);
    }

    public static String encodeSnapshot(RuleSnapshot snapshot, String profileName) {
        List<BackupRule> rules = new ArrayList<>();
        if (snapshot != null) {
            // Export all rules, including disabled ones, from the database snapshot.
            for (HostRule rule : snapshot.getAllRules()) {
                rules.add(new BackupRule(rule.getDomain(), rule.getKind(), rule.isEnabled(),
                        rule.getAddresses(), rule.getTtlSec(), rule.getMissingPolicy(),
                        rule.getCreatedAt(), rule.getUpdatedAt()));
            }
        }
        List<BackupProfile> profiles = new ArrayList<>();
        profiles.add(new BackupProfile(profileName == null ? "Default" : profileName, rules));
        return encode(profiles);
    }

    public static BackupData decode(String json) throws BackupFormatException {
        if (json == null) {
            throw new BackupFormatException("Empty backup");
        }
        // Strip UTF-8 BOM if a file was decoded with one.
        if (!json.isEmpty() && json.charAt(0) == '\uFEFF') {
            json = json.substring(1);
        }
        Object parsed;
        try {
            parsed = MiniJson.parse(json);
        } catch (MiniJson.JsonException e) {
            throw new BackupFormatException("Invalid JSON: " + e.getMessage(), e);
        }
        if (!(parsed instanceof Map)) {
            throw new BackupFormatException("Backup root must be an object");
        }
        Map<?, ?> root = (Map<?, ?>) parsed;
        Object versionObj = root.get("formatVersion");
        if (!(versionObj instanceof Number)) {
            throw new BackupFormatException("Missing formatVersion");
        }
        long versionLong = ((Number) versionObj).longValue();
        if (versionLong != FORMAT_VERSION) {
            throw new BackupFormatException("Unsupported formatVersion: " + versionLong);
        }
        Object profilesObj = root.get("profiles");
        if (!(profilesObj instanceof List)) {
            throw new BackupFormatException("Missing profiles array");
        }
        List<BackupProfile> profiles = new ArrayList<>();
        List<InvalidRule> invalid = new ArrayList<>();
        int profileIndex = 0;
        for (Object profileObj : (List<?>) profilesObj) {
            if (!(profileObj instanceof Map)) {
                throw new BackupFormatException("Profile at index " + profileIndex
                        + " must be an object");
            }
            Map<?, ?> profileMap = (Map<?, ?>) profileObj;
            Object nameObj = profileMap.get("name");
            if (!(nameObj instanceof String) || ((String) nameObj).trim().isEmpty()) {
                throw new BackupFormatException("Profile at index " + profileIndex
                        + " has invalid name");
            }
            String profileName = ((String) nameObj).trim();
            List<BackupRule> rules = new ArrayList<>();
            Object rulesObj = profileMap.get("rules");
            if (rulesObj != null && !(rulesObj instanceof List)) {
                throw new BackupFormatException("Profile " + profileName + " rules must be an array");
            }
            int ruleIndex = 0;
            if (rulesObj instanceof List) {
                for (Object ruleObj : (List<?>) rulesObj) {
                    String location = profileName + "[" + ruleIndex + "]";
                    try {
                        rules.add(parseRule(ruleObj));
                    } catch (IllegalArgumentException e) {
                        invalid.add(new InvalidRule(location, e.getMessage()));
                    }
                    ruleIndex++;
                }
            }
            profiles.add(new BackupProfile(profileName, rules));
            profileIndex++;
        }
        return new BackupData(FORMAT_VERSION, profiles, invalid);
    }

    private static BackupRule parseRule(Object ruleObj) {
        if (!(ruleObj instanceof Map)) {
            throw new IllegalArgumentException("Rule must be an object");
        }
        Map<?, ?> map = (Map<?, ?>) ruleObj;
        Object nameObj = map.get("name");
        if (!(nameObj instanceof String)) {
            throw new IllegalArgumentException("Missing rule name");
        }
        Object kindObj = map.get("kind");
        RuleKind kind = kindObj instanceof String ? RuleKind.fromDb((String) kindObj) : null;
        if (kind == null) {
            throw new IllegalArgumentException("Invalid rule kind");
        }
        HostRuleValidator.DomainResult normalized =
                HostRuleValidator.normalizeDomain((String) nameObj, kind);
        if (normalized == null || normalized.kind != kind) {
            throw new IllegalArgumentException("Invalid or non-canonical rule name");
        }
        if (normalized.idnConverted) {
            throw new IllegalArgumentException("Backup names must already be ASCII/punycode");
        }
        Object enabledObj = map.get("enabled");
        if (!(enabledObj instanceof Boolean)) {
            throw new IllegalArgumentException("Invalid enabled flag");
        }
        boolean enabled = (Boolean) enabledObj;
        Object addressesObj = map.get("addresses");
        if (!(addressesObj instanceof List)) {
            throw new IllegalArgumentException("Missing addresses array");
        }
        List<RuleAddress> parsedAddresses = new ArrayList<>();
        for (Object addressObj : (List<?>) addressesObj) {
            if (!(addressObj instanceof Map)) {
                throw new IllegalArgumentException("Address must be an object");
            }
            Map<?, ?> addressMap = (Map<?, ?>) addressObj;
            Object typeObj = addressMap.get("rrtype");
            Object valueObj = addressMap.get("address");
            if (!(typeObj instanceof String) || !(valueObj instanceof String)) {
                throw new IllegalArgumentException("Invalid address entry");
            }
            String type = (String) typeObj;
            String value = HostRuleValidator.normalizeIp((String) valueObj);
            if (value == null) {
                throw new IllegalArgumentException("Invalid IP address");
            }
            String expected = HostRuleValidator.rrtypeForIp(value);
            if (!expected.equals(type)) {
                throw new IllegalArgumentException("Address family mismatch");
            }
            parsedAddresses.add(new RuleAddress(type, value));
        }
        List<RuleAddress> normalizedAddresses =
                HostRuleValidator.normalizeAddresses(parsedAddresses);
        if (normalizedAddresses.isEmpty()) {
            throw new IllegalArgumentException("Rule has no valid addresses");
        }
        Object ttlObj = map.get("ttlSec");
        if (!(ttlObj instanceof Number)) {
            throw new IllegalArgumentException("Missing ttlSec");
        }
        long ttlLong = ((Number) ttlObj).longValue();
        if (ttlLong < HostRule.MIN_TTL_SECONDS || ttlLong > HostRule.MAX_TTL_SECONDS) {
            throw new IllegalArgumentException("ttlSec out of range");
        }
        Object policyObj = map.get("missingPolicy");
        MissingPolicy policy = policyObj instanceof String
                ? MissingPolicy.fromDb((String) policyObj) : null;
        if (policy == null) {
            throw new IllegalArgumentException("Invalid missingPolicy");
        }
        long createdAt = requireTimestamp(map.get("createdAt"), "createdAt");
        long updatedAt = requireTimestamp(map.get("updatedAt"), "updatedAt");
        return new BackupRule(normalized.nameAscii, kind, enabled, normalizedAddresses,
                (int) ttlLong, policy, createdAt, updatedAt);
    }

    private static long requireTimestamp(Object value, String field) {
        if (!(value instanceof Number)) {
            throw new IllegalArgumentException("Missing " + field);
        }
        long timestamp = ((Number) value).longValue();
        if (timestamp < 0) {
            throw new IllegalArgumentException("Invalid " + field);
        }
        return timestamp;
    }
}
