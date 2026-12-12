# Pods in CrashLoopBackOff

services: any Kubernetes workload

## Symptoms

Pods restart repeatedly and Kubernetes shows `CrashLoopBackOff`. The service has fewer ready pods than expected, or none. Readiness or liveness probes fail.

## Likely causes

The application exits at startup: missing configuration, a secret that cannot be read, or a dependency it cannot reach. A liveness probe that fails while the application is still starting, so Kubernetes kills it before it is ready. Out of memory at startup.

## Diagnose

Read the previous container's logs with `kubectl logs --previous`. Check `kubectl describe pod` for the exit code and probe failures. Compare startup time with the probe's initial delay.

## Mitigate

Fix the missing configuration or secret. Use a startup probe or a longer initial delay for slow-starting JVMs. Roll back if a new release introduced the crash.

## Escalate

Owning team; platform team if the failures come from the node or cluster.
