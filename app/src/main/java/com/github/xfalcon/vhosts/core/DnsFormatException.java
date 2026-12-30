package com.github.xfalcon.vhosts.core;

/** Raised when a DNS wire message or TCP frame is malformed. */
public class DnsFormatException extends Exception {
    public DnsFormatException(String message) {
        super(message);
    }

    public DnsFormatException(String message, Throwable cause) {
        super(message, cause);
    }
}
