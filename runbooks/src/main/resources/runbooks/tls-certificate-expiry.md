# TLS certificate expired or not trusted

services: api-gateway, any service calling HTTPS endpoints

## Symptoms

Calls fail with `javax.net.ssl.SSLHandshakeException: PKIX path building failed` or `certificate has expired`. Browsers show a security warning. Failures begin at an exact time and affect every caller of one endpoint.

## Likely causes

A certificate that was not renewed. A renewed certificate deployed without its intermediate chain. A client truststore that does not include a new certificate authority.

## Diagnose

Run `openssl s_client -connect host:443 -showcerts` and read the `notAfter` dates of every certificate in the chain. Check whether failures started at the expiry timestamp. Compare the chain served by each load balancer node.

## Mitigate

Deploy the renewed certificate with its full chain. If a client truststore is the problem, add the authority to the truststore and restart the clients. Never disable certificate validation as a fix.

## Escalate

Page the platform or security team that owns certificate issuance.
