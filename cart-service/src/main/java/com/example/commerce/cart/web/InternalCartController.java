package com.example.commerce.cart.web;

import com.example.commerce.cart.domain.Cart;
import com.example.commerce.cart.domain.CartItem;
import com.example.commerce.cart.domain.CartId;
import com.example.commerce.cart.domain.Money;
import com.example.commerce.cart.service.CartApplicationService;
import com.example.commerce.security.ServicePrincipal;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
class InternalCartController {

  private final CartApplicationService service;

  InternalCartController(CartApplicationService service) {
    this.service = service;
  }

  @GetMapping("/internal/carts/by-subject/{subject}")
  CartSnapshotResponse cartBySubject(
      @RequestAttribute("servicePrincipal") ServicePrincipal servicePrincipal,
      @PathVariable String subject) {
    Cart cart = service.snapshotForCheckout(servicePrincipal, subject);
    return CartSnapshotResponse.from(cart);
  }

  @DeleteMapping("/internal/carts/by-subject/{subject}/items")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void clearCartBySubject(
      @RequestAttribute("servicePrincipal") ServicePrincipal servicePrincipal,
      @PathVariable String subject,
      @RequestParam String cartId) {
    service.clearAfterCheckout(servicePrincipal, subject, new CartId(cartId));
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
