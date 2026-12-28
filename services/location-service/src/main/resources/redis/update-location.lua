-- UPDATE_LOCATION: apply one location ping.
-- ARGV: 1 driverId, 2 lat, 3 lng, 4 tsMs, 5 inArea ('1' inside the city's service area, '0' outside)
-- Returns:  1 applied
--           0 ignored: driver is not online (no shift) — pings never create state
--          -1 ignored: not newer than the last applied ping (duplicate or out of order)
local GEO = { ECONOMY = 3, PREMIUM = 4, XL = 5 }
local state = redis.call('HMGET', KEYS[1], 'status', 'ts', 'vt')
local status, lastTs, vt = state[1], state[2], state[3]
if not status then
  return 0
end
if tonumber(ARGV[4]) <= tonumber(lastTs) then
  return -1
end
redis.call('HSET', KEYS[1], 'lat', ARGV[2], 'lng', ARGV[3], 'ts', ARGV[4])
redis.call('ZADD', KEYS[2], ARGV[4], ARGV[1])
if status == 'STALE' then
  -- Heartbeats resumed without the driver going offline: available again.
  redis.call('HSET', KEYS[1], 'status', 'AVAILABLE')
  status = 'AVAILABLE'
end
local geo = GEO[vt]
if status == 'AVAILABLE' and geo ~= nil then
  if ARGV[5] == '1' then
    redis.call('GEOADD', KEYS[geo], ARGV[3], ARGV[2], ARGV[1])
  else
    -- Outside the service area: keep tracking, but never offer rides there.
    redis.call('ZREM', KEYS[geo], ARGV[1])
  end
end
return 1
