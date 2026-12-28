-- EXPIRE_OFFER: a PENDING offer reached its deadline; release the driver. Idempotent and safe against a concurrent
-- accept/decline (they also require PENDING).
-- KEYS 1-7. ARGV: 1 driverId, 2 offerId, 3 nowMs, 4 freshCutoffMs
-- Returns the tripId if this call expired the offer, '' otherwise.
local GEO = { ECONOMY = 3, PREMIUM = 4, XL = 5 }
local member = ARGV[2] .. '|' .. ARGV[1]
local offer = redis.call('HMGET', KEYS[6], 'state', 'expiresAt', 'tripId')
if offer[1] ~= 'PENDING' then
  redis.call('ZREM', KEYS[7], member)
  return ''
end
if tonumber(ARGV[3]) < tonumber(offer[2]) then
  return ''   -- not due yet (clock skew between instances): leave it scheduled
end
redis.call('HSET', KEYS[6], 'state', 'EXPIRED')
redis.call('ZREM', KEYS[7], member)
local d = redis.call('HMGET', KEYS[1], 'status', 'offerId', 'ts', 'area', 'vt', 'lat', 'lng')
if d[1] == 'OFFERED' and d[2] == ARGV[2] then
  redis.call('HDEL', KEYS[1], 'offerId', 'tripId')
  if tonumber(d[3]) > tonumber(ARGV[4]) then
    redis.call('HSET', KEYS[1], 'status', 'AVAILABLE')
    if d[4] == '1' and GEO[d[5]] ~= nil then
      redis.call('GEOADD', KEYS[GEO[d[5]]], d[7], d[6], ARGV[1])
    end
  else
    redis.call('HSET', KEYS[1], 'status', 'STALE')
  end
end
return offer[3]
