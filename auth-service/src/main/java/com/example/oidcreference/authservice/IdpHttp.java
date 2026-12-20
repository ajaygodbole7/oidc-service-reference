package com.example.oidcreference.authservice;

import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.jwk.source.JWKSourceBuilder;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jose.util.DefaultResourceRetriever;
import com.nimbusds.oauth2.sdk.http.HTTPRequest;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.time.Duration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestOperations;
import org.springframework.web.client.RestTemplate;

/**
 * Every outbound HTTP call auth-service makes to the IdP goes through here: token exchange, token
 * refresh and discovery (Nimbus {@link HTTPRequest}), the JWKS behind ID-token and logout-token
 * validation (Nimbus {@link JWKSourceBuilder}), and the JWKS behind the internal resolve decoder
 * (Spring {@code NimbusJwtDecoder}).
 *
 * <p>Timeouts: Nimbus {@link HTTPRequest} defaults both to 0 — infinite, per
 * {@code HttpURLConnection} semantics — so a hung IdP would otherwise pin a servlet thread forever;
 * on the refresh path that thread also holds the per-sid refresh lock, turning one stalled Keycloak
 * into auth-service thread-pool exhaustion. The values are configuration knobs (see
 * {@link AuthProperties#idpConnectTimeout()} / {@link AuthProperties#idpReadTimeout()}), not
 * constants. The JWKS retriever keeps Nimbus's own finite defaults.
 *
 * <p>Redirects are never followed. A 302 from the token endpoint would send auth-service to
 * whatever host the Location names and parse that host's reply as the token response; a 302 from
 * the JWKS URI would let that host choose the signing keys, so every token it signs would pass.
 * These endpoints come from pinned configuration; a redirect from them is a fault, not something to
 * obey. Same policy as order-service's {@code OrderHttp} and commerce-security-common's
 * {@code RemoteJwks}.
 */
final class IdpHttp {
  private IdpHttp() {
  }

  static HTTPRequest withTimeouts(HTTPRequest request, Duration connect, Duration read) {
    request.setConnectTimeout((int) connect.toMillis());
    request.setReadTimeout((int) read.toMillis());
    request.setFollowRedirects(false);
    return request;
  }

  /**
   * The IdP's JWKS: cached, refresh-ahead, outage-tolerant, rate-limited. Cache TTL (10 min) >
   * refresh-ahead trigger (5 min) + refresh timeout (15 s); Nimbus enforces this so the
   * refresh-ahead thread always refreshes before expiry.
   */
  static JWKSource<SecurityContext> jwksSource(URI jwksUri) throws IOException {
    return JWKSourceBuilder.<SecurityContext>create(jwksUri.toURL(), new NoRedirectRetriever())
        .retrying(true)
        .rateLimited(60_000L)
        .cache(600_000L, 15_000L)
        .refreshAheadCache(300_000L, true)
        .outageTolerant(900_000L)
        .build();
  }

  /** HTTP client for Spring's {@code NimbusJwtDecoder} (discovery and JWKS). */
  static RestOperations restOperations() {
    return new RestTemplate(new SimpleClientHttpRequestFactory() {
      @Override
      protected void prepareConnection(HttpURLConnection connection, String httpMethod)
          throws IOException {
        // Spring turns redirect following on for GET; turn it back off.
        super.prepareConnection(connection, httpMethod);
        connection.setInstanceFollowRedirects(false);
      }
    });
  }

  /** Nimbus's default JWKS retriever (same timeouts and size limit), minus redirect following. */
  static final class NoRedirectRetriever extends DefaultResourceRetriever {
    NoRedirectRetriever() {
      super(JWKSourceBuilder.DEFAULT_HTTP_CONNECT_TIMEOUT,
          JWKSourceBuilder.DEFAULT_HTTP_READ_TIMEOUT,
          JWKSourceBuilder.DEFAULT_HTTP_SIZE_LIMIT);
    }

    @Override
    protected HttpURLConnection openHTTPConnection(URL url) throws IOException {
      HttpURLConnection connection = super.openHTTPConnection(url);
      connection.setInstanceFollowRedirects(false);
      return connection;
    }
  }
}
