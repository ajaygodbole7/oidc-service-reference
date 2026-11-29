-- The token subject is now the IdP's immutable user id (OIDC `sub`), not a mutable user attribute.
-- Re-own the local seed cart from the old attribute value 'alice' to alice's pinned Keycloak user id
-- (authorization-server/realm: users[alice].id). A new migration rather than an edit to V1, so
-- databases that already applied V1 keep a valid Flyway checksum. 'bob-cart' stays owned by 'bob':
-- bob is a fixture owner with no IdP account, used only as "some other user's cart".
UPDATE carts
   SET owner_sub = 'a11ce000-0000-4000-8000-000000000001'
 WHERE id = 'alice-cart' AND owner_sub = 'alice';
