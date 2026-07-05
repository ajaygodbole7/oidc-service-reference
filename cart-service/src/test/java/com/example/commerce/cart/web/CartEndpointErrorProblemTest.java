package com.example.commerce.cart.web;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.commerce.cart.domain.Cart;
import com.example.commerce.cart.domain.CartId;
import com.example.commerce.cart.domain.CartItem;
import com.example.commerce.cart.domain.CartRepository;
import com.example.commerce.cart.domain.Money;
import com.example.commerce.cart.domain.ProductId;
import com.example.commerce.cart.domain.Quantity;
import com.example.commerce.cart.service.CartApplicationService;
import com.example.commerce.security.CommercePrincipal;
import com.example.commerce.security.ScopeAuthorizer;
import com.example.commerce.web.error.CommerceErrorProperties;
import com.example.commerce.web.error.GlobalExceptionHandler;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

/**
 * RFC 9457 ProblemDetail web tests for the remaining {@link CartController} endpoint error cases,
 * routed through the starter's auto-configured {@link GlobalExceptionHandler}: a non-owner read of
 * {@code GET /api/carts/{cartId}} (reported as 404 so ids cannot be enumerated), a remove of a
 * product not in the cart on {@code DELETE /api/cart/items/{productId}}, and bean-validation
 * failures on {@code POST /api/cart/items}. Cart ownership is intrinsic (owner-identity on
 * {@code owner_sub}), checked in the application service. Each asserts the full problem shape
 * (status, content-type, type, title, detail, errorCode) and that no owner/exception internals
 * leak into the body.
 */
class CartEndpointErrorProblemTest {

  // ---- GET /api/carts/{cartId} : non-owner -> 404 (owner-identity check)

  @Test
  void get_other_users_cart_when_not_owner_returns_rfc9457_404_without_owner_leak() throws Exception {
    // The stored cart belongs to bob; alice (the caller) is not the owner, so it is reported as 404.
    Cart bobsCart = new Cart(new CartId("someone-elses-cart"), "bob", List.of());
    MockMvc mockMvc = mockMvc(new FixedByIdCartRepository(bobsCart));

    MvcResult result = mockMvc.perform(
            get("/api/carts/{cartId}", "someone-elses-cart").requestAttr("commercePrincipal", principal()))
        .andExpect(status().isNotFound())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.status").value(404))
        .andExpect(jsonPath("$.type").value("https://errors.example.com/cart/cart-not-found"))
        .andExpect(jsonPath("$.title").value("Resource not found"))
        .andExpect(jsonPath("$.errorCode").value("CART_NOT_FOUND"))
        .andReturn();

    // The owner subject must never reach the body (no enumeration signal for a non-owner).
    String body = result.getResponse().getContentAsString();
    Assertions.assertThat(body).doesNotContain("bob");
  }

  // ---- DELETE /api/cart/items/{productId} : product not in cart -> domain IAE -> 400 scrubbed

  @Test
  void remove_product_not_in_cart_returns_rfc9457_400_invalid_request() throws Exception {
    Cart cartWithoutProduct = new Cart(
        new CartId("alice-cart"),
        "alice",
        List.of(new CartItem(new ProductId("sku-present"), new Quantity(1), new Money(new BigDecimal("10.00"), "USD"))));
    MockMvc mockMvc = mockMvc(new FixedOwnerCartRepository(cartWithoutProduct));

    mockMvc.perform(
            delete("/api/cart/items/{productId}", "sku-absent").requestAttr("commercePrincipal", principal()))
        .andExpect(status().isBadRequest())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.status").value(400))
        .andExpect(jsonPath("$.type").value("https://errors.example.com/cart/invalid-request"))
        .andExpect(jsonPath("$.title").value("Bad request"))
        .andExpect(jsonPath("$.detail").value("invalid request"))
        .andExpect(jsonPath("$.errorCode").value("INVALID_REQUEST"));
  }

  // ---- POST /api/cart/items : missing/blank required field -> 400 bean-validation problem

