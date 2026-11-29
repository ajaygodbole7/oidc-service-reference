package com.example.commerce.payment.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.commerce.payment.domain.PaymentAuthorization;
import com.example.commerce.payment.domain.PaymentAuthorizationRepository;
import com.example.commerce.payment.service.PaymentApplicationService;
import com.example.commerce.security.InvalidTokenException;
import com.example.commerce.security.ServicePrincipal;
import com.example.commerce.web.error.CommerceErrorProperties;
import com.example.commerce.web.error.GlobalExceptionHandler;
import com.example.commerce.web.error.ProblemDetailFactory;
import com.example.commerce.web.error.ProblemDetailWriter;
import com.example.commerce.web.tsid.TsidGenerator;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.json.ProblemDetailJacksonMixin;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;
import tools.jackson.databind.json.JsonMapper;

class PaymentWebTest {

  private final RecordingRepository repository = new RecordingRepository();
  private final PaymentApplicationService service = new PaymentApplicationService(
      repository,
      tsidGenerator(),
      Clock.fixed(Instant.parse("2026-06-20T12:00:00Z"), ZoneOffset.UTC),
      "order-service",
      "payments:authorize");
  private final MockMvc mockMvc = MockMvcBuilders
      .standaloneSetup(new PaymentController(service))
      .addFilters(new ServicePrincipalFilter(this::principalForToken, problemDetailWriter()))
      .setControllerAdvice(new GlobalExceptionHandler(errorProperties()))
      .setValidator(validator())
      .build();

  @Test
  void valid_order_service_call_authorizes_payment() throws Exception {
    mockMvc.perform(post("/internal/payments/authorize")
            .header(HttpHeaders.AUTHORIZATION, "Bearer order-token")
            .header("Idempotency-Key", "pay-key-1")
            .contentType(MediaType.APPLICATION_JSON)
            .content(paymentJson("order-1", "alice", "19.99")))
        .andExpect(status().isOk())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
        // TSID, not the legacy "pay_" + UUID: 13-char Crockford base32, no prefix.
        .andExpect(jsonPath("$.paymentId").value(org.hamcrest.Matchers.not(org.hamcrest.Matchers.startsWith("pay_"))))
        .andExpect(jsonPath("$.paymentId").value(org.hamcrest.Matchers.matchesPattern("[0-9A-HJKMNP-TV-Z]{13}")))
        .andExpect(jsonPath("$.status").value("AUTHORIZED"))
        .andExpect(jsonPath("$.orderId").value("order-1"));

    assertThat(repository.saveCount()).isEqualTo(1);
  }

  @Test
  void user_commerce_api_token_is_rejected_before_service_runs() throws Exception {
    mockMvc.perform(post("/internal/payments/authorize")
            .header(HttpHeaders.AUTHORIZATION, "Bearer user-commerce-token")
            .header("Idempotency-Key", "pay-key-1")
            .contentType(MediaType.APPLICATION_JSON)
            .content(paymentJson("order-1", "alice", "19.99")))
        .andExpect(status().isUnauthorized())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.type").value(typeFor("invalid-token")))
        .andExpect(jsonPath("$.title").value("Unauthorized"))
        .andExpect(jsonPath("$.status").value(401))
        .andExpect(jsonPath("$.detail").value("invalid bearer token"))
        .andExpect(jsonPath("$.errorCode").value("INVALID_TOKEN"));

    assertThat(repository.saveCount()).isZero();
  }

  @Test
  void wrong_client_token_is_rejected_before_service_runs() throws Exception {
    mockMvc.perform(post("/internal/payments/authorize")
            .header(HttpHeaders.AUTHORIZATION, "Bearer wrong-client-token")
            .header("Idempotency-Key", "pay-key-1")
            .contentType(MediaType.APPLICATION_JSON)
            .content(paymentJson("order-1", "alice", "19.99")))
        .andExpect(status().isUnauthorized())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.type").value(typeFor("invalid-token")))
        .andExpect(jsonPath("$.title").value("Unauthorized"))
        .andExpect(jsonPath("$.status").value(401))
        .andExpect(jsonPath("$.detail").value("invalid bearer token"))
        .andExpect(jsonPath("$.errorCode").value("INVALID_TOKEN"));

    assertThat(repository.saveCount()).isZero();
  }

