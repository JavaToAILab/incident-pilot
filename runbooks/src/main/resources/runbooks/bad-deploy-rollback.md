# Errors after a deploy: roll back first

services: any service

## Symptoms

Error rate or latency jumps within minutes of a deployment, on the deployed service or on its callers. The deploy history shows a release just before the change in the graphs.

## Likely causes

A code defect. A configuration change shipped with the release. A schema or contract change that callers were not ready for.

## Diagnose

Line up the deploy time with the start of the errors. Compare error messages before and after the release. Check whether only new pods fail during a rolling deploy.

## Mitigate

Roll back to the previous version first and investigate afterwards. If a database migration shipped with the release, check whether it is backward compatible before rolling back the code.

## Escalate

Notify the team that owns the release and the release manager. Freeze further deploys to the service until the cause is known.
