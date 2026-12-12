# Upstream timeouts and an open circuit breaker

services: checkout-service, order-service, api-gateway

## Symptoms

A service returns 502 or 503 while its own CPU and memory look normal. Logs show calls to another service timing out, for example `PaymentClient - POST http://payment-service/v2/payments timed out after 2000 ms`, followed by `CircuitBreaker 'payment-service' changed state from CLOSED to OPEN`. Requests then fail fast without calling the dependency.

## Likely causes

The dependency is slow or failing; this service is the messenger, not the cause. Retries multiplying load on an already struggling dependency. A timeout set lower than the dependency's normal latency after a change.

## Diagnose

Find which dependency the timeouts point to and open that service's dashboard first. Check whether the dependency's latency rose before this service's errors. Count retries per request; three attempts per call can triple the dependency's load.

## Mitigate

Fix the dependency; the breaker is protecting it. Reduce retries or add jitter if retries are amplifying load. Serve a degraded response (for example, accept the order and charge later) if the business allows it.

## Escalate

Page the dependency's owning team with the timeout logs and the time the breaker opened.
