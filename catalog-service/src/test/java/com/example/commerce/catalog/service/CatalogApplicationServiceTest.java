package com.example.commerce.catalog.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.commerce.catalog.domain.InventoryStatus;
import com.example.commerce.catalog.domain.Money;
import com.example.commerce.catalog.domain.Product;
import com.example.commerce.catalog.domain.ProductId;
import com.example.commerce.catalog.domain.ProductName;
import com.example.commerce.catalog.domain.ProductRepository;
import com.example.commerce.catalog.domain.Sku;
import com.example.commerce.catalog.domain.StoreId;
import com.example.commerce.security.AuthorizationDeniedException;
import com.example.commerce.security.CommercePrincipal;
import com.example.commerce.security.DecisionTrace;
import com.example.commerce.security.ScopeAuthorizer;
import com.example.commerce.web.pagination.CursorPaginator;
import com.example.commerce.web.pagination.Page;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

class CatalogApplicationServiceTest {

  private static final String MUG_ID = "6801HWW000000";
  private static final String BAG_ID = "6801HWW00YGJ3";

  @Test
  void lists_products_without_principal_or_authorization_checks() {
    CatalogApplicationService service = service(repository());

    Page<Product> page = service.listProducts(null, null);

    assertThat(page.items()).extracting(product -> product.id().value())
        .containsExactly(MUG_ID, BAG_ID);
    assertThat(page.nextCursor()).isNull();
  }

  @Test
  void gets_product_detail_without_principal_or_authorization_checks() {
    CatalogApplicationService service = service(repository());

    Product product = service.getProduct(new ProductId(MUG_ID));

    assertThat(product.name().value()).isEqualTo("Starter Mug");
  }

  @Test
  void list_clamps_limit_above_max_and_over_fetches_by_one() {
    RecordingProductRepository repository = repository();
    CatalogApplicationService service = service(repository);

    service.listProducts(1000, null);

    // resolveLimit clamps 1000 -> 100 (max), repository fetches 100 + 1 to detect a next page.
    assertThat(repository.lastLimit()).isEqualTo(101);
  }

  @Test
  void list_null_limit_falls_back_to_default_page_size() {
    RecordingProductRepository repository = repository();
    CatalogApplicationService service = service(repository);

    service.listProducts(null, null);

    // default 20 + 1 over-fetch.
    assertThat(repository.lastLimit()).isEqualTo(21);
  }

  @Test
  void list_first_page_returns_next_cursor_when_more_rows_remain() {
    CatalogApplicationService service = service(repositoryOf(seed(5)));

    Page<Product> page = service.listProducts(2, null);

    assertThat(page.items()).extracting(product -> product.id().value())
        .containsExactly("id-0", "id-1");
    assertThat(page.nextCursor()).isEqualTo(CursorPaginator.encodeCursor("id-1"));
  }

  @Test
  void list_following_cursor_returns_next_keyset_window() {
    RecordingProductRepository repository = repositoryOf(seed(5));
    CatalogApplicationService service = service(repository);

    Page<Product> page = service.listProducts(2, CursorPaginator.encodeCursor("id-1"));

    assertThat(repository.lastAfterId()).isEqualTo("id-1");
    assertThat(page.items()).extracting(product -> product.id().value())
        .containsExactly("id-2", "id-3");
  }

  @Test
  void list_malformed_cursor_decodes_to_first_page() {
    RecordingProductRepository repository = repositoryOf(seed(5));
    CatalogApplicationService service = service(repository);

    Page<Product> page = service.listProducts(2, "!!!not-base64!!!");

    assertThat(repository.lastAfterId()).isNull();
    assertThat(page.items()).extracting(product -> product.id().value())
        .containsExactly("id-0", "id-1");
  }

  @Test
  void list_last_page_has_null_next_cursor() {
    CatalogApplicationService service = service(repositoryOf(seed(5)));

    Page<Product> page = service.listProducts(2, CursorPaginator.encodeCursor("id-2"));

    assertThat(page.items()).extracting(product -> product.id().value())
        .containsExactly("id-3", "id-4");
    assertThat(page.nextCursor()).isNull();
  }

  @Test
  void list_empty_repository_yields_empty_page_with_null_cursor() {
    CatalogApplicationService service = service(repositoryOf(List.of()));

    Page<Product> page = service.listProducts(10, null);

    assertThat(page.items()).isEmpty();
    assertThat(page.nextCursor()).isNull();
  }

  @Test
  void get_unknown_product_throws_product_not_found() {
    CatalogApplicationService service = service(repository());

    assertThatThrownBy(() -> service.getProduct(new ProductId("does-not-exist")))
        .isInstanceOf(ProductNotFoundException.class)
        .hasMessageContaining("does-not-exist");
  }

  @Test
  void create_product_without_catalog_write_scope_is_denied_at_scope_gate() {
    RecordingProductRepository repository = repository();
    CatalogApplicationService service = service(repository);

    assertThatThrownBy(() -> service.createProduct(principal("merchant"), createCommand()))
        .isInstanceOf(AuthorizationDeniedException.class)
        .hasMessageContaining("missing required role catalog:write");

    assertThat(repository.saveCount()).isZero();
  }

  @Test
  void create_product_with_catalog_write_scope_saves_and_returns_scope_trace() {
    RecordingProductRepository repository = repository();
    CatalogApplicationService service = service(repository);

    CatalogResult result = service.createProduct(merchant(), createCommand());

    assertThat(result.product().id()).isEqualTo(new ProductId("new-sku"));
    assertThat(result.trace().gate()).isEqualTo("scope");
    assertThat(result.trace().allowed()).isTrue();
    assertThat(repository.saveCount()).isEqualTo(1);
    assertThat(repository.findById(new ProductId("new-sku"))).isPresent();
  }

