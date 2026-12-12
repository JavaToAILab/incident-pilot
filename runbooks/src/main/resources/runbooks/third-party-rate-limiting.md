# Third-party API rate limiting

services: payment-service, notification-service

## Symptoms

Calls to an external provider fail with HTTP 429 Too Many Requests, often with a `Retry-After` header. Payment authorizations or notifications are delayed or rejected while internal systems look healthy.

## Likely causes

Traffic above the contracted rate limit, often during a sale or batch job. Retries without backoff turning one failure into many requests. A shared API key used by more services than planned.

## Diagnose

Count requests per second to the provider and compare with the contracted limit. Check whether retries honour `Retry-After`. Identify which client or job is sending the most requests.

## Mitigate

Throttle or queue calls on the client side and honour `Retry-After`. Pause non-urgent batch jobs that share the key. Contact the provider for a temporary limit increase.

## Escalate

Vendor management or the provider's support line for limit increases; the owning team for client throttling.
