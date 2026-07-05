package com.example.commerce.cart;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.commerce.cart.service.CartApplicationService;
import org.junit.jupiter.api.Test;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/**
 * Guards the full Spring context: direct-constructor unit tests never exercise transactional proxy
 * creation, so a final app-service class can pass unit tests while the real service fails to boot.
 */
@Testcontainers
@SpringBootTest
@ActiveProfiles("test")
class CartServiceContextTest {

  @Container
  @ServiceConnection
  static PostgreSQLContainer<?> postgres =
      new PostgreSQLContainer<>(DockerImageName.parse("postgres:18.4"));

  @Autowired
  private CartApplicationService cartApplicationService;

  @Test
  void transactionalApplicationServiceIsProxyable() {
    assertThat(AopUtils.isAopProxy(cartApplicationService)).isTrue();
  }
}
