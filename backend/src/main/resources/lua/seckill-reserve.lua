-- KEYS：1库存String，2活动Hash，3资格及请求状态Hash，4可选的异步发送到期索引ZSET。
-- ARGV：1用户ID，2服务端生成的32位小写UUID，3服务端当前毫秒时间。
-- 返回值对应SeckillReserveStatus。脚本使用Redis 3.2支持的命令。

if (#KEYS ~= 3 and #KEYS ~= 4) or #ARGV ~= 3 then
    return 8
end

local userId = ARGV[1]
local requestId = ARGV[2]
local now = tonumber(ARGV[3])
local dueKey = KEYS[4]

if not string.match(userId, '^[1-9][0-9]*$')
    or #requestId ~= 32
    or not string.match(requestId, '^[0-9a-f]+$')
    or not now or now < 0 or now % 1 ~= 0 then
    return 8
end

-- 类型和初始化检查放在写操作之前，缓存缺失或损坏时停止预扣。
if redis.call('TYPE', KEYS[1]).ok ~= 'string'
    or redis.call('TYPE', KEYS[2]).ok ~= 'hash'
    or redis.call('TYPE', KEYS[3]).ok ~= 'hash' then
    return 1
end

if redis.call('HGET', KEYS[2], 'ready') ~= '1'
    or redis.call('HGET', KEYS[3], '_init') ~= '1' then
    return 1
end
if dueKey then
    local dueType = redis.call('TYPE', dueKey).ok
    if dueType ~= 'none' and dueType ~= 'zset' then return 1 end
end

local userField = 'user:' .. userId
local ownerField = 'owner:' .. requestId
local stateField = 'state:' .. requestId
local createdField = 'created:' .. requestId
local orderField = 'order:' .. requestId
local publishField = 'publish:' .. requestId
local attemptField = 'publishAttempt:' .. requestId
local oldState = redis.call('HGET', KEYS[3], stateField)

-- 已有请求先返回原状态，避免售罄或活动结束后重试时再次扣库存。
if oldState then
    if oldState == 'PENDING'
        and redis.call('HGET', KEYS[3], ownerField) == userId then
        if redis.call('HGET', KEYS[3], userField) ~= requestId then
            return 1
        end
        if dueKey then
            local publish = redis.call('HGET', KEYS[3], publishField)
            if publish == 'PENDING' or publish == 'SENDING' then
                if not redis.call('ZSCORE', dueKey, requestId) then return 1 end
            elseif publish ~= 'SENT' and publish ~= 'REVIEW_REQUIRED' then
                return 1
            end
        end
        return 6
    end
    return 7
end

if redis.call('HEXISTS', KEYS[3], ownerField) == 1
    or redis.call('HEXISTS', KEYS[3], createdField) == 1
    or redis.call('HEXISTS', KEYS[3], orderField) == 1 then
    return 1
end
if dueKey and (redis.call('HEXISTS', KEYS[3], publishField) == 1
    or redis.call('HEXISTS', KEYS[3], attemptField) == 1
    or redis.call('ZSCORE', dueKey, requestId)) then return 1 end

local startAt = tonumber(redis.call('HGET', KEYS[2], 'startAt'))
local endAt = tonumber(redis.call('HGET', KEYS[2], 'endAt'))

if not startAt or not endAt or startAt >= endAt
    or startAt % 1 ~= 0 or endAt % 1 ~= 0 then
    return 1
end

if now < startAt then
    return 2
end

if now >= endAt then
    return 3
end

if redis.call('HEXISTS', KEYS[3], userField) == 1 then
    return 5
end

-- 库存采用Java Integer可表达的非负整数，拒绝小数、科学计数和非法格式。
local stockText = redis.call('GET', KEYS[1])
if not stockText or not string.match(stockText, '^[0-9]+$')
    or (#stockText > 1 and string.sub(stockText, 1, 1) == '0') then
    return 1
end

local stock = tonumber(stockText)
if not stock or stock > 2147483647 then
    return 1
end

if stock == 0 then
    return 4
end

redis.call('DECR', KEYS[1])
redis.call('HMSET', KEYS[3],
    userField, requestId,
    ownerField, userId,
    stateField, 'PENDING',
    createdField, ARGV[3])

if dueKey then
    redis.call('HMSET', KEYS[3], publishField, 'PENDING', attemptField, '0')
    redis.call('ZADD', dueKey, ARGV[3], requestId)
end

return 0
