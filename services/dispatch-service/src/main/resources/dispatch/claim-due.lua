-- CLAIM_DUE: claim up to N due sessions with a visibility lease. Claimed members are not removed but rescheduled to
-- now + lease, so if the claiming instance dies mid-step another instance picks them up when the lease runs out.
-- KEYS: 1 due zset.  ARGV: 1 nowMs, 2 leaseMs, 3 limit
-- Returns the claimed trip ids.
local due = redis.call('ZRANGEBYSCORE', KEYS[1], '-inf', ARGV[1], 'LIMIT', 0, tonumber(ARGV[3]))
local leaseUntil = tonumber(ARGV[1]) + tonumber(ARGV[2])
for _, member in ipairs(due) do
  redis.call('ZADD', KEYS[1], leaseUntil, member)
end
return due
