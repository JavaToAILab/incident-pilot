# JVM out of memory and OOMKilled pods

services: any JVM service

## Symptoms

Logs end with `java.lang.OutOfMemoryError: Java heap space` or `GC overhead limit exceeded`. Kubernetes shows the pod restarted with reason `OOMKilled` and exit code 137, sometimes with no Java error at all.

## Likely causes

A heap too small for current load or data size. A memory leak: a cache or collection that only grows. Loading a large result set or file into memory at once. The container memory limit set below heap plus metaspace, thread stacks and direct buffers, so the kernel kills the process before the JVM notices.

## Diagnose

Distinguish the two: `OutOfMemoryError` in logs means the heap filled; `OOMKilled` with no Java error means the container limit was hit outside the heap. Check `-Xmx` against the container limit. Take a heap dump on the next occurrence with `-XX:+HeapDumpOnOutOfMemoryError` and look at the dominator tree.

## Mitigate

Raise the container limit or lower `-Xmx` so that heap leaves room for native memory (roughly 25 percent). Roll back a deploy that introduced a growing cache. Restart pods on a schedule only as a stopgap.

## Escalate

Page the owning team with the heap dump location. Page the platform team if many unrelated pods on one node are OOMKilled.
