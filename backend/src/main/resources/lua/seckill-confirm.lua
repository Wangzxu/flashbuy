-- KEYS：1库存String，2活动Hash，3资格及请求状态Hash，4可选的异步发送到期索引。
-- ARGV：1用户ID，2请求ID，3已提交的order_info.id。
-- 返回值对应SeckillStockMutationStatus。订单是否提交由Java调用方保证。
if (#KEYS ~= 3 and #KEYS ~= 4) or #ARGV ~= 3 then
    return 6
end

local userId = ARGV[1]
local requestId = ARGV[2]
local orderId = ARGV[3]
-- ID按字符串比较，避免Lua浮点数损失BIGINT精度。
if not string.match(userId, '^[1-9][0-9]*$')
    or #requestId ~= 32 or not string.match(requestId, '^[0-9a-f]+$')
    or not string.match(orderId, '^[1-9][0-9]*$') then
    return 6
end

if redis.call('TYPE', KEYS[1]).ok ~= 'string'
    or redis.call('TYPE', KEYS[2]).ok ~= 'hash'
    or redis.call('TYPE', KEYS[3]).ok ~= 'hash' then
    return 2
end
if redis.call('HGET', KEYS[2], 'ready') ~= '1'
    or redis.call('HGET', KEYS[3], '_init') ~= '1' then
    return 2
end

local userField = 'user:' .. userId
local ownerField = 'owner:' .. requestId
local stateField = 'state:' .. requestId
local createdField = 'created:' .. requestId
local orderField = 'order:' .. requestId
local state = redis.call('HGET', KEYS[3], stateField)
local owner = redis.call('HGET', KEYS[3], ownerField)
local created = redis.call('HGET', KEYS[3], createdField)
local oldOrder = redis.call('HGET', KEYS[3], orderField)

if not state then
    if owner or created or oldOrder then return 2 end
    return 3
end
if not owner then return 2 end
if owner ~= userId then return 4 end
if not created or not string.match(created, '^[0-9]+$') then return 2 end
-- 释放后的请求不能重新确认，即使用户已发起另一笔新预扣。
if state == 'RELEASED' then return 5 end
if state ~= 'PENDING' and state ~= 'CONFIRMED' then return 5 end
if redis.call('HGET', KEYS[3], userField) ~= requestId then return 2 end

if state == 'CONFIRMED' then
    if not oldOrder or not string.match(oldOrder, '^[1-9][0-9]*$') then return 2 end
    if oldOrder == orderId then return 1 end
    return 5
end
if oldOrder then return 2 end

-- 已预扣过库存，确认只写状态和订单号，不再扣减。
redis.call('HMSET', KEYS[3], stateField, 'CONFIRMED', orderField, orderId)
if KEYS[4] and redis.call('TYPE', KEYS[4]).ok == 'zset' then
    redis.call('ZREM', KEYS[4], requestId)
end
return 0