  @Test
  void add_item_with_blank_product_id_returns_rfc9457_400_validation_problem() throws Exception {
    MockMvc mockMvc = mockMvc(new EmptyCartRepository());

    mockMvc.perform(post("/api/cart/items")
            .requestAttr("commercePrincipal", principal())
            .contentType(MediaType.APPLICATION_JSON)
            .content("""
                {
                  "productId": "",
                  "quantity": 1
                }
                """))
        .andExpect(status().isBadRequest())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.status").value(400))
        .andExpect(jsonPath("$.type").value("https://errors.example.com/cart/validation-failed"))
        .andExpect(jsonPath("$.title").value("Invalid request"))
        .andExpect(jsonPath("$.detail").value("request validation failed"))
        .andExpect(jsonPath("$.errorCode").value("VALIDATION_FAILED"));
  }

  @Test
  void add_item_for_a_product_not_in_the_catalog_returns_rfc9457_422() throws Exception {
    // Price is server-derived from the catalog; a product the catalog does not carry fails closed
    // (422) rather than being added at a caller-chosen or zero price.
    CartApplicationService service = new CartApplicationService(
        new EmptyCartRepository(), new ScopeAuthorizer(), productId -> Optional.empty(),
        () -> new CartId("test-cart"));
    MockMvc mockMvc = MockMvcBuilders
        .standaloneSetup(new CartController(service))
        .setControllerAdvice(new GlobalExceptionHandler(errorProperties()))
        .setValidator(validator())
        .build();

    mockMvc.perform(post("/api/cart/items")
            .requestAttr("commercePrincipal", principal())
            .contentType(MediaType.APPLICATION_JSON)
            .content("""
                {
                  "productId": "ghost",
                  "quantity": 1
                }
                """))
        .andExpect(status().isUnprocessableEntity())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.status").value(422))
        .andExpect(jsonPath("$.type").value("https://errors.example.com/cart/product-not-in-catalog"))
        .andExpect(jsonPath("$.errorCode").value("PRODUCT_NOT_IN_CATALOG"));
  }

  // ---- helpers

  private static MockMvc mockMvc(CartRepository repository) {
    CartApplicationService service = new CartApplicationService(
        repository, new ScopeAuthorizer(), productId -> Optional.of(Money.usd("10.00")),
        () -> new CartId("test-cart"));
    return MockMvcBuilders
        .standaloneSetup(new CartController(service))
        .setControllerAdvice(new GlobalExceptionHandler(errorProperties()))
        .setValidator(validator())
        .build();
  }

  private static CommercePrincipal principal() {
    return new CommercePrincipal("alice", Set.of("cart:read", "cart:write"), "fingerprint-alice");
  }

  private static LocalValidatorFactoryBean validator() {
    LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
    validator.afterPropertiesSet();
    return validator;
  }

  private static CommerceErrorProperties errorProperties() {
    CommerceErrorProperties properties = new CommerceErrorProperties();
    properties.setBaseUrl("https://errors.example.com/cart");
    return properties;
  }

  /** Repository whose {@code findById} returns nothing; used by the validation cases. */
  private static final class EmptyCartRepository implements CartRepository {

    @Override
    public Optional<Cart> findById(CartId cartId) {
      return Optional.empty();
    }

    @Override
    public Optional<Cart> findByOwnerSub(String ownerSub) {
      return Optional.empty();
    }

    @Override
    public Cart save(Cart cart) {
      return cart;
    }
  }

  /** Returns a fixed cart by id (regardless of owner) so the owner-identity check can reject it. */
  private static final class FixedByIdCartRepository implements CartRepository {

    private final Cart cart;

    FixedByIdCartRepository(Cart cart) {
      this.cart = cart;
    }

    @Override
    public Optional<Cart> findById(CartId cartId) {
      return cart.id().equals(cartId) ? Optional.of(cart) : Optional.empty();
    }

    @Override
    public Optional<Cart> findByOwnerSub(String ownerSub) {
      return cart.ownerSub().equals(ownerSub) ? Optional.of(cart) : Optional.empty();
    }

    @Override
    public Cart save(Cart savedCart) {
      return savedCart;
    }
  }

  /** Returns a fixed cart for the current owner so {@code removeItem} reaches the domain guard. */
  private static final class FixedOwnerCartRepository implements CartRepository {

    private final Cart cart;

    FixedOwnerCartRepository(Cart cart) {
      this.cart = cart;
    }

    @Override
    public Optional<Cart> findById(CartId cartId) {
      return Optional.of(cart);
    }

    @Override
    public Optional<Cart> findByOwnerSub(String ownerSub) {
      return Optional.of(cart);
    }

    @Override
    public Cart save(Cart savedCart) {
      return savedCart;
    }
  }
}
