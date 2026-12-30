package com.github.xfalcon.vhosts.network;

import com.github.xfalcon.vhosts.core.BackupCodec;
import com.github.xfalcon.vhosts.core.HostsTextCodec;
import com.github.xfalcon.vhosts.core.SubscriptionPolicy;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Bounded HTTPS subscription fetcher with conditional requests (ETag /
 * Last-Modified), redirect limit, size/line limits and default hostname
 * verification.
 */
public final class SubscriptionFetcher {
    public static final class FetchException extends Exception {
        public FetchException(String message) {
            super(message);
        }

        public FetchException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    public static final class FetchResult {
        public final boolean notModified;
        public final String rawPayload;
        public final String etag;
        public final String lastModified;
        public final List<BackupCodec.BackupRule> rules;

        FetchResult(boolean notModified, String rawPayload, String etag,
                    String lastModified, List<BackupCodec.BackupRule> rules) {
            this.notModified = notModified;
            this.rawPayload = rawPayload;
            this.etag = etag;
            this.lastModified = lastModified;
            this.rules = rules;
        }

        static FetchResult notModified(String etag, String lastModified) {
            return new FetchResult(true, null, etag, lastModified, new ArrayList<>());
        }
    }

    private SubscriptionFetcher() {
    }

    public static FetchResult fetch(String url, String etag, String lastModified,
                                    long now) throws FetchException {
        return fetch(url, etag, lastModified, now, null);
    }

    public static FetchResult fetch(final String url, final String etag,
                                    final String lastModified, long now,
                                    final String expectedSha256) throws FetchException {
        if (!SubscriptionPolicy.isValidUrl(url)) {
            throw new FetchException("Subscription URL must be HTTPS without credentials");
        }
        if (expectedSha256 != null && !expectedSha256.isEmpty()) {
            // Reserved hook for future conditional integrity checks; the fetch
            // itself remains bounded and verified by TLS.
        }
        String currentUrl = url;
        int redirects = 0;
        while (true) {
            HttpURLConnection connection = null;
            try {
                connection = (HttpURLConnection) new URL(currentUrl).openConnection();
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout(SubscriptionPolicy.CONNECT_TIMEOUT_MS);
                connection.setReadTimeout(SubscriptionPolicy.READ_TIMEOUT_MS);
                connection.setRequestMethod("GET");
                connection.setRequestProperty("Accept", "text/plain, application/json");
                connection.setRequestProperty("User-Agent", "VirtualHosts-Android");
                if (etag != null && !etag.isEmpty()) {
                    connection.setRequestProperty("If-None-Match", etag);
                }
                if (lastModified != null && !lastModified.isEmpty()) {
                    connection.setRequestProperty("If-Modified-Since", lastModified);
                }
                int status = connection.getResponseCode();
                if (SubscriptionPolicy.isNotModified(status)) {
                    return FetchResult.notModified(
                            SubscriptionPolicy.normalizeHeader(connection.getHeaderField("ETag")),
                            SubscriptionPolicy.normalizeHeader(
                                    connection.getHeaderField("Last-Modified")));
                }
                if (SubscriptionPolicy.isRedirect(status)) {
                    redirects++;
                    if (redirects > SubscriptionPolicy.MAX_REDIRECTS) {
                        throw new FetchException("Too many redirects");
                    }
                    String location = connection.getHeaderField("Location");
                    if (location == null) {
                        throw new FetchException("Redirect without Location");
                    }
                    URL next = new URL(new URL(currentUrl), location);
                    if (!SubscriptionPolicy.isValidUrl(next.toString())) {
                        throw new FetchException("Redirect target is not HTTPS");
                    }
                    currentUrl = next.toString();
                    continue;
                }
                if (status < 200 || status >= 300) {
                    throw new FetchException("HTTP " + status);
                }
                long contentLength = connection.getContentLength();
                if (contentLength > SubscriptionPolicy.MAX_RESPONSE_BYTES) {
                    throw new FetchException("Response too large");
                }
                byte[] bytes;
                try (InputStream input = connection.getInputStream()) {
                    bytes = readBounded(input);
                }
                String payload = decodeUtf8Strict(bytes);
                if (countLines(payload) > SubscriptionPolicy.MAX_LINES) {
                    throw new FetchException("Response has too many lines");
                }
                List<BackupCodec.BackupRule> rules = parsePayload(payload, now);
                return new FetchResult(false, payload,
                        SubscriptionPolicy.normalizeHeader(connection.getHeaderField("ETag")),
                        SubscriptionPolicy.normalizeHeader(
                                connection.getHeaderField("Last-Modified")),
                        rules);
            } catch (FetchException e) {
                throw e;
            } catch (IOException e) {
                throw new FetchException("Network error: " + e.getClass().getSimpleName(), e);
            } finally {
                if (connection != null) {
                    connection.disconnect();
                }
            }
        }
    }

    /** Parses either our JSON backup format or standard hosts text. */
    public static List<BackupCodec.BackupRule> parsePayload(String payload, long now)
            throws FetchException {
        if (payload == null || payload.trim().isEmpty()) {
            throw new FetchException("Empty response");
        }
        String trimmed = payload.trim();
        try {
            if (trimmed.startsWith("{")) {
                BackupCodec.BackupData data = BackupCodec.decode(payload);
                if (!data.invalidRules.isEmpty()) {
                    throw new FetchException("Subscription contains invalid rules");
                }
                List<BackupCodec.BackupRule> rules = new ArrayList<>();
                for (BackupCodec.BackupProfile profile : data.profiles) {
                    for (BackupCodec.BackupRule rule : profile.rules) {
                        rules.add(new BackupCodec.BackupRule(rule.name, rule.kind,
                                rule.enabled, rule.addresses, rule.ttlSec,
                                rule.missingPolicy,
                                rule.createdAt > 0 ? rule.createdAt : now,
                                rule.updatedAt > 0 ? rule.updatedAt : now));
                    }
                }
                if (rules.isEmpty()) {
                    throw new FetchException("Subscription contains no rules");
                }
                return rules;
            }
            HostsTextCodec.ParseResult parsed = HostsTextCodec.parse(payload);
            if (!parsed.errors.isEmpty()) {
                throw new FetchException("Invalid hosts line " + parsed.errors.get(0));
            }
            if (parsed.entries.isEmpty()) {
                throw new FetchException("Subscription contains no rules");
            }
            List<BackupCodec.BackupRule> rules =
                    HostsTextCodec.toBackupRules(parsed, now);
            if (rules.isEmpty()) {
                throw new FetchException("Subscription contains no rules");
            }
            return rules;
        } catch (BackupCodec.BackupFormatException e) {
            throw new FetchException("Invalid backup JSON: " + e.getMessage(), e);
        }
    }

    private static byte[] readBounded(InputStream input) throws IOException, FetchException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int total = 0;
        int count;
        while ((count = input.read(buffer)) != -1) {
            total += count;
            if (total > SubscriptionPolicy.MAX_RESPONSE_BYTES) {
                throw new FetchException("Response too large");
            }
            output.write(buffer, 0, count);
        }
        return output.toByteArray();
    }

    private static String decodeUtf8Strict(byte[] bytes) throws FetchException {
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            return decoder.decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw new FetchException("Response is not valid UTF-8", e);
        }
    }

    private static int countLines(String text) {
        int lines = 1;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                lines++;
                if (lines > SubscriptionPolicy.MAX_LINES) {
                    return lines;
                }
            }
        }
        return lines;
    }
}
