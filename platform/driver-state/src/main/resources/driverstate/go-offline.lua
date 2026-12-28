-- GO_OFFLINE: end a shift. Refused while ON_TRIP. A pending offer is abandoned (accepting it later fails cleanly).
-- ARGV: 1 driverId
-- Returns 1 ended, 0 was not online, -1 refused (on a trip).
local status = redis.call('HGET', KEYS[1], 'status')
if status == 'ON_TRIP' then
  return -1
end
local existed = redis.call('DEL', KEYS[1])
redis.call('ZREM', KEYS[2], ARGV[1])
for i = 3, 5 do
  redis.call('ZREM', KEYS[i], ARGV[1])
end
return existed
