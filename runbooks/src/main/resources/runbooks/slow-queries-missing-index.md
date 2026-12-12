# Slow queries and a missing index

services: ledger-db, order-service, any service with a relational database

## Symptoms

Database CPU is high and one endpoint is slow. The slow query log shows the same query taking seconds. `EXPLAIN` shows a sequential scan on a large table.

## Likely causes

A new query or a changed filter without a supporting index. Table growth past the point where a scan was cheap. Statistics out of date, so the planner chooses a bad plan.

## Diagnose

Find the top queries by total time in `pg_stat_statements`. Run `EXPLAIN (ANALYZE, BUFFERS)` on the worst one. Check when the query first appeared.

## Mitigate

Create the index concurrently (`CREATE INDEX CONCURRENTLY`) so writes are not blocked. Run `ANALYZE` on the table. Roll back the release that introduced the query if creating the index will take too long.

## Escalate

Database on-call for index creation on very large tables.
