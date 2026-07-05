package com.example.commerce.order.persistence;

import com.example.commerce.order.domain.CartId;
import com.example.commerce.order.domain.Money;
import com.example.commerce.order.domain.Order;
import com.example.commerce.order.domain.OrderId;
import com.example.commerce.order.domain.OrderLine;
import com.example.commerce.order.domain.OrderRepository;
import com.example.commerce.order.domain.OrderStatus;
import com.example.commerce.order.domain.ProductId;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.jdbc.core.JdbcAggregateTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Postgres-backed {@link OrderRepository}. The order aggregate root owns its line collection.
 *
 * <p>The domain {@link Order} carries the observed row version after load/save, so updates assert the
 * caller-observed version. That keeps checkout's insert/replay path idempotent while preventing a
 * stale confirmed aggregate from overwriting a later cancellation.
 */
public final class PostgresOrderRepository implements OrderRepository {

  private final OrderRowRepository rows;
  private final JdbcAggregateTemplate aggregateTemplate;
  private final TransactionTemplate insertInSavepoint;

  public PostgresOrderRepository(
      OrderRowRepository rows,
      JdbcAggregateTemplate aggregateTemplate,
      PlatformTransactionManager transactionManager) {
    this.rows = rows;
    this.aggregateTemplate = aggregateTemplate;
    // NESTED = a JDBC savepoint inside the caller's transaction. save() runs within
    // OrderCheckoutPersistence's @Transactional, so on the concurrent-insert path a duplicate-key
    // INSERT would otherwise poison the whole transaction and the reload-converge SELECT below would
    // fail with Postgres 25P02 ("current transaction is aborted"). A savepoint rolls back only the
    // failed insert, leaving the outer transaction usable for the reload of the winning row.
    this.insertInSavepoint = new TransactionTemplate(transactionManager);
    this.insertInSavepoint.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
  }

  @Override
  public Optional<Order> findById(OrderId orderId) {
    return rows.findById(orderId.value()).map(PostgresOrderRepository::toDomain);
  }

  @Override
  public List<Order> findPageByOwnerSub(String ownerSub, @Nullable String afterId, int limit) {
    return rows.findPageByOwnerSub(ownerSub, afterId, limit).stream()
        .map(PostgresOrderRepository::toDomain)
        .toList();
  }

  @Override
  public Order save(Order order) {
    if (order.version() == null) {
      try {
        insertInSavepoint.executeWithoutResult(status -> aggregateTemplate.insert(toRow(order, null)));
      } catch (DuplicateKeyException concurrentInsert) {
        // A concurrent recovery for the same reserved order id won the insert. Reload the winner
        // instead of overwriting it with caller state that did not observe its version.
        return rows.findById(order.id().value())
            .map(PostgresOrderRepository::toDomain)
            .orElseThrow(() -> concurrentInsert);
      }
    } else {
      aggregateTemplate.update(toRow(order, order.version()));
    }
    return rows.findById(order.id().value())
        .map(PostgresOrderRepository::toDomain)
        .orElseThrow(() -> new IllegalStateException("saved order disappeared: " + order.id().value()));
  }

  private static OrderRow toRow(Order order, @Nullable Long version) {
    List<OrderLineRow> lines = order.lines().stream()
        .map(line -> new OrderLineRow(
            line.productId().value(),
            line.quantity(),
            line.unitPrice().amount(),
            line.unitPrice().currency()))
        .collect(Collectors.toList());
    return new OrderRow(
        order.id().value(),
        version,
        order.ownerSub(),
        order.sourceCartId().value(),
        order.total().amount(),
        order.total().currency(),
        order.paymentAuthorizationId(),
        order.createdAt(),
        order.status().name(),
        lines);
  }

  private static Order toDomain(OrderRow row) {
    List<OrderLine> lines = row.lines().stream()
        .map(line -> new OrderLine(
            new ProductId(line.productId()),
            line.quantity(),
            new Money(line.unitPriceAmount(), line.unitPriceCurrency())))
        .collect(Collectors.toList());
    return Order.rehydrated(
        new OrderId(row.id()),
        row.ownerSub(),
        new CartId(row.sourceCartId()),
        lines,
        new Money(row.totalAmount(), row.totalCurrency()),
        row.paymentAuthorizationId(),
        row.createdAt(),
        OrderStatus.valueOf(row.status()),
        row.version());
  }
}
