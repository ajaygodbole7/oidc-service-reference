package com.example.commerce.cart.web;

import com.example.commerce.cart.domain.Cart;
import com.example.commerce.cart.domain.CartItem;
import com.example.commerce.cart.domain.CartRepository;
import com.example.commerce.cart.domain.Money;
import com.example.commerce.cart.service.CartNotFoundException;
import com.example.commerce.security.ServicePrincipal;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RestController;

@RestController
class InternalCartController {

  private final CartRepository repository;

  InternalCartController(CartRepository repository) {
    this.repository = repository;
  }

  @GetMapping("/internal/carts/by-subject/{subject}")
  CartSnapshotResponse cartBySubject(
      @RequestAttribute("servicePrincipal") ServicePrincipal servicePrincipal,
      @PathVariable String subject) {
    Cart cart = repository.findByOwnerSub(subject)
        .orElseThrow(() -> new CartNotFoundException("cart not found for subject"));
    return CartSnapshotResponse.from(cart);
  }

  record CartSnapshotResponse(String id, List<Line> lines) {

    static CartSnapshotResponse from(Cart cart) {
      return new CartSnapshotResponse(
          cart.id().value(),
          cart.items().stream().map(Line::from).toList());
    }
  }

  record Line(String productId, int quantity, long unitPriceCents, String currency) {

    static Line from(CartItem item) {
      return new Line(
          item.productId().value(),
          item.quantity().value(),
          cents(item.unitPrice()),
          item.unitPrice().currency());
    }
  }

  private static long cents(Money money) {
    return money.amount().movePointRight(2).longValueExact();
  }
}