  @Test
  void missing_idempotency_key_returns_problem_json_before_save() throws Exception {
    // A missing required header is a BadRequestException -> 400 "Bad request" via the starter advice.
    // Post-Phase-2 reconciliation: this is 400 (not 422), with the full RFC 9457 shape.
    mockMvc.perform(post("/internal/payments/authorize")
            .header(HttpHeaders.AUTHORIZATION, "Bearer order-token")
            .contentType(MediaType.APPLICATION_JSON)
            .content(paymentJson("order-1", "alice", "19.99")))
        .andExpect(status().isBadRequest())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.status").value(400))
        .andExpect(jsonPath("$.type").value(typeFor("idempotency-key-required")))
        .andExpect(jsonPath("$.title").value("Bad request"))
        .andExpect(jsonPath("$.detail").value("Idempotency-Key is required"))
        .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_KEY_REQUIRED"));

    assertThat(repository.saveCount()).isZero();
  }

  @Test
  void invalid_body_returns_validation_problem_detail() throws Exception {
    // Blank/missing required fields fail bean validation -> MethodArgumentNotValidException
    // -> 400 "Invalid request" (slug validation-failed) via the starter advice.
    String invalidBody = """
        {
          "orderId": "",
          "userSub": "",
          "amount": null,
          "currency": ""
        }
        """;

    mockMvc.perform(post("/internal/payments/authorize")
            .header(HttpHeaders.AUTHORIZATION, "Bearer order-token")
            .header("Idempotency-Key", "pay-key-1")
            .contentType(MediaType.APPLICATION_JSON)
            .content(invalidBody))
        .andExpect(status().isBadRequest())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.status").value(400))
        .andExpect(jsonPath("$.type").value(typeFor("validation-failed")))
        .andExpect(jsonPath("$.title").value("Invalid request"))
        .andExpect(jsonPath("$.detail").value("request validation failed"))
        .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"));

    assertThat(repository.saveCount()).isZero();
  }

  @Test
  void unauthorized_caller_past_filter_returns_403_problem_detail() throws Exception {
    // A token that VALIDATES (filter passes) but resolves to a principal that is not the
    // order-service caller. The service-layer defense-in-depth guard denies with 403: the caller is
    // authenticated but not authorized (not a 422 business-rule violation).
    mockMvc.perform(post("/internal/payments/authorize")
            .header(HttpHeaders.AUTHORIZATION, "Bearer valid-but-unauthorized-token")
            .header("Idempotency-Key", "pay-key-1")
            .contentType(MediaType.APPLICATION_JSON)
            .content(paymentJson("order-1", "alice", "19.99")))
        .andExpect(status().isForbidden())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.status").value(403))
        .andExpect(jsonPath("$.type").value(typeFor("authorization-denied")));

    assertThat(repository.saveCount()).isZero();
  }

