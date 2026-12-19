-- KEYS：1库存String，2活动Hash，3资格及请求状态Hash，4可选的异步发送到期索引。
-- ARGV：1用户ID，2请求ID。
-- 仅供确定数据库事务回滚后的补偿，不能用于订单取消或提交结果不明。
-- 返回值对应SeckillStockMutationStatus。
if (#KEYS ~= 3 and #KEYS ~= 4) or #ARGV ~= 2 then return 6 end

local userId = ARGV[1]
local requestId = ARGV[2]
if not string.match(userId, '^[1-9][0-9]*$')
    or #requestId ~= 32 or not string.match(requestId, '^[0-9a-f]+$') then
    return 6
end

if redis.call('TYPE', KEYS[1]).ok ~= 'string'
    or redis.call('TYPE', KEYS[2]).ok ~= 'hash'
    or redis.call('TYPE', KEYS[3]).ok ~= 'hash' then
    return 2
end
if redis.call('HGET', KEYS[2], 'ready') ~= '1'
    or redis.call('HGET', KEYS[3], '_init') ~= '1' then return 2 end

local userField = 'user:' .. userId
local ownerField = 'owner:' .. requestId
local stateField = 'state:' .. requestId
local createdField = 'created:' .. requestId
local orderField = 'order:' .. requestId
local state = redis.call('HGET', KEYS[3], stateField)
local owner = redis.call('HGET', KEYS[3], ownerField)
local created = redis.call('HGET', KEYS[3], createdField)
local order = redis.call('HGET', KEYS[3], orderField)
local userRequest = redis.call('HGET', KEYS[3], userField)

if not state then
    if owner or created or order then return 2 end
    return 3
end
if not owner then return 2 end
if owner ~= userId then return 4 end
if not created or not string.match(created, '^[0-9]+$') then return 2 end
if state == 'CONFIRMED' then return 5 end
if state == 'RELEASED' then
    if order or userRequest == requestId then return 2 end
    -- 用户可能已有新请求，旧请求重试不能删除新资格，也不能再次加库存。
    return 1
end
if state ~= 'PENDING' then return 5 end
if userRequest ~= requestId or order then return 2 end

-- INCR前检查整数格式和上限，避免写入中途报错。Lua错误不会回滚之前的写操作。
local stockText = redis.call('GET', KEYS[1])
if not stockText or not string.match(stockText, '^[0-9]+$')
    or (#stockText > 1 and string.sub(stockText, 1, 1) == '0') then return 2 end
local stock = tonumber(stockText)
if not stock or stock >= 2147483647 then return 2 end

redis.call('INCR', KEYS[1])
redis.call('HDEL', KEYS[3], userField)
-- 保留归属和终态用于幂等重试，不能删除整条请求记录。
redis.call('HSET', KEYS[3], stateField, 'RELEASED')
if KEYS[4] and redis.call('TYPE', KEYS[4]).ok == 'zset' then
    redis.call('ZREM', KEYS[4], requestId)
end
return 0
