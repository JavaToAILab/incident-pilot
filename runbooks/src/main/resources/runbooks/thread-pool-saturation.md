# Thread pool saturation

services: any servlet or executor-based service

## Symptoms

Requests queue and time out while CPU is low. Logs show `RejectedExecutionException` from an executor, or Tomcat reports all request threads busy. Thread dumps show most threads waiting on the same lock, socket read or downstream call.

## Likely causes

A slow dependency holding request threads. A blocking call inside a small shared pool. A deadlock or lock contention.

## Diagnose

Take two or three thread dumps a few seconds apart with `jstack` or `jcmd Thread.print` and group threads by stack. Many threads in the same frame point to the bottleneck.

## Mitigate

Add timeouts to the slow call. Move the blocking work to its own bounded pool so it cannot starve request threads. Restart only if threads are deadlocked.

## Escalate

Owning team with the thread dumps attached.