  @Test
  void create_product_with_catalog_write_only_as_a_requestable_scope_is_denied() {
    // A client-requestable scope that happens to be named catalog:write is not the merchant role.
    RecordingProductRepository repository = repository();
    CatalogApplicationService service = service(repository);

    assertThatThrownBy(() -> service.createProduct(principal("alice", "catalog:write"), createCommand()))
        .isInstanceOf(AuthorizationDeniedException.class)
        .hasMessageContaining("missing required role catalog:write");

    assertThat(repository.saveCount()).isZero();
  }

  @Test
  void update_product_without_catalog_write_scope_is_denied_at_scope_gate() {
    RecordingProductRepository repository = repository();
    CatalogApplicationService service = service(repository);

    assertThatThrownBy(() -> service.updateProduct(
            principal("merchant"),
            new ProductId(MUG_ID),
            updateCommand()))
        .isInstanceOf(AuthorizationDeniedException.class)
        .hasMessageContaining("missing required role catalog:write");

    assertThat(repository.saveCount()).isZero();
  }

  @Test
  void update_unknown_product_without_catalog_write_scope_is_still_denied_at_scope_gate() {
    RecordingProductRepository repository = repository();
    CatalogApplicationService service = service(repository);

    assertThatThrownBy(() -> service.updateProduct(
            principal("alice"),
            new ProductId("does-not-exist"),
            updateCommand()))
        .isInstanceOf(AuthorizationDeniedException.class)
        .hasMessageContaining("missing required role catalog:write");

    assertThat(repository.saveCount()).isZero();
  }

  @Test
  void update_product_with_catalog_write_scope_saves_and_returns_scope_trace() {
    RecordingProductRepository repository = repository();
    CatalogApplicationService service = service(repository);

    CatalogResult result = service.updateProduct(
        merchant(), new ProductId(MUG_ID), updateCommand());

    assertThat(result.product().name().value()).isEqualTo("Updated Mug");
    assertThat(result.trace().gate()).isEqualTo("scope");
    assertThat(result.trace().allowed()).isTrue();
    assertThat(repository.saveCount()).isEqualTo(1);
  }

  private static CatalogApplicationService service(ProductRepository repository) {
    return new CatalogApplicationService(
        repository,
        new ScopeAuthorizer(),
        new CursorPaginator(20, 100));
  }

  private static RecordingProductRepository repository() {
    return new RecordingProductRepository(List.of(
        new Product(
            new ProductId(MUG_ID),
            new Sku("MUG-001"),
            new ProductName("Starter Mug"),
            Money.usd("12.50"),
            InventoryStatus.IN_STOCK,
            new StoreId("main")),
        new Product(
            new ProductId(BAG_ID),
            new Sku("BAG-002"),
            new ProductName("Travel Bag"),
            Money.usd("48.00"),
            InventoryStatus.LOW_STOCK,
            new StoreId("main"))));
  }

  private static RecordingProductRepository repositoryOf(List<Product> products) {
    return new RecordingProductRepository(products);
  }

  private static List<Product> seed(int count) {
    List<Product> products = new ArrayList<>();
    for (int i = 0; i < count; i++) {
      products.add(new Product(
          new ProductId("id-" + i),
          new Sku("SKU-" + i),
          new ProductName("Product " + i),
          Money.usd("1.00"),
          InventoryStatus.IN_STOCK,
          new StoreId("main")));
    }
    return products;
  }

  private static CreateProductCommand createCommand() {
    return new CreateProductCommand(
        new ProductId("new-sku"),
        new Sku("SKU-NEW"),
        new ProductName("New Product"),
        Money.usd("19.99"),
        InventoryStatus.IN_STOCK,
        new StoreId("main"));
  }

  private static UpdateProductCommand updateCommand() {
    return new UpdateProductCommand(
        new ProductName("Updated Mug"),
        Money.usd("13.00"),
        InventoryStatus.IN_STOCK);
  }

  // The merchant capability is an IdP-conferred ROLE (from /merchants group membership).
  private static CommercePrincipal merchant() {
    return new CommercePrincipal("merchant", Set.of(), Set.of("catalog:write"), "fingerprint-merchant");
  }

  private static CommercePrincipal principal(String subject, String... scopes) {
    return new CommercePrincipal(subject, Set.of(scopes), "fingerprint-" + subject);
  }

  private static final class RecordingProductRepository implements ProductRepository {

    private final Map<ProductId, Product> products = new LinkedHashMap<>();
    private int saveCount;
    private int lastLimit;
    private @Nullable String lastAfterId;

    private RecordingProductRepository(List<Product> initialProducts) {
      initialProducts.forEach(product -> products.put(product.id(), product));
    }

    @Override
    public List<Product> findAll() {
      return List.copyOf(products.values());
    }

    @Override
    public List<Product> findPage(@Nullable String afterId, int limit) {
      this.lastAfterId = afterId;
      this.lastLimit = limit;
      return products.values().stream()
          .sorted(Comparator.comparing(product -> product.id().value()))
          .filter(product -> afterId == null || product.id().value().compareTo(afterId) > 0)
          .limit(limit)
          .toList();
    }

    @Override
    public Optional<Product> findById(ProductId productId) {
      return Optional.ofNullable(products.get(productId));
    }

    @Override
    public Product save(Product product) {
      saveCount++;
      products.put(product.id(), product);
      return product;
    }

    int saveCount() {
      return saveCount;
    }

    int lastLimit() {
      return lastLimit;
    }

    @Nullable String lastAfterId() {
      return lastAfterId;
    }
  }
}
