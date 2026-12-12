# Long garbage collection pauses

services: any JVM service with latency SLOs

## Symptoms

Latency spikes of hundreds of milliseconds to seconds that hit every endpoint at once and then disappear. Health checks occasionally time out. GC logs show long pauses, for example `Pause Full (G1 Compaction Pause) 3.2s`.

## Likely causes

The heap is nearly full, so the collector runs back to back and falls back to full collections. Very large object allocations (humongous objects in G1). A heap sized much larger than needed with a collector not tuned for low pauses.

## Diagnose

Enable or read GC logs (`-Xlog:gc*`) and match pause times to the latency spikes. Check heap occupancy after each collection; if it keeps rising, this is a leak, not a tuning problem. Look for humongous allocations.

## Mitigate

Add heap or reduce allocation rate. Consider a low-pause collector such as ZGC or Shenandoah for latency-critical services. Fix the leak if occupancy after GC keeps rising.

## Escalate

Owning team. Include GC logs covering at least one spike.
