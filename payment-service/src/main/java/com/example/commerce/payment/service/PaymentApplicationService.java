package com.example.commerce.payment.service;

import com.example.commerce.payment.domain.PaymentAuthorization;
import com.example.commerce.payment.domain.PaymentAuthorizationRepository;
import com.example.commerce.payment.domain.PaymentStatus;
import com.example.commerce.security.ServicePrincipal;
import com.example.commerce.web.tsid.TsidGenerator;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.HexFormat;
import org.springframework.dao.DuplicateKeyException;

public final class PaymentApplicationService {

  private final PaymentAuthorizationRepository repository;
  private final TsidGenerator tsidGenerator;
  private final Clock clock;
  private final String expectedClientId;
  private final String requiredScope;

  public PaymentApplicationService(
      PaymentAuthorizationRepository repository,
      TsidGenerator tsidGenerator,
      Clock clock,
      String expectedClientId,
      String requiredScope) {
    this.repository = repository;
    this.tsidGenerator = tsidGenerator;
    this.clock = clock;
    this.expectedClientId = expectedClientId;
    this.requiredScope = requiredScope;
  }

  public PaymentAuthorization authorize(
      ServicePrincipal principal, String idempotencyKey, AuthorizePaymentCommand command) {
    requireOrderService(principal);
    String normalizedKey = normalizeIdempotencyKey(idempotencyKey);
    String commandFingerprint = fingerprint(command);
    return repository.findByIdempotencyKey(normalizedKey)
        .map(existing -> replayOrReject(existing, commandFingerprint))
        .orElseGet(() -> createAuthorization(normalizedKey, commandFingerprint, command));
  }

  private void requireOrderService(ServicePrincipal principal) {
    if (!expectedClientId.equals(principal.clientId())) {
      throw new PaymentAuthorizationException("unexpected payment caller");
    }
    if (!principal.hasScope(requiredScope)) {
      throw new PaymentAuthorizationException("missing required service scope " + requiredScope);
    }
  }

  private static String normalizeIdempotencyKey(String idempotencyKey) {
    if (idempotencyKey == null || idempotencyKey.isBlank()) {
      throw new MissingIdempotencyKeyException("Idempotency-Key is required");
    }
    return idempotencyKey.trim();
  }

  private PaymentAuthorization replayOrReject(
      PaymentAuthorization existing, String commandFingerprint) {
    if (!existing.commandFingerprint().equals(commandFingerprint)) {
      throw new PaymentIdempotencyConflictException("Idempotency-Key reused with different command");
    }
    return existing;
  }

  private PaymentAuthorization createAuthorization(
      String idempotencyKey, String commandFingerprint, AuthorizePaymentCommand command) {
    PaymentAuthorization authorization = new PaymentAuthorization(
        tsidGenerator.newId(),
        command.orderId(),
        command.userSub(),
        command.amount(),
        PaymentStatus.AUTHORIZED,
        idempotencyKey,
        commandFingerprint,
        clock.instant());
    try {
      return repository.save(authorization);
    } catch (DuplicateKeyException exception) {
      return repository.findByIdempotencyKey(idempotencyKey)
          .map(existing -> replayOrReject(existing, commandFingerprint))
          .orElseThrow(() -> exception);
    }
  }

  private static String fingerprint(AuthorizePaymentCommand command) {
    String canonical = command.orderId().value() + "\n"
        + command.userSub() + "\n"
        + command.amount().currency() + "\n"
        + command.amount().amount().toPlainString() + "\n"
        + command.paymentMethodId();
    try {
      byte[] digest = MessageDigest.getInstance("SHA-256")
          .digest(canonical.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(digest).substring(0, 16);
    } catch (Exception e) {
      throw new IllegalStateException("SHA-256 unavailable", e);
    }
  }
}
