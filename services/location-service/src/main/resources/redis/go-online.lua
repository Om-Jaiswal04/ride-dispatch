-- GO_ONLINE: start (or restart) a driver's shift as AVAILABLE at a position.
-- ARGV: 1 driverId, 2 vehicleType, 3 lat, 4 lng, 5 tsMs, 6 ttlMs (max shift length)
-- Returns 1.
local GEO = { ECONOMY = 3, PREMIUM = 4, XL = 5 }
local target = GEO[ARGV[2]]
if target == nil then
  return redis.error_reply('unknown vehicle type ' .. ARGV[2])
end
-- Remove any membership from an earlier shift (possibly with another vehicle type).
for i = 3, 5 do
  redis.call('ZREM', KEYS[i], ARGV[1])
end
redis.call('DEL', KEYS[1])
redis.call('HSET', KEYS[1], 'status', 'AVAILABLE', 'vt', ARGV[2], 'lat', ARGV[3], 'lng', ARGV[4],
  'ts', ARGV[5], 'since', ARGV[5])
redis.call('PEXPIRE', KEYS[1], ARGV[6])
redis.call('ZADD', KEYS[2], ARGV[5], ARGV[1])
redis.call('GEOADD', KEYS[target], ARGV[4], ARGV[3], ARGV[1])
return 1
