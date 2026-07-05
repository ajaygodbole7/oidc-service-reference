#!/usr/bin/env bash
set -euo pipefail

# Database-per-service isolation for the local Postgres container.
# The bootstrap POSTGRES_USER owns initialization only. Each domain service gets
# its own login and owns only its own database, so the local reference does not
# teach cross-service database access through a shared superuser.
#
# Docker's postgres entrypoint runs this once on first volume init. Keep the
# defaults in sync with compose.yaml and .env.example.

catalog_user="${CATALOG_DATASOURCE_USERNAME:-catalog_app}"
catalog_password="${CATALOG_DATASOURCE_PASSWORD:-LOCAL_DEV_CATALOG_DB_PASSWORD__CHANGE_BEFORE_DEPLOY}"
cart_user="${CART_DATASOURCE_USERNAME:-cart_app}"
cart_password="${CART_DATASOURCE_PASSWORD:-LOCAL_DEV_CART_DB_PASSWORD__CHANGE_BEFORE_DEPLOY}"
order_user="${ORDER_DATASOURCE_USERNAME:-order_app}"
order_password="${ORDER_DATASOURCE_PASSWORD:-LOCAL_DEV_ORDER_DB_PASSWORD__CHANGE_BEFORE_DEPLOY}"
payment_user="${PAYMENT_DATASOURCE_USERNAME:-payment_app}"
payment_password="${PAYMENT_DATASOURCE_PASSWORD:-LOCAL_DEV_PAYMENT_DB_PASSWORD__CHANGE_BEFORE_DEPLOY}"

psql -v ON_ERROR_STOP=1 \
  --username "$POSTGRES_USER" \
  --dbname "$POSTGRES_DB" \
  -v catalog_user="$catalog_user" \
  -v catalog_password="$catalog_password" \
  -v cart_user="$cart_user" \
  -v cart_password="$cart_password" \
  -v order_user="$order_user" \
  -v order_password="$order_password" \
  -v payment_user="$payment_user" \
  -v payment_password="$payment_password" <<'EOSQL'
CREATE ROLE :"catalog_user" LOGIN PASSWORD :'catalog_password';
CREATE ROLE :"cart_user" LOGIN PASSWORD :'cart_password';
CREATE ROLE :"order_user" LOGIN PASSWORD :'order_password';
CREATE ROLE :"payment_user" LOGIN PASSWORD :'payment_password';

CREATE DATABASE catalog_db OWNER :"catalog_user";
CREATE DATABASE cart_db OWNER :"cart_user";
CREATE DATABASE order_db OWNER :"order_user";
CREATE DATABASE payment_db OWNER :"payment_user";

\connect catalog_db
GRANT ALL ON SCHEMA public TO :"catalog_user";

\connect cart_db
GRANT ALL ON SCHEMA public TO :"cart_user";

\connect order_db
GRANT ALL ON SCHEMA public TO :"order_user";

\connect payment_db
GRANT ALL ON SCHEMA public TO :"payment_user";
EOSQL
