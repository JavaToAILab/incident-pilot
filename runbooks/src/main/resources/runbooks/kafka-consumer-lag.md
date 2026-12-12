# Kafka consumer lag growing

services: any service consuming from Kafka

## Symptoms

Consumer group lag rises steadily on one or more partitions. Events are processed minutes late. Logs may show frequent rebalances: `Attempt to heartbeat failed since group is rebalancing` or `consumer poll timeout has expired`.

## Likely causes

Processing per record got slower, often because of a slow downstream call made inside the listener. A consumer that exceeds `max.poll.interval.ms` and is kicked out of the group, causing rebalance storms. Fewer consumer instances than partitions after a scale-down. A traffic spike on the producer side.

## Diagnose

Check lag per partition: lag on one partition points to a hot key or a stuck consumer; lag on all partitions points to throughput. Compare record processing time with `max.poll.interval.ms` divided by `max.poll.records`. Count rebalances in the last hour.

## Mitigate

Move slow work off the listener thread or reduce `max.poll.records`. Scale consumers up to the partition count. If one poison record is being retried forever, send it to the dead-letter topic.

## Escalate

Page the Kafka platform team if brokers are unhealthy or under-replicated. Otherwise the owning team of the consumer.
