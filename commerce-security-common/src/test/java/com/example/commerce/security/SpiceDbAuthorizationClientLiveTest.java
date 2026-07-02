package com.example.commerce.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.authzed.api.v1.ObjectReference;
import com.authzed.api.v1.PermissionsServiceGrpc;
import com.authzed.api.v1.RelationshipUpdate;
import com.authzed.api.v1.SchemaServiceGrpc;
import com.authzed.api.v1.SubjectReference;
import com.authzed.api.v1.WriteRelationshipsRequest;
import com.authzed.api.v1.WriteSchemaRequest;
import com.authzed.grpcutil.BearerToken;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class SpiceDbAuthorizationClientLiveTest {

  private static final String TARGET =
      System.getenv().getOrDefault("SPICEDB_TARGET", "127.0.0.1:50051");
  private static final String PRESHARED_KEY = System.getenv().getOrDefault(
      "SPICEDB_PRESHARED_KEY",
      "LOCAL_DEV_SPICEDB_PRESHARED_KEY__CHANGE_BEFORE_DEPLOY");
  private static final CommercePrincipal MERCHANT =
      new CommercePrincipal("merchant", Set.of("catalog:write"), "fingerprint");
  private static final ResourceRef MAIN_STORE = new ResourceRef("store", "main");
  // A different store id nobody manages, used to prove a missing relationship denies.
  private static final ResourceRef OTHER_STORE = new ResourceRef("store", "other");
  private static final Permission MANAGE = new Permission("manage");

  @Test
  void real_spicedb_matches_fake_for_seeded_relationships() throws Exception {
    assumeTrue(Boolean.parseBoolean(System.getenv("SPICEDB_LIVE_TEST")),
        "set SPICEDB_LIVE_TEST=true to run against local SpiceDB");

    seedSpiceDb();

    // SpiceDB governs only store management: the merchant manages store:main, nobody manages
    // store:other. Cart/order ownership is intrinsic and deliberately not modeled here.
    InMemoryAuthorizationClient fake = new InMemoryAuthorizationClient()
        .grant(new Relationship(MAIN_STORE, "manage", SubjectRef.user("merchant")));

    try (SpiceDbAuthorizationClient real =
        new SpiceDbAuthorizationClient(TARGET, PRESHARED_KEY, true, 2_000)) {
      assertThat(real.check(SubjectRef.user("merchant"), MAIN_STORE, MANAGE).allowed())
          .isEqualTo(fake.check(SubjectRef.user("merchant"), MAIN_STORE, MANAGE).allowed());
      assertThat(real.check(SubjectRef.user("merchant"), OTHER_STORE, MANAGE).allowed())
          .isEqualTo(fake.check(SubjectRef.user("merchant"), OTHER_STORE, MANAGE).allowed());
    }
  }

  @Test
  void unavailable_spicedb_fails_closed_through_resource_authorizer() {
    try (SpiceDbAuthorizationClient unavailable =
        new SpiceDbAuthorizationClient("127.0.0.1:59999", PRESHARED_KEY, true, 200)) {
      ResourceAuthorizer authorizer = new ResourceAuthorizer(unavailable);

      assertThatThrownBy(() -> authorizer.requireAllowed(MERCHANT, MAIN_STORE, MANAGE))
          .isInstanceOf(AuthorizationDeniedException.class)
          .hasMessageContaining("unavailable");
    }
  }

  @Test
  void relationship_write_and_delete_through_port_are_fully_consistent() throws Exception {
    assumeTrue(Boolean.parseBoolean(System.getenv("SPICEDB_LIVE_TEST")),
        "set SPICEDB_LIVE_TEST=true to run against local SpiceDB");

    seedSpiceDb();
    ResourceRef dynamicStore = new ResourceRef("store", "dynamic-contract-store");
    Relationship dynamicManager =
        new Relationship(dynamicStore, "manager", SubjectRef.user("merchant"));

    try (SpiceDbAuthorizationClient real =
        new SpiceDbAuthorizationClient(TARGET, PRESHARED_KEY, true, 2_000)) {
      assertThat(real.check(SubjectRef.user("merchant"), MAIN_STORE, MANAGE).allowed()).isTrue();

      real.deleteRelationship(new Relationship(MAIN_STORE, "manager", SubjectRef.user("merchant")));
      assertThat(real.check(SubjectRef.user("merchant"), MAIN_STORE, MANAGE).allowed()).isFalse();

      real.writeRelationship(new Relationship(MAIN_STORE, "manager", SubjectRef.user("merchant")));
      assertThat(real.check(SubjectRef.user("merchant"), MAIN_STORE, MANAGE).allowed()).isTrue();

      assertThat(real.check(SubjectRef.user("merchant"), dynamicStore, MANAGE).allowed()).isFalse();
      real.writeRelationship(dynamicManager);
      assertThat(real.check(SubjectRef.user("merchant"), dynamicStore, MANAGE).allowed()).isTrue();
      real.deleteRelationship(dynamicManager);
      assertThat(real.check(SubjectRef.user("merchant"), dynamicStore, MANAGE).allowed()).isFalse();
    }
  }

  private static void seedSpiceDb() throws IOException {
    ManagedChannel channel = ManagedChannelBuilder.forTarget(TARGET).usePlaintext().build();
    try {
      BearerToken bearerToken = new BearerToken(PRESHARED_KEY);
      SchemaServiceGrpc.SchemaServiceBlockingStub schema = SchemaServiceGrpc
          .newBlockingStub(channel)
          .withCallCredentials(bearerToken)
          .withDeadlineAfter(2, TimeUnit.SECONDS);
      PermissionsServiceGrpc.PermissionsServiceBlockingStub permissions = PermissionsServiceGrpc
          .newBlockingStub(channel)
          .withCallCredentials(bearerToken)
          .withDeadlineAfter(2, TimeUnit.SECONDS);

      schema.writeSchema(WriteSchemaRequest.newBuilder().setSchema(readSchema()).build());
      permissions.writeRelationships(WriteRelationshipsRequest.newBuilder()
          .addAllUpdates(seedRelationships())
          .build());
    } finally {
      channel.shutdownNow();
    }
  }

  private static String readSchema() throws IOException {
    Path path = Path.of("authorization-service/schema.zed");
    if (!Files.exists(path)) {
      path = Path.of("../authorization-service/schema.zed");
    }
    return Files.readString(path);
  }

  private static List<RelationshipUpdate> seedRelationships() {
    // SpiceDB governs only store management. Cart and order ownership is intrinsic (server-set
    // owner_sub, checked as data in the application services), so no cart/order relationships are
    // seeded here — the single seed relationship is store:main#manager@user:merchant.
    return List.of(
        touch(MAIN_STORE, "manager", SubjectRef.user("merchant")));
  }

  private static RelationshipUpdate touch(
      ResourceRef resource, String relation, SubjectRef subject) {
    return RelationshipUpdate.newBuilder()
        .setOperation(RelationshipUpdate.Operation.OPERATION_TOUCH)
        .setRelationship(com.authzed.api.v1.Relationship.newBuilder()
            .setResource(ObjectReference.newBuilder()
                .setObjectType(resource.type())
                .setObjectId(resource.id()))
            .setRelation(relation)
            .setSubject(SubjectReference.newBuilder()
                .setObject(ObjectReference.newBuilder()
                    .setObjectType(subject.type())
                    .setObjectId(subject.id()))))
        .build();
  }
}
