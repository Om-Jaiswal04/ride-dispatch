-- ACCEPT_OFFER: the driver accepts. Idempotent for the same driver.
-- KEYS 1-7. ARGV: 1 driverId, 2 offerId, 3 nowMs
-- Returns 'OK:<tripId>' | 'UNKNOWN' | 'NOT_YOURS' | 'CLOSED' (declined/expired) | 'DRIVER_GONE' (went offline)
local offer = redis.call('HMGET', KEYS[6], 'state', 'driverId', 'expiresAt', 'tripId')
if not offer[1] then
  return 'UNKNOWN'
end
if offer[2] ~= ARGV[1] then
  return 'NOT_YOURS'
end
if offer[1] == 'ACCEPTED' then
  return 'OK:' .. offer[4]
end
if offer[1] ~= 'PENDING' or tonumber(ARGV[3]) >= tonumber(offer[3]) then
  return 'CLOSED'
end
local driver = redis.call('HMGET', KEYS[1], 'status', 'offerId')
if driver[1] ~= 'OFFERED' or driver[2] ~= ARGV[2] then
  return 'DRIVER_GONE'
end
redis.call('HSET', KEYS[6], 'state', 'ACCEPTED')
redis.call('ZREM', KEYS[7], ARGV[2] .. '|' .. ARGV[1])
return 'OK:' .. offer[4]
