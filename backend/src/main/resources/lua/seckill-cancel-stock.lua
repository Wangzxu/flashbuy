-- KEYS与reserve相同。ARGV：1用户ID，2已取消的order_info.id，3恢复数量。
-- 数据库已提交取消由Java保证；返回SeckillStockMutationStatus，不修改请求确认状态。
if #KEYS ~= 3 or #ARGV ~= 3 then return 6 end
local userId = ARGV[1]
local orderId = ARGV[2]
local countText = ARGV[3]
if not string.match(userId, '^[1-9][0-9]*$')
    or not string.match(orderId, '^[1-9][0-9]*$')
    or not string.match(countText, '^[1-9][0-9]*$') then return 6 end
local count = tonumber(countText)
if not count or count > 2147483647 then return 6 end

if redis.call('TYPE', KEYS[1]).ok ~= 'string'
    or redis.call('TYPE', KEYS[2]).ok ~= 'hash'
    or redis.call('TYPE', KEYS[3]).ok ~= 'hash' then return 2 end
if redis.call('HGET', KEYS[2], 'ready') ~= '1'
    or redis.call('HGET', KEYS[3], '_init') ~= '1' then return 2 end

local cancelField = 'cancelled:' .. orderId
local expected = userId .. ':' .. countText
local old = redis.call('HGET', KEYS[3], cancelField)
if old then
    if old == expected then return 1 end
    return 5
end

local stockText = redis.call('GET', KEYS[1])
if not stockText or not string.match(stockText, '^[0-9]+$')
    or (#stockText > 1 and string.sub(stockText, 1, 1) == '0') then return 2 end
local stock = tonumber(stockText)
if not stock or stock > 2147483647 - count then return 2 end

-- 写前完成校验。库存与订单恢复标记一起原子写入，超时重试也只加回一次。
redis.call('INCRBY', KEYS[1], countText)
redis.call('HSET', KEYS[3], cancelField, expected)
-- 不删除已有资格；历史缓存缺少资格时补上已购标记。
redis.call('HSETNX', KEYS[3], 'user:' .. userId, 'history:' .. orderId)
return 0
