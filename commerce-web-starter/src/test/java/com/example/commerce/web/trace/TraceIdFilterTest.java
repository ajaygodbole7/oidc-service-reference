package com.example.commerce.web.trace;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class TraceIdFilterTest {

  private final TraceIdFilter filter = new TraceIdFilter();

  @AfterEach
  void clearMdc() {
    MDC.clear();
  }

  @Test
  void copiesHeaderIntoMdcDuringRequestAndRemovesAfter() throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest();
    request.addHeader(TraceIdFilter.TRACE_ID_HEADER, "trace-abc");
    MockHttpServletResponse response = new MockHttpServletResponse();

    String[] seenDuringChain = new String[1];
    FilterChain chain = (req, res) -> seenDuringChain[0] = MDC.get(TraceIdFilter.TRACE_ID_MDC_KEY);

    filter.doFilter(request, response, chain);

    assertThat(seenDuringChain[0]).isEqualTo("trace-abc"); // present inside the chain
    assertThat(MDC.get(TraceIdFilter.TRACE_ID_MDC_KEY)).isNull(); // cleared in finally
  }

  @Test
  void clearsMdcEvenWhenChainThrows() {
    MockHttpServletRequest request = new MockHttpServletRequest();
    request.addHeader(TraceIdFilter.TRACE_ID_HEADER, "trace-boom");
    MockHttpServletResponse response = new MockHttpServletResponse();
    FilterChain chain = (req, res) -> {
      throw new RuntimeException("boom");
    };

    try {
      filter.doFilter(request, response, chain);
    } catch (Exception expected) {
      // swallow; we only assert MDC was cleaned up
    }

    assertThat(MDC.get(TraceIdFilter.TRACE_ID_MDC_KEY)).isNull();
  }

  @Test
  void rejectsHeaderWithControlCharactersSoItCannotForgeLogLines() throws Exception {
    // A direct-to-service request (bypassing the gateway's own trace-id sanitization) must not be
    // able to inject CR/LF into MDC, which is reflected into every problem+json body and log line.
    MockHttpServletRequest request = new MockHttpServletRequest();
    request.addHeader(TraceIdFilter.TRACE_ID_HEADER, "trace-abc\r\n2026-07-05 WARN forged-log-line");
    MockHttpServletResponse response = new MockHttpServletResponse();

    String[] seenDuringChain = new String[] {"sentinel"};
    FilterChain chain = (req, res) -> seenDuringChain[0] = MDC.get(TraceIdFilter.TRACE_ID_MDC_KEY);

    filter.doFilter(request, response, chain);

    assertThat(seenDuringChain[0]).isNull(); // ignored: the request simply runs untraced
    assertThat(MDC.get(TraceIdFilter.TRACE_ID_MDC_KEY)).isNull();
  }

  @Test
  void rejectsOverlongHeader() throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest();
    request.addHeader(TraceIdFilter.TRACE_ID_HEADER, "a".repeat(129));
    MockHttpServletResponse response = new MockHttpServletResponse();

    String[] seenDuringChain = new String[] {"sentinel"};
    FilterChain chain = (req, res) -> seenDuringChain[0] = MDC.get(TraceIdFilter.TRACE_ID_MDC_KEY);

    filter.doFilter(request, response, chain);

    assertThat(seenDuringChain[0]).isNull();
    assertThat(MDC.get(TraceIdFilter.TRACE_ID_MDC_KEY)).isNull();
  }

  @Test
  void acceptsAGatewayShapedTraceIdWithColonAndHyphen() throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest();
    request.addHeader(TraceIdFilter.TRACE_ID_HEADER, "trace-1730_800000:42");
    MockHttpServletResponse response = new MockHttpServletResponse();

    String[] seenDuringChain = new String[1];
    FilterChain chain = (req, res) -> seenDuringChain[0] = MDC.get(TraceIdFilter.TRACE_ID_MDC_KEY);

    filter.doFilter(request, response, chain);

    assertThat(seenDuringChain[0]).isEqualTo("trace-1730_800000:42");
  }

  @Test
  void missingHeaderLeavesMdcUntouched() throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest(); // no X-Trace-Id
    MockHttpServletResponse response = new MockHttpServletResponse();

    String[] seenDuringChain = new String[] {"sentinel"};
    FilterChain chain = (req, res) -> seenDuringChain[0] = MDC.get(TraceIdFilter.TRACE_ID_MDC_KEY);

    filter.doFilter(request, response, chain);

    assertThat(seenDuringChain[0]).isNull();
    assertThat(MDC.get(TraceIdFilter.TRACE_ID_MDC_KEY)).isNull();
  }
}
