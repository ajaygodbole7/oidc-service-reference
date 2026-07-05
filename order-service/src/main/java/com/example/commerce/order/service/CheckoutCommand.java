package com.example.commerce.order.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

public record CheckoutCommand(String paymentMethodId, String shippingPostalCode) {

  public CheckoutCommand {
    if (paymentMethodId == null || paymentMethodId.isBlank()) {
      throw new IllegalArgumentException("paymentMethodId is required");
    }
    if (shippingPostalCode == null || shippingPostalCode.isBlank()) {
      throw new IllegalArgumentException("shippingPostalCode is required");
    }
  }

  String requestFingerprint(CartSnapshot cart) {
    String raw = "paymentMethodId=%s|shippingPostalCode=%s|cart=%s|total=%s|items=%s".formatted(
        paymentMethodId,
        shippingPostalCode,
        cart.id().value(),
        cart.total().amount().toPlainString(),
        cart.lines().stream()
            .map(line -> "%s:%d:%s".formatted(
                line.productId().value(),
                line.quantity(),
                line.unitPrice().amount().toPlainString()))
            .sorted()
            .toList());
    return sha256Hex(raw);
  }

  private static String sha256Hex(String raw) {
    try {
      byte[] digest = MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(digest);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is unavailable", e);
    }
  }
}
