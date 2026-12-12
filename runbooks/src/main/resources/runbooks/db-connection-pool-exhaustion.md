# Database connection pool exhaustion

services: payment-service, order-service, any service using HikariCP

## Symptoms

Requests slow down and then fail with `SQLTransientConnectionException: HikariPool-1 - Connection is not available, request timed out after 30000ms`. Latency rises across every endpoint that touches the database, not just one. The pool's active connection count sits at its maximum while the database itself looks only moderately busy.

## Likely causes

A traffic spike larger than the pool was sized for. A slow query or lock wait holding connections longer than usual. A downstream call made while a transaction is open, so the connection is held for the whole network round trip. Pool size reduced in a recent config change.

## Diagnose

Check the `hikaricp_connections_active`, `pending` and `timeout_total` metrics for the service. Compare request rate with the last normal hour. In the database, list sessions by state and look for many `idle in transaction` sessions or long lock waits. Check the deploy history for changes to pool size or transaction boundaries.

## Mitigate

If one slow query is holding connections, kill it and add the missing index later. Scale out the service only if the database has spare connection capacity; otherwise more pods make it worse. Temporarily raise `maximumPoolSize` only after checking the database's `max_connections`. Shed non-critical traffic at the gateway.

## Escalate

Page the database on-call if sessions are blocked on locks or the database CPU is above 80 percent. Page the owning team if a recent deploy changed transaction scope.
