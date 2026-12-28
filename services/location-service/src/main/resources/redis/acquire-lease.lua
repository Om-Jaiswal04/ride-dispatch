-- ACQUIRE_LEASE: take or renew a time-limited lease (leader election for periodic jobs).
-- KEYS: 1 lease key.  ARGV: 1 owner id, 2 ttlMs.
-- Returns 1 if the caller holds the lease after the call, 0 otherwise.
local holder = redis.call('GET', KEYS[1])
if not holder then
  redis.call('SET', KEYS[1], ARGV[1], 'PX', ARGV[2])
  return 1
end
if holder == ARGV[1] then
  redis.call('PEXPIRE', KEYS[1], ARGV[2])
  return 1
end
return 0
