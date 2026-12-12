# Feature flag or configuration change gone wrong

services: any service using runtime configuration

## Symptoms

Errors or odd behaviour start at a time that matches no deploy. Only some users or regions are affected. The configuration or feature-flag service shows a recent change.

## Likely causes

A flag turned on for more users than intended. A configuration value with a typo or wrong unit, such as a timeout in seconds instead of milliseconds. Two flags that conflict.

## Diagnose

Check the audit log of the flag and configuration service around the start of the errors. Compare affected and unaffected users' flag assignments.

## Mitigate

Revert the flag or configuration change; this is usually faster and safer than a code rollback. Keep a record of the previous value.

## Escalate

The team that made the change; product owner if a flag rollout needs to be paused.
