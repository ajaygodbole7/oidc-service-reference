package com.example.commerce.web.trace;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.regex.Pattern;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Copies the gateway-supplied {@code X-Trace-Id} request header into MDC key {@code traceId} for the
 * duration of the request, then clears it in a finally block so the worker thread never leaks a
 * trace id into the next request. The advice reads the same MDC key for the problem-detail
 * {@code traceId} extension.
 */
// Runs before the per-service auth filters so a filter-written 401 (and every log line) carries the
// trace id that the GlobalExceptionHandler / ProblemDetailWriter read from MDC.
@Order(Ordered.HIGHEST_PRECEDENCE)
public final class TraceIdFilter extends OncePerRequestFilter {

  /** Inbound header set by the gateway. */
  public static final String TRACE_ID_HEADER = "X-Trace-Id";

  /** MDC key; matches the {@code logging.pattern.correlation} each service configures. */
  public static final String TRACE_ID_MDC_KEY = "traceId";

  private static final int MAX_TRACE_ID_LENGTH = 128;

  // The bounded shape the gateway emits (see bff-session.lua valid_trace_id): an alphanumeric
  // first char, then [A-Za-z0-9_:-], up to 128 chars. A direct-to-service request that bypasses the
  // gateway's own sanitization must not be able to inject CR/LF, Unicode line separators, or an
  // oversized value here, because the trace id is reflected into every problem+json body and log
  // line. An invalid id is ignored — the request runs untraced (fail safe).
  private static final Pattern TRACE_ID_PATTERN = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_:-]*");

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
      throws ServletException, IOException {
    String traceId = request.getHeader(TRACE_ID_HEADER);
    boolean present = traceId != null && isValidTraceId(traceId);
    if (present) {
      MDC.put(TRACE_ID_MDC_KEY, traceId);
    }
    try {
      filterChain.doFilter(request, response);
    } finally {
      if (present) {
        MDC.remove(TRACE_ID_MDC_KEY);
      }
    }
  }

  private static boolean isValidTraceId(String value) {
    return !value.isEmpty()
        && value.length() <= MAX_TRACE_ID_LENGTH
        && TRACE_ID_PATTERN.matcher(value).matches();
  }
}
