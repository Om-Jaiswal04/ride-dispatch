-- MARK_STALE: hide a driver whose heartbeats stopped. Re-checks freshness inside the script, so a ping that
-- arrived after the sweeper read its candidate list wins (no lost update).
-- ARGV: 1 driverId, 2 cutoffMs (pings at or before this are stale)
-- Returns 1 if marked stale, 0 if skipped.
local ts = redis.call('HGET', KEYS[1], 'ts')
if not ts then
  redis.call('ZREM', KEYS[2], ARGV[1])   -- shift already ended: just drop the leftover entry
  return 0
end
if tonumber(ts) > tonumber(ARGV[2]) then
  return 0
end
redis.call('HSET', KEYS[1], 'status', 'STALE')
redis.call('ZREM', KEYS[2], ARGV[1])
for i = 3, 5 do
  redis.call('ZREM', KEYS[i], ARGV[1])
end
return 1
