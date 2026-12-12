# Disk space exhaustion on a node or volume

services: inventory-service, batch jobs, any pod with a persistent volume

## Symptoms

Writes fail with `java.io.IOException: No space left on device`. Health checks report `Free disk space below threshold`. Batch exports, log files or temporary files stop being written; databases may switch to read-only.

## Likely causes

A batch or export job writing more data than usual and never cleaning up. Log rotation disabled or broken. Old heap dumps or temporary files left on the volume. A volume sized for last year's data.

## Diagnose

Run `df -h` and `du -sh` on the volume to find what grew. Check when usage started rising and match it to job schedules. Look for heap dumps (`*.hprof`) and rotated logs that were never compressed or deleted.

## Mitigate

Delete or move files you are certain are safe to remove (old exports, heap dumps, rotated logs). Pause the job that is writing. Expand the persistent volume if the storage class allows online resizing.

## Escalate

Page the platform team if the node's root disk is full or the volume cannot be resized. Never delete database files to free space.
