-- Paddle's occurred_at of the last subscription event applied to the row, so stale or redelivered
-- webhooks can be ignored. NULL means no event recorded yet: the next event always applies.
ALTER TABLE org_subscriptions ADD COLUMN paddle_last_event_occurred_at TIMESTAMPTZ NULL;
