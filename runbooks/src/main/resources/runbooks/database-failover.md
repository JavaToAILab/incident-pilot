# Database failover in progress

services: any service using the primary database

## Symptoms

A burst of `Connection reset`, `terminating connection due to administrator command` or `cannot execute INSERT in a read-only transaction` errors across many services at once. Errors stop after a minute or two.

## Likely causes

The managed database failed over to a standby, planned or unplanned. Clients still connected to the old primary, now read-only or gone.

## Diagnose

Check the database provider's event log for a failover. Confirm the DNS name of the primary now points to the new instance. Check whether pools validate connections on borrow.

## Mitigate

Usually none needed once pools replace their connections. If errors persist, restart services whose pools kept stale connections, and set a max connection lifetime shorter than the provider's failover window.

## Escalate

Database on-call if failover did not complete or replication is broken.
