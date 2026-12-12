# DNS resolution failures

services: any service

## Symptoms

Calls fail with `java.net.UnknownHostException` or `Temporary failure in name resolution` for hostnames that worked minutes ago. Failures are intermittent and affect many services that call the same names.

## Likely causes

The cluster DNS (CoreDNS) is overloaded or crashing. A deleted or renamed service or DNS record. The JVM caching a stale or negative lookup: `networkaddress.cache.ttl` and `networkaddress.cache.negative.ttl` control this.

## Diagnose

Resolve the name from inside an affected pod with `nslookup` or `dig`. Check CoreDNS pod health, restarts and request rate. Check whether the name still exists.

## Mitigate

Scale CoreDNS or restart unhealthy DNS pods. Restore the deleted record. Lower the JVM's negative cache TTL if stale failures persist after DNS recovers.

## Escalate

Page the platform team for cluster DNS problems.
