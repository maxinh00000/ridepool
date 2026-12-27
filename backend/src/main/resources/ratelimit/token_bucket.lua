-- Token buckets, checked and charged together (docs/DESIGN.md section 13.1).
--
-- KEYS[i]           bucket key, e.g. rl:api-user:<uuid>
-- ARGV[2i-1]        capacity of bucket i (tokens; also the burst size)
-- ARGV[2i]          refill interval of bucket i in ms (one token comes back every this many ms)
--
-- A request costs one token from every bucket, or nothing at all: if any bucket is empty the
-- request is refused and no bucket is charged, so a refused request does not eat into the others.
-- The clock is Redis TIME, one clock for every app node.
--
-- Returns {allowed (1/0), retry-after ms (0 if allowed), remaining tokens of bucket 1, 2, ...}.
-- A bucket expires once it would be full again, so idle users cost no memory.

local t = redis.call('TIME')
local now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)

local n = #KEYS
local tokens = {}
local allowed = true
local retry = 0

for i = 1, n do
  local capacity = tonumber(ARGV[2 * i - 1])
  local every = tonumber(ARGV[2 * i])
  local b = redis.call('HMGET', KEYS[i], 'tokens', 'ts')
  local tk = tonumber(b[1])
  local ts = tonumber(b[2])
  if tk == nil or ts == nil then
    tk = capacity
  elseif now > ts then
    tk = math.min(capacity, tk + (now - ts) / every)
  end
  tokens[i] = tk
  if tk < 1 then
    allowed = false
    retry = math.max(retry, math.ceil((1 - tk) * every))
  end
end

local result = { allowed and 1 or 0, retry }
for i = 1, n do
  local capacity = tonumber(ARGV[2 * i - 1])
  local every = tonumber(ARGV[2 * i])
  local tk = tokens[i]
  if allowed then tk = tk - 1 end
  redis.call('HSET', KEYS[i], 'tokens', tostring(tk), 'ts', now)
  redis.call('PEXPIRE', KEYS[i], math.ceil((capacity - tk) * every) + 1000)
  result[#result + 1] = math.floor(tk)
end
return result
