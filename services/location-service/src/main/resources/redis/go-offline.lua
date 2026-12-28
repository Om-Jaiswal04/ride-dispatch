-- GO_OFFLINE: end a driver's shift; removes every trace from the city's live state. Idempotent.
-- ARGV: 1 driverId
-- Returns 1 if the driver was online, 0 otherwise.
local existed = redis.call('DEL', KEYS[1])
redis.call('ZREM', KEYS[2], ARGV[1])
for i = 3, 5 do
  redis.call('ZREM', KEYS[i], ARGV[1])
end
return existed
