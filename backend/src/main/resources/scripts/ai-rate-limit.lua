-- AI 검색 호출 제한. 모든 한도를 확인한 뒤 전부 통과한 경우에만 차감한다.
-- 시간은 서버 간 시계 차이를 없애기 위해 Redis TIME을 사용한다.
-- KEYS: 1 사용자 분당 버킷, 2 전체 분당 버킷, 3 사용자 일일 카운터, 4 전체 일일 카운터
-- ARGV: 1 사용자 분당 한도, 2 전체 분당 한도, 3 사용자 일일 한도, 4 전체 일일 한도, 5 일일 초기화 시간대의 UTC 오프셋(초)
-- 반환: 허용 {1, '', 0} / 거절 {0, 가장 오래 기다려야 하는 한도, Retry-After(초)}
local MINUTE_MS = 60000

local time = redis.call('TIME')
local seconds = tonumber(time[1])
local nowMs = seconds * 1000 + math.floor(tonumber(time[2]) / 1000)
local offset = tonumber(ARGV[5])
local dayEnd = (math.floor((seconds + offset) / 86400) + 1) * 86400 - offset

local function refilledTokens(key, limit)
    local state = redis.call('HMGET', key, 'tokens', 'ts')
    local tokens = tonumber(state[1]) or limit
    local updatedAt = tonumber(state[2]) or nowMs
    return math.min(limit, tokens + math.max(0, nowMs - updatedAt) * limit / MINUTE_MS)
end

local rejectedScope, retryAfter = '', 0

local function reject(scope, waitSeconds)
    if waitSeconds > retryAfter then
        rejectedScope, retryAfter = scope, waitSeconds
    end
end

local function checkBucket(scope, tokens, limit)
    if tokens < 1 then
        reject(scope, math.ceil((1 - tokens) * MINUTE_MS / limit / 1000))
    end
end

local function checkDay(scope, key, limit)
    if (tonumber(redis.call('GET', key)) or 0) >= limit then
        reject(scope, dayEnd - seconds)
    end
end

local function takeToken(key, tokens)
    redis.call('HSET', key, 'tokens', string.format('%.6f', tokens - 1), 'ts', string.format('%.0f', nowMs))
    redis.call('PEXPIRE', key, MINUTE_MS)
end

local function countDay(key)
    redis.call('INCR', key)
    redis.call('EXPIREAT', key, dayEnd)
end

local userPerMinute, globalPerMinute = tonumber(ARGV[1]), tonumber(ARGV[2])
local userTokens = refilledTokens(KEYS[1], userPerMinute)
local globalTokens = refilledTokens(KEYS[2], globalPerMinute)

checkBucket('USER_MINUTE', userTokens, userPerMinute)
checkDay('USER_DAY', KEYS[3], tonumber(ARGV[3]))
checkBucket('GLOBAL_MINUTE', globalTokens, globalPerMinute)
checkDay('GLOBAL_DAY', KEYS[4], tonumber(ARGV[4]))

if retryAfter > 0 then
    return {0, rejectedScope, retryAfter}
end

takeToken(KEYS[1], userTokens)
takeToken(KEYS[2], globalTokens)
countDay(KEYS[3])
countDay(KEYS[4])
return {1, '', 0}
