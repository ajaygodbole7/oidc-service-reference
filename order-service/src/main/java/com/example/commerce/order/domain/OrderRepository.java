package com.example.commerce.order.domain;

import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

public interface OrderRepository {

  Optional<Order> findById(OrderId orderId);

  /**
   * Returns a subject's own orders in descending id order, keyset-paginated after {@code afterId}.
   * Order ownership is intrinsic (server-set {@code owner_sub}); this is identity-scoped retrieval
   * for the authenticated subject's history, authorized by the orders:read scope, not a per-resource
   * SpiceDB grant.
   */
  List<Order> findPageByOwnerSub(String ownerSub, @Nullable String afterId, int limit);

  Order save(Order order);
}
