# Authentication token validation failures

services: auth-service, api-gateway, any resource server

## Symptoms

A sudden rise in HTTP 401 responses. Logs show `JwtValidationException: An error occurred while attempting to decode the Jwt: Signed JWT rejected: Another algorithm expected, or no matching key(s) found`. Users are logged out or cannot call APIs.

## Likely causes

The identity provider rotated its signing keys and services cached the old key set (JWKS). A change in token audience or issuer configuration. Clock skew making tokens look not yet valid.

## Diagnose

Compare the `kid` in a failing token's header with the keys in the provider's JWKS endpoint. Check when the provider last rotated keys. Check issuer and audience settings in the latest deploy.

## Mitigate

Force services to refresh the JWKS cache, or restart them. Revert an issuer or audience change. Keep the previous key published during rotation.

## Escalate

Identity or security team that owns the provider.
