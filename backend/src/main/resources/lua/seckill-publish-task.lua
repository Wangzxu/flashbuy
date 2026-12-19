-- KEYS：1请求Hash，2发送到期ZSET。同一个商品的两个Key。
-- ARGV：操作、请求ID、发送轮次、当前时间或下次发送时间、租约到期时间或错误摘要。
-- claim 成功返回 [userId, reservedAtMillis, attempt]，其余成功返回 [1]。
-- 空数组表示任务不存在、未到期或轮次已失效。这里不修改库存。
local operation, requestId, expectedAttempt, time, extra = unpack(ARGV)
local requests, due = KEYS[1], KEYS[2]
local dueAt = redis.call('ZSCORE', due, requestId)
if not dueAt then return {} end

local state = redis.call('HGET', requests, 'state:' .. requestId)
local publishField = 'publish:' .. requestId
local attemptField = 'publishAttempt:' .. requestId
local errorField = 'publishError:' .. requestId
local publish = redis.call('HGET', requests, publishField)
local attempt = redis.call('HGET', requests, attemptField)

if state == 'CONFIRMED' or state == 'RELEASED' then
    redis.call('ZREM', due, requestId)
    return {}
end
if state ~= 'PENDING' or (publish ~= 'PENDING' and publish ~= 'SENDING')
    or not attempt or not string.match(attempt, '^[0-9]+$') then
    return redis.error_reply('ERR inconsistent seckill publish task')
end

if operation == 'claim' then
    if tonumber(dueAt) > tonumber(time) then return {} end
    local userId = redis.call('HGET', requests, 'owner:' .. requestId)
    local reservedAt = redis.call('HGET', requests, 'created:' .. requestId)
    if not userId or not string.match(userId, '^[1-9][0-9]*$')
        or not reservedAt or not string.match(reservedAt, '^[0-9]+$')
        or redis.call('HGET', requests, 'user:' .. userId) ~= requestId
        or tonumber(attempt) >= 2147483647 then
        return redis.error_reply('ERR invalid seckill publish task data')
    end
    local nextAttempt = tostring(tonumber(attempt) + 1)
    redis.call('HMSET', requests, publishField, 'SENDING', attemptField, nextAttempt)
    redis.call('ZADD', due, extra, requestId)
    return {userId, reservedAt, nextAttempt}
end

if publish ~= 'SENDING' or attempt ~= expectedAttempt then return {} end
if operation == 'ack' then
    redis.call('HSET', requests, publishField, 'SENT')
    redis.call('HDEL', requests, errorField)
    redis.call('ZREM', due, requestId)
elseif operation == 'retry' then
    redis.call('HMSET', requests, publishField, 'PENDING', errorField, extra)
    redis.call('ZADD', due, time, requestId)
elseif operation == 'review' then
    redis.call('HMSET', requests, publishField, 'REVIEW_REQUIRED', errorField, extra)
    redis.call('ZREM', due, requestId)
else
    return redis.error_reply('ERR invalid seckill publish operation')
end
return {'1'}
