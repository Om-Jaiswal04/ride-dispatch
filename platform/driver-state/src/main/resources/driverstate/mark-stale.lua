-- MARK_STALE: hide an AVAILABLE driver whose heartbeats stopped. Re-checks freshness inside the script (a ping that
-- landed after the sweeper read its candidates wins). OFFERED / ON_TRIP drivers are not changed — their commitment
-- is handled by offer expiry / trip flow — but stay watched: their check is deferred, so a driver released later
-- without pinging is still caught.
-- ARGV: 1 driverId, 2 cutoffMs, 3 nowMs
-- Returns 1 marked stale, 0 otherwise.
local state = redis.call('HMGET', KEYS[1], 'status', 'ts')
local status, ts = state[1], state[2]
if not status then
  redis.call('ZREM', KEYS[2], ARGV[1])
  return 0
end
if tonumber(ts) > tonumber(ARGV[2]) then
  return 0
end
if status ~= 'AVAILABLE' then
  if status == 'STALE' then
    redis.call('ZREM', KEYS[2], ARGV[1])
  else
    redis.call('ZADD', KEYS[2], ARGV[3], ARGV[1])
  end
  return 0
end
redis.call('HSET', KEYS[1], 'status', 'STALE')
redis.call('ZREM', KEYS[2], ARGV[1])
for i = 3, 5 do
  redis.call('ZREM', KEYS[i], ARGV[1])
end
return 1
