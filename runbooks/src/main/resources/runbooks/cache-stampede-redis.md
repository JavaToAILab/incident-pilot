# Cache stampede and Redis timeouts

services: search-service, inventory-service, any service using Redis

## Symptoms

Redis commands time out: `RedisCommandTimeoutException: Command timed out after 1 second`. Database load jumps at the same moment a popular cache key expires. Latency spikes repeat at regular intervals.

## Likely causes

Many requests missing the cache at once after a popular key expires, all rebuilding it from the database (thundering herd). A single hot key on one Redis shard. Large values or `KEYS` commands blocking Redis.

## Diagnose

Check Redis slow log and command latency. Look for one key with far more traffic than others. Match database load spikes to cache expiry times.

## Mitigate

Add jitter to expiry times and use a single-flight or lock so only one request rebuilds a key. Spread hot keys or add a local in-process cache in front of Redis. Remove blocking commands.

## Escalate

Platform team if Redis memory or CPU is saturated; owning team for cache logic.
