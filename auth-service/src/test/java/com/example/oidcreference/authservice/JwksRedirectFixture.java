package com.example.oidcreference.authservice;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Two local HTTP servers for the JWKS redirect tests. The IdP serves the real public key at
 * {@code /jwks}; its {@code /moved} path answers 302 to an attacker server that serves a different
 * key under the same kid. A validator that follows the redirect would trust the attacker's key and
 * accept tokens the attacker signed.
 */
final class JwksRedirectFixture implements AutoCloseable {

  final AtomicInteger attackerHits = new AtomicInteger();
  private final HttpServer idp;
  private final HttpServer attacker;

  JwksRedirectFixture(RSAKey idpKey, RSAKey attackerKey) throws IOException {
    attacker = server();
    attacker.createContext("/jwks", ex -> {
      attackerHits.incrementAndGet();
      respondJson(ex, new JWKSet(attackerKey.toPublicJWK()).toString());
    });
    idp = server();
    idp.createContext("/jwks", ex -> respondJson(ex, new JWKSet(idpKey.toPublicJWK()).toString()));
    idp.createContext("/moved", ex -> {
      ex.getResponseHeaders().add("Location", base(attacker) + "/jwks");
      ex.sendResponseHeaders(302, -1);
      ex.close();
    });
    attacker.start();
    idp.start();
  }

  /** The JWKS URI that serves the IdP's real key. */
  URI jwksUri() {
    return URI.create(base(idp) + "/jwks");
  }

  /** A JWKS URI on the IdP host that redirects to the attacker's key set. */
  URI redirectingJwksUri() {
    return URI.create(base(idp) + "/moved");
  }

  @Override
  public void close() {
    idp.stop(0);
    attacker.stop(0);
  }

  private static HttpServer server() throws IOException {
    return HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
  }

  private static String base(HttpServer server) {
    return "http://127.0.0.1:" + server.getAddress().getPort();
  }

  private static void respondJson(com.sun.net.httpserver.HttpExchange ex, String json)
      throws IOException {
    byte[] body = json.getBytes(StandardCharsets.UTF_8);
    ex.getResponseHeaders().add("Content-Type", "application/json");
    ex.sendResponseHeaders(200, body.length);
    ex.getResponseBody().write(body);
    ex.close();
  }
}
