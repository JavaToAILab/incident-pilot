# Clock skew between hosts

services: any service relying on timestamps or tokens

## Symptoms

Tokens rejected as not yet valid (`nbf`) or expired just after being issued. Events ordered wrongly, or Kafka records with timestamps in the future. Errors on only some hosts.

## Likely causes

Time synchronization (NTP or chrony) stopped on some hosts. A virtual machine resumed after a pause with a stale clock.

## Diagnose

Compare `date` and `chronyc tracking` across hosts. Find which hosts are off and by how much.

## Mitigate

Restore time synchronization and restart the affected services. Allow a small clock tolerance (for example 60 seconds) in token validation.

## Escalate

Platform team for host time synchronization.
