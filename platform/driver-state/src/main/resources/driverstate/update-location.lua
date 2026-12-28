-- UPDATE_LOCATION: apply one ping.
-- ARGV: 1 driverId, 2 lat, 3 lng, 4 tsMs, 5 inArea ('1'/'0')
-- Returns 'APPLIED', 'APPLIED:<tripId>:<riderId>' (driver is ON_TRIP: forward the position to that rider),
-- 'NOT_ONLINE' (pings never create state) or 'OUT_OF_ORDER' (not newer than the last ping).
local GEO = { ECONOMY = 3, PREMIUM = 4, XL = 5 }
local state = redis.call('HMGET', KEYS[1], 'status', 'ts', 'vt', 'tripId', 'riderId')
local status, lastTs, vt = state[1], state[2], state[3]
if not status then
  return 'NOT_ONLINE'
end
if tonumber(ARGV[4]) <= tonumber(lastTs) then
  return 'OUT_OF_ORDER'
end
redis.call('HSET', KEYS[1], 'lat', ARGV[2], 'lng', ARGV[3], 'ts', ARGV[4], 'area', ARGV[5])
redis.call('ZADD', KEYS[2], ARGV[4], ARGV[1])
if status == 'STALE' then
  redis.call('HSET', KEYS[1], 'status', 'AVAILABLE')
  status = 'AVAILABLE'
end
local geo = GEO[vt]
if status == 'AVAILABLE' and geo ~= nil then
  if ARGV[5] == '1' then
    redis.call('GEOADD', KEYS[geo], ARGV[3], ARGV[2], ARGV[1])
  else
    redis.call('ZREM', KEYS[geo], ARGV[1])
  end
end
if status == 'ON_TRIP' and state[4] and state[5] then
  return 'APPLIED:' .. state[4] .. ':' .. state[5]
end
return 'APPLIED'
