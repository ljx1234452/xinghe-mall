#!/usr/bin/env bash
set -euo pipefail

# The official entrypoint starts a socket-only server for first-volume initialization.
mysql_mall_password=${XINGHE_DB_PASSWORD//\'/\'\'}
MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql --protocol=SOCKET --user=root --binary-mode <<SQL
SET SESSION sql_mode = 'NO_BACKSLASH_ESCAPES';
CREATE USER IF NOT EXISTS 'xinghe_app'@'%' IDENTIFIED BY '${mysql_mall_password}';
GRANT ALL PRIVILEGES ON \`xinghe\_mall\`.* TO 'xinghe_app'@'%';
SQL
