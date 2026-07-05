package com.example.commerce.order.integration;

import com.example.commerce.web.error.BusinessRuleException;

/**
 * Raised when payment-service returns a settled non-authorized answer (decline, 4xx,
 * non-AUTHORIZED body, or malformed success body). Checkout treats this as a hard failure and never
 * persists an order.
 *
 * <p>Maps to a 422 problem detail through the shared web starter. Retryable transport/outage
 * failures use {@link TransientPaymentException} instead.
 */
public final class PaymentClientException extends BusinessRuleException {

  public PaymentClientException(String message) {
    super("payment-authorization-failed", message);
  }

  public PaymentClientException(String message, Throwable cause) {
    super("payment-authorization-failed", message, cause);
  }
}
