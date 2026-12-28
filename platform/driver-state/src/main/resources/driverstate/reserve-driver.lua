-- RESERVE_DRIVER: the core correctness primitive. Atomically turns an AVAILABLE, fresh driver into OFFERED and
-- creates the offer. Two dispatchers racing for one driver: exactly one gets 1.
-- KEYS 1-7. ARGV: 1 driverId, 2 tripId, 3 offerId, 4 expiresAtMs, 5 offerTtlMs, 6 freshCutoffMs, 7 nowMs
-- Returns 1 reserved, 0 not available (status, staleness or gone).
local GEO = { ECONOMY = 3, PREMIUM = 4, XL = 5 }
local state = redis.call('HMGET', KEYS[1], 'status', 'ts', 'vt')
if state[1] ~= 'AVAILABLE' then
  return 0
end
if tonumber(state[2]) <= tonumber(ARGV[6]) then
  return 0   -- last ping too old: not swept yet, but never offer a driver who may be gone
end
redis.call('HSET', KEYS[1], 'status', 'OFFERED', 'offerId', ARGV[3], 'tripId', ARGV[2])
local geo = GEO[state[3]]
if geo ~= nil then
  redis.call('ZREM', KEYS[geo], ARGV[1])
end
redis.call('HSET', KEYS[6], 'tripId', ARGV[2], 'driverId', ARGV[1], 'state', 'PENDING',
  'expiresAt', ARGV[4], 'createdAt', ARGV[7])
redis.call('PEXPIRE', KEYS[6], ARGV[5])
redis.call('ZADD', KEYS[7], ARGV[4], ARGV[3] .. '|' .. ARGV[1])
return 1
