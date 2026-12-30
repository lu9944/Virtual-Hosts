package com.github.xfalcon.vhosts.core;

import com.github.xfalcon.vhosts.data.HostRule;
import com.github.xfalcon.vhosts.data.HostRuleValidator;
import com.github.xfalcon.vhosts.data.MissingPolicy;
import com.github.xfalcon.vhosts.data.RuleAddress;
import com.github.xfalcon.vhosts.data.RuleKind;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Parser/exporter for standard hosts text files and clipboard content.
 * Supports UTF-8 BOM, CRLF, blank lines, tabs, trailing # comments, multiple
 * hostnames per line and IPv6. Errors are reported with 1-based line numbers.
 */
public final class HostsTextCodec {
    public static final class Entry {
        public final int lineNumber;
        public final String address;
        public final String rrtype;
        public final String hostname;

        Entry(int lineNumber, String address, String rrtype, String hostname) {
            this.lineNumber = lineNumber;
            this.address = address;
            this.rrtype = rrtype;
            this.hostname = hostname;
        }
    }

    public static final class ParseError {
        public final int lineNumber;
        public final String message;

        ParseError(int lineNumber, String message) {
            this.lineNumber = lineNumber;
            this.message = message;
        }

        @Override
        public String toString() {
            return "line " + lineNumber + ": " + message;
        }
    }

    public static final class ParseResult {
        public final List<Entry> entries;
        public final List<ParseError> errors;

        ParseResult(List<Entry> entries, List<ParseError> errors) {
            this.entries = Collections.unmodifiableList(entries);
            this.errors = Collections.unmodifiableList(errors);
        }

        public boolean hasErrors() {
            return !errors.isEmpty();
        }
    }

    public static final class ExportResult {
        public final String text;
        public final int exportedEntries;
        public final List<String> warnings;
        public final int lostRules;

        ExportResult(String text, int exportedEntries, List<String> warnings, int lostRules) {
            this.text = text;
            this.exportedEntries = exportedEntries;
            this.warnings = Collections.unmodifiableList(warnings);
            this.lostRules = lostRules;
        }
    }

    private HostsTextCodec() {
    }

    public static ParseResult parse(String input) {
        List<Entry> entries = new ArrayList<>();
        List<ParseError> errors = new ArrayList<>();
        if (input == null) {
            return new ParseResult(entries, errors);
        }
        String text = input;
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
            text = text.substring(1);
        }
        String[] lines = text.split("\\r\\n|\\r|\\n", -1);
        for (int i = 0; i < lines.length; i++) {
            int lineNumber = i + 1;
            String line = lines[i];
            int comment = line.indexOf('#');
            if (comment >= 0) {
                line = line.substring(0, comment);
            }
            line = line.trim();
            if (line.isEmpty()) {
                continue;
            }
            String[] tokens = line.split("\\s+");
            if (tokens.length < 2) {
                errors.add(new ParseError(lineNumber, "Missing hostname"));
                continue;
            }
            String rawIp = tokens[0];
            String ip = HostRuleValidator.normalizeIp(rawIp);
            if (ip == null) {
                errors.add(new ParseError(lineNumber, "Invalid IP address: " + rawIp));
                continue;
            }
            String rrtype = HostRuleValidator.rrtypeForIp(ip);
            for (int j = 1; j < tokens.length; j++) {
                String rawHost = tokens[j];
                HostRuleValidator.DomainResult domain =
                        HostRuleValidator.normalizeDomain(rawHost, RuleKind.EXACT);
                if (domain == null || domain.kind != RuleKind.EXACT) {
                    errors.add(new ParseError(lineNumber,
                            "Invalid hostname: " + rawHost));
                    continue;
                }
                entries.add(new Entry(lineNumber, ip, rrtype, domain.nameAscii));
            }
        }
        return new ParseResult(entries, errors);
    }

    public static ExportResult exportStandard(List<HostRule> rules) {
        StringBuilder builder = new StringBuilder();
        List<String> warnings = new ArrayList<>();
        int count = 0;
        int lost = 0;
        int disabled = 0;
        int wildcard = 0;
        int ttlChanged = 0;
        int policyChanged = 0;
        if (rules != null) {
            for (HostRule rule : rules) {
                if (rule.getTtlSec() != HostRule.DEFAULT_TTL_SECONDS) {
                    ttlChanged++;
                }
                if (rule.getMissingPolicy() != MissingPolicy.FORWARD) {
                    policyChanged++;
                }
                if (!rule.isEnabled()) {
                    disabled++;
                    lost++;
                    continue;
                }
                if (rule.getKind() != RuleKind.EXACT) {
                    wildcard++;
                    lost++;
                    continue;
                }
                for (RuleAddress address : rule.getAddresses()) {
                    builder.append(address.getAddress());
                    builder.append('\t');
                    builder.append(rule.getDomain());
                    builder.append('\n');
                    count++;
                }
            }
        }
        if (disabled > 0) {
            warnings.add(disabled + " disabled rule(s) omitted");
        }
        if (wildcard > 0) {
            warnings.add(wildcard + " wildcard rule(s) cannot be represented in standard hosts");
        }
        if (ttlChanged > 0) {
            warnings.add(ttlChanged + " custom TTL value(s) not represented");
        }
        if (policyChanged > 0) {
            warnings.add(policyChanged + " missing-record policy value(s) not represented");
        }
        return new ExportResult(builder.toString(), count, warnings, lost);
    }

    /** Converts parsed entries into backup rules (one exact rule per name). */
    public static List<BackupCodec.BackupRule> toBackupRules(ParseResult result,
                                                             long timestamp) {
        java.util.Map<String, List<RuleAddress>> grouped = new java.util.LinkedHashMap<>();
        for (Entry entry : result.entries) {
            List<RuleAddress> addresses = grouped.get(entry.hostname);
            if (addresses == null) {
                addresses = new ArrayList<>();
                grouped.put(entry.hostname, addresses);
            }
            addresses.add(new RuleAddress(entry.rrtype, entry.address));
        }
        List<BackupCodec.BackupRule> rules = new ArrayList<>();
        for (java.util.Map.Entry<String, List<RuleAddress>> item : grouped.entrySet()) {
            rules.add(new BackupCodec.BackupRule(item.getKey(), RuleKind.EXACT,
                    true, HostRuleValidator.normalizeAddresses(item.getValue()),
                    HostRule.DEFAULT_TTL_SECONDS, MissingPolicy.FORWARD,
                    timestamp, timestamp));
        }
        return rules;
    }
}
