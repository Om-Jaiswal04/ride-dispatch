-- DECLINE_OFFER: the driver declines; they become AVAILABLE again (or STALE if their position is old).
-- KEYS 1-7. ARGV: 1 driverId, 2 offerId, 3 freshCutoffMs
-- Returns 'OK:<tripId>' | 'UNKNOWN' | 'NOT_YOURS' | 'CLOSED'
local GEO = { ECONOMY = 3, PREMIUM = 4, XL = 5 }
local offer = redis.call('HMGET', KEYS[6], 'state', 'driverId', 'tripId')
if not offer[1] then
  return 'UNKNOWN'
end
if offer[2] ~= ARGV[1] then
  return 'NOT_YOURS'
end
if offer[1] ~= 'PENDING' then
  return 'CLOSED'
end
redis.call('HSET', KEYS[6], 'state', 'DECLINED')
redis.call('ZREM', KEYS[7], ARGV[2] .. '|' .. ARGV[1])
local d = redis.call('HMGET', KEYS[1], 'status', 'offerId', 'ts', 'area', 'vt', 'lat', 'lng')
if d[1] == 'OFFERED' and d[2] == ARGV[2] then
  redis.call('HDEL', KEYS[1], 'offerId', 'tripId')
  if tonumber(d[3]) > tonumber(ARGV[3]) then
    redis.call('HSET', KEYS[1], 'status', 'AVAILABLE')
    if d[4] == '1' and GEO[d[5]] ~= nil then
      redis.call('GEOADD', KEYS[GEO[d[5]]], d[7], d[6], ARGV[1])
    end
  else
    redis.call('HSET', KEYS[1], 'status', 'STALE')
  end
end
return 'OK:' .. offer[3]