  @Test
  void valid_token_missing_the_service_scope_is_403_insufficient_scope_at_the_filter() throws Exception {
    // RFC 6750: a valid token that lacks the required scope is insufficient_scope (403), distinct
    // from an invalid token (401). The caller should learn it needs a different grant, not a new token.
    mockMvc.perform(post("/internal/payments/authorize")
            .header(HttpHeaders.AUTHORIZATION, "Bearer missing-scope-token")
            .header("Idempotency-Key", "pay-key-1")
            .contentType(MediaType.APPLICATION_JSON)
            .content(paymentJson("order-1", "alice", "19.99")))
        .andExpect(status().isForbidden())
        .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE,
            org.hamcrest.Matchers.containsString("error=\"insufficient_scope\"")))
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.status").value(403));

    assertThat(repository.saveCount()).isZero();
  }

  @Test
  void idempotency_collision_returns_conflict_before_second_save() throws Exception {
    mockMvc.perform(post("/internal/payments/authorize")
            .header(HttpHeaders.AUTHORIZATION, "Bearer order-token")
            .header("Idempotency-Key", "pay-key-1")
            .contentType(MediaType.APPLICATION_JSON)
            .content(paymentJson("order-1", "alice", "19.99")))
        .andExpect(status().isOk());

    mockMvc.perform(post("/internal/payments/authorize")
            .header(HttpHeaders.AUTHORIZATION, "Bearer order-token")
            .header("Idempotency-Key", "pay-key-1")
            .contentType(MediaType.APPLICATION_JSON)
            .content(paymentJson("order-1", "alice", "29.99")))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.title").value("Conflict"))
        .andExpect(jsonPath("$.errorCode").value("IDEMPOTENCY_CONFLICT"));

    assertThat(repository.saveCount()).isEqualTo(1);
  }

  private ServicePrincipal principalForToken(String token) {
    return switch (token) {
      case "order-token" -> new ServicePrincipal("order-service", Set.of("payments:authorize"), "fp-order");
      // Validates fine (filter passes) but is the wrong S2S caller -> service guard fires (403).
      case "valid-but-unauthorized-token" ->
          new ServicePrincipal("cart-service", Set.of("payments:authorize"), "fp-cart");
      case "user-commerce-token" -> throw new InvalidTokenException("wrong audience commerce-api");
      case "missing-scope-token" -> throw new com.example.commerce.security.AuthorizationDeniedException(
          "missing required service scope payments:authorize",
          com.example.commerce.security.DecisionTrace.scope(
              false, "payments:authorize", "service:order-service", "fp-order"));
      case "wrong-client-token" -> throw new InvalidTokenException("unexpected service caller");
      default -> throw new InvalidTokenException("invalid token");
    };
  }

  /** The RFC 9457 {@code type} URI: base-url + "/" + slug, matching the GlobalExceptionHandler. */
  private static String typeFor(String slug) {
    return "https://errors.example.com/payment/" + slug;
  }

  private static String paymentJson(String orderId, String userSub, String amount) {
    return """
        {
          "orderId": "%s",
          "userSub": "%s",
          "amount": %s,
          "currency": "USD",
          "paymentMethodId": "pm-card-1"
        }
        """.formatted(orderId, userSub, amount);
  }

  private static LocalValidatorFactoryBean validator() {
    LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
    validator.afterPropertiesSet();
    return validator;
  }

  /** Fixed 13-char Crockford base32 TSID so the wire shape is asserted deterministically. */
  private static TsidGenerator tsidGenerator() {
    return () -> "0GZ4Y2K1P3M7Q";
  }

  private static CommerceErrorProperties errorProperties() {
    CommerceErrorProperties properties = new CommerceErrorProperties();
    properties.setBaseUrl("https://errors.example.com/payment");
    return properties;
  }

  private static ProblemDetailWriter problemDetailWriter() {
    return new ProblemDetailWriter(
        new ProblemDetailFactory(errorProperties()),
        JsonMapper.builder().addMixIn(ProblemDetail.class, ProblemDetailJacksonMixin.class).build());
  }

  private static final class RecordingRepository implements PaymentAuthorizationRepository {

    private final Map<String, PaymentAuthorization> byIdempotencyKey = new LinkedHashMap<>();
    private int saveCount;

    @Override
    public Optional<PaymentAuthorization> findByIdempotencyKey(String idempotencyKey) {
      return Optional.ofNullable(byIdempotencyKey.get(idempotencyKey));
    }

    @Override
    public PaymentAuthorization save(PaymentAuthorization authorization) {
      saveCount++;
      byIdempotencyKey.put(authorization.idempotencyKey(), authorization);
      return authorization;
    }

    int saveCount() {
      return saveCount;
    }
  }
}
