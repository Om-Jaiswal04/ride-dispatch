-- RELEASE_DRIVER: the driver's offer or trip ended (trip completed or cancelled, offer declined, assignment rejected).
-- Only releases if the driver is still committed to THIS trip.
-- KEYS 1-5. ARGV: 1 driverId, 2 tripId, 3 freshCutoffMs
-- Returns 1 released, 0 nothing to do.
local GEO = { ECONOMY = 3, PREMIUM = 4, XL = 5 }
local d = redis.call('HMGET', KEYS[1], 'status', 'tripId', 'ts', 'area', 'vt', 'lat', 'lng')
if (d[1] ~= 'OFFERED' and d[1] ~= 'ON_TRIP') or d[2] ~= ARGV[2] then
  return 0
end
redis.call('HDEL', KEYS[1], 'offerId', 'tripId', 'riderId')
if tonumber(d[3]) > tonumber(ARGV[3]) then
  redis.call('HSET', KEYS[1], 'status', 'AVAILABLE')
  if d[4] == '1' and GEO[d[5]] ~= nil then
    redis.call('GEOADD', KEYS[GEO[d[5]]], d[7], d[6], ARGV[1])
  end
else
  redis.call('HSET', KEYS[1], 'status', 'STALE')
end
return 1
