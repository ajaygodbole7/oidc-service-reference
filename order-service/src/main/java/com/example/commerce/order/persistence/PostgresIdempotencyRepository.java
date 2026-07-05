package com.example.commerce.order.persistence;

import com.example.commerce.order.domain.IdempotencyKey;
import com.example.commerce.order.domain.Money;
import com.example.commerce.order.domain.OrderId;
import com.example.commerce.order.domain.OrderLine;
import com.example.commerce.order.domain.ProductId;
import com.example.commerce.order.service.CartSnapshot;
import com.example.commerce.order.service.IdempotencyRecord;
import com.example.commerce.order.service.IdempotencyRepository;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Optional;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.jdbc.core.JdbcAggregateTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Postgres-backed checkout idempotency. The unique {@code (subject, idempotency_key)}
 * constraint is the atomic claim gate; no read-then-write shortcut decides ownership.
 */
// Non-final so Spring can create the CGLIB proxy for @Transactional(REQUIRES_NEW) on claim().
public class PostgresIdempotencyRepository implements IdempotencyRepository {

  private static final JsonMapper JSON = JsonMapper.builder().findAndAddModules().build();

  private final OrderIdempotencyRowRepository rows;
  private final JdbcAggregateTemplate aggregateTemplate;

  public PostgresIdempotencyRepository(
      OrderIdempotencyRowRepository rows, JdbcAggregateTemplate aggregateTemplate) {
    this.rows = rows;
    this.aggregateTemplate = aggregateTemplate;
  }

  @Override
  public Optional<IdempotencyRecord> find(String subject, IdempotencyKey key) {
    return rows.findBySubjectAndIdempotencyKey(subject, key.value())
        .map(PostgresIdempotencyRepository::toDomain);
  }

  @Override
  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public boolean claim(
      String subject,
      IdempotencyKey key,
      String requestFingerprint,
      OrderId reservedOrderId,
      CartSnapshot cartSnapshot) {
    try {
      aggregateTemplate.insert(new OrderIdempotencyRow(
          null,
          subject,
          key.value(),
          requestFingerprint,
          reservedOrderId.value(),
          cartSnapshot.id().value(),
          serializeLines(cartSnapshot)));
      return true;
    } catch (DuplicateKeyException exception) {
      if (!isIdempotencyKeyConflict(exception)) {
        throw exception;
      }
      return false;
    }
  }

  @Override
  public void linkOrder(String subject, IdempotencyKey key, OrderId orderId) {
    OrderIdempotencyRow existing = rows.findBySubjectAndIdempotencyKey(subject, key.value())
        .orElseThrow(() -> new IllegalStateException("idempotency record not claimed"));
    if (!orderId.value().equals(existing.orderId())) {
      throw new IllegalStateException("idempotency record linked to a different order");
    }
    aggregateTemplate.update(new OrderIdempotencyRow(
        existing.id(),
        existing.subject(),
        existing.idempotencyKey(),
        existing.requestFingerprint(),
        orderId.value(),
        existing.snapshotCartId(),
        existing.snapshotLinesJson()));
  }

  private static IdempotencyRecord toDomain(OrderIdempotencyRow row) {
    return new IdempotencyRecord(
        row.subject(),
        new IdempotencyKey(row.idempotencyKey()),
        row.requestFingerprint(),
        new OrderId(row.orderId()),
        new CartSnapshot(
            new com.example.commerce.order.domain.CartId(row.snapshotCartId()),
            deserializeLines(row.snapshotLinesJson())));
  }

  private static String serializeLines(CartSnapshot cartSnapshot) {
    SnapshotLine[] lines = cartSnapshot.lines().stream()
        .map(line -> new SnapshotLine(
            line.productId().value(),
            line.quantity(),
            line.unitPrice().amount(),
            line.unitPrice().currency()))
        .toArray(SnapshotLine[]::new);
    try {
      return JSON.writeValueAsString(lines);
    } catch (JacksonException exception) {
      throw new IllegalStateException("failed to serialize cart snapshot", exception);
    }
  }

  private static java.util.List<OrderLine> deserializeLines(String json) {
    try {
      SnapshotLine[] lines = JSON.readValue(json, SnapshotLine[].class);
      return Arrays.stream(lines)
          .map(line -> new OrderLine(
              new ProductId(line.productId()),
              line.quantity(),
              new Money(line.unitPriceAmount(), line.unitPriceCurrency())))
          .toList();
    } catch (JacksonException exception) {
      throw new IllegalStateException("failed to deserialize cart snapshot", exception);
    }
  }

  private record SnapshotLine(
      String productId,
      int quantity,
      BigDecimal unitPriceAmount,
      String unitPriceCurrency) {
  }

  private static boolean isIdempotencyKeyConflict(DuplicateKeyException exception) {
    String message = String.valueOf(exception.getMostSpecificCause().getMessage());
    return message.contains("order_idempotency_subject_idempotency_key_key")
        || message.contains("order_idempotency_subject_idempotency_key");
  }
}
