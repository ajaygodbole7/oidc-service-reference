package com.example.commerce.web.error;

import java.util.regex.Pattern;

/**
 * Bounds caller-supplied text (a path id, a SKU) before it is echoed into an RFC 9457 {@code detail}
 * or a log line: CR/LF are replaced (no forged log lines) and the length is capped (no unbounded
 * reflection). One implementation for every service, so the cap and the suffix cannot drift.
 */
public final class BoundedText {

  /** Longest echoed prefix; longer input is cut and suffixed with {@code "..."}. */
  public static final int MAX_LENGTH = 32;

  private static final Pattern LINE_BREAKS = Pattern.compile("[\\r\\n]+");

  private BoundedText() {}

  public static String of(String value) {
    String sanitized = LINE_BREAKS.matcher(value).replaceAll(" ");
    return sanitized.length() > MAX_LENGTH ? sanitized.substring(0, MAX_LENGTH) + "..." : sanitized;
  }
}
