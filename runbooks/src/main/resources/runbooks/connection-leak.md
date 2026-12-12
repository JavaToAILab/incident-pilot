# Database connection leak

services: any JVM service using a connection pool

## Symptoms

The connection pool's active count climbs slowly over hours and never comes back down, even at night when traffic is low. Eventually requests time out waiting for a connection. HikariCP logs `Connection leak detection triggered for connection ... on thread ..., stack trace follows` if leak detection is enabled.

## Likely causes

Code that opens a connection, statement or result set outside try-with-resources and misses the close on an error path. A transaction started manually and never committed or rolled back. A library upgrade that changed who owns closing the connection.

## Diagnose

Enable `leakDetectionThreshold` (for example 60 seconds) on one pod and read the stack trace it logs: it points at the code that borrowed the connection. Plot active connections against traffic; a leak grows with requests served, not with concurrency.

## Mitigate

Restart the affected pods one at a time to return the leaked connections; this buys hours, not a fix. Roll back the deploy that introduced the leak if one lines up with the start of the climb.

## Escalate

Hand the leak-detection stack trace to the owning team. Escalate to the database on-call only if the leak is exhausting the database's own connection limit.
