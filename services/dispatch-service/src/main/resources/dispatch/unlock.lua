-- UNLOCK: release a lock only if we still own it (compare-and-delete), so an expired-and-retaken lock is never
-- released by its previous owner.
-- KEYS: 1 lock.  ARGV: 1 owner token
if redis.call('GET', KEYS[1]) == ARGV[1] then
  return redis.call('DEL', KEYS[1])
end
return 0
