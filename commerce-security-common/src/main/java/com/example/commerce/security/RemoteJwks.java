package com.example.commerce.security;

import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.jwk.source.JWKSourceBuilder;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jose.util.DefaultResourceRetriever;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;

/**
 * The JWKS source both validators use: cached, refresh-ahead, outage-tolerant, rate-limited, and
 * never following redirects.
 *
 * <p>The JWKS decides which keys sign valid tokens. Nimbus's default retriever follows HTTP
 * redirects, so a 302 at the JWKS URI (an open redirect or a misconfigured proxy on the IdP host)
 * would let the redirect target choose the signing keys, and every token it signs would pass. The
 * JWKS URI is pinned configuration; a redirect from it is a fault, and the fetch fails closed.
 * Timeouts and the size limit stay at the Nimbus defaults.
 */
final class RemoteJwks {

  private RemoteJwks() {
  }

  static JWKSource<SecurityContext> source(URI jwksUri) throws IOException {
    // Cache TTL (10 min) > refresh-ahead trigger (5 min) + refresh timeout (15 s); Nimbus enforces
    // this so the refresh-ahead thread always refreshes before expiry.
    return JWKSourceBuilder.<SecurityContext>create(jwksUri.toURL(), new NoRedirectRetriever())
        .retrying(true)
        .rateLimited(60_000L)
        .cache(600_000L, 15_000L)
        .refreshAheadCache(300_000L, true)
        .outageTolerant(900_000L)
        .build();
  }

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
