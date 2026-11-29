package com.example.commerce.catalog.service;

import com.example.commerce.catalog.domain.Product;
import com.example.commerce.catalog.domain.ProductId;
import com.example.commerce.catalog.domain.ProductRepository;
import com.example.commerce.security.CommercePrincipal;
import com.example.commerce.security.DecisionTrace;
import com.example.commerce.security.ScopeAuthorizer;
import com.example.commerce.web.pagination.CursorPaginator;
import com.example.commerce.web.pagination.Page;
import java.util.List;
import org.jspecify.annotations.Nullable;

public final class CatalogApplicationService {

  private static final String CATALOG_WRITE = "catalog:write";

  private final ProductRepository repository;
  private final ScopeAuthorizer scopeAuthorizer;
  private final CursorPaginator paginator;

  public CatalogApplicationService(
      ProductRepository repository,
      ScopeAuthorizer scopeAuthorizer,
      CursorPaginator paginator) {
    this.repository = repository;
    this.scopeAuthorizer = scopeAuthorizer;
    this.paginator = paginator;
  }

  /**
   * One keyset page of products ordered by id (TSID, so insertion-time-sortable). {@code limit} is
   * clamped by {@link CursorPaginator#resolveLimit} (null/&lt;1 -&gt; default, &gt;max -&gt; capped); a null or
   * malformed cursor starts at the first page. The repository over-fetches {@code limit + 1} rows so
   * the paginator can split off {@code nextCursor}.
   */
  public Page<Product> listProducts(@Nullable Integer limit, @Nullable String cursor) {
    int pageSize = paginator.resolveLimit(limit);
    String afterId = CursorPaginator.decodeCursor(cursor);
    List<Product> fetched = repository.findPage(afterId, pageSize + 1);
    return CursorPaginator.paginate(fetched, pageSize, product -> product.id().value());
  }

  public Product getProduct(ProductId productId) {
    return repository.findById(productId)
        .orElseThrow(() -> new ProductNotFoundException(productId));
  }

  public CatalogResult createProduct(CommercePrincipal principal, CreateProductCommand command) {
    DecisionTrace trace = requireCatalogWrite(principal);
    Product product = new Product(
        command.productId(),
        command.sku(),
        command.name(),
        command.price(),
        command.inventoryStatus(),
        command.storeId());
    repository.save(product);
    return new CatalogResult(product, trace);
  }

  public CatalogResult updateProduct(
      CommercePrincipal principal, ProductId productId, UpdateProductCommand command) {
    DecisionTrace trace = requireCatalogWrite(principal);
    Product current = getProduct(productId);
    Product updated = current.update(command.name(), command.price(), command.inventoryStatus());
    repository.save(updated);
    return new CatalogResult(updated, trace);
  }

  private DecisionTrace requireCatalogWrite(CommercePrincipal principal) {
    // catalog:write is an IdP-conferred ROLE (merchants group), not a requestable scope: require the
    // role explicitly so a same-named scope can never stand in for it.
    return scopeAuthorizer.requireRole(principal, CATALOG_WRITE);
  }
}
