package com.example.oidcreference.authservice;

import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.oauth2.sdk.http.HTTPRequest;
import java.net.URI;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class IdpHttpTest {

  // Every IdP call (token exchange, refresh, discovery) goes through IdpHttp,
  // so this pins the redirect policy for all three, not just the one the
  // behavioral test in AuthorizationCodeTokenExchangeClientTest drives.
  @Test
  void idpRequestsDoNotFollowRedirects() {
    var request = new HTTPRequest(HTTPRequest.Method.POST, URI.create("http://idp.example/token"));

    IdpHttp.withTimeouts(request, Duration.ofSeconds(1), Duration.ofSeconds(3));

    assertThat(request.getFollowRedirects()).isFalse();
  }
}
