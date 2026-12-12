# Poison messages and a growing dead-letter topic

services: any Kafka or JMS consumer

## Symptoms

The dead-letter topic or queue grows. A consumer logs the same deserialization or validation error repeatedly, for example `JsonParseException: Unexpected character`. Lag may be stuck on one partition.

## Likely causes

A producer releasing a new message format before consumers support it. A malformed message from a manual or test publish. A consumer bug on a rare but valid message shape.

## Diagnose

Read a few dead-lettered messages and their exception headers. Identify the producer and when the first bad message arrived. Check whether the messages are invalid or the consumer is wrong.

## Mitigate

Fix the producer or the consumer, then replay the dead-lettered messages. Never delete them before the owning teams agree they are not needed.

## Escalate

The producer's owning team if the format changed; the consumer's if the message is valid.
