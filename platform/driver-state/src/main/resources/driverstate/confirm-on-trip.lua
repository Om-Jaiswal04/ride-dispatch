-- CONFIRM_ON_TRIP: trip-service (the source of truth) assigned this driver to the trip; reflect it.
-- KEYS 1-5. ARGV: 1 driverId, 2 tripId, 3 riderId (stored so the driver's pings can be forwarded to the rider)
-- Returns 1 driver is ON_TRIP for the trip, 0 driver not on shift, -1 driver committed to a different trip.
local d = redis.call('HMGET', KEYS[1], 'status', 'tripId')
if not d[1] then
  return 0
end
if d[1] == 'ON_TRIP' then
  if d[2] == ARGV[2] then
    redis.call('HSET', KEYS[1], 'riderId', ARGV[3])
    return 1
  end
  return -1
end
if d[1] == 'OFFERED' and d[2] ~= ARGV[2] then
  return -1
end
redis.call('HSET', KEYS[1], 'status', 'ON_TRIP', 'tripId', ARGV[2], 'riderId', ARGV[3])
redis.call('HDEL', KEYS[1], 'offerId')
for i = 3, 5 do
  redis.call('ZREM', KEYS[i], ARGV[1])
end
return 1
