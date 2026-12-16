-- KEYS[1]：库存Key
-- KEYS[2]：活动信息Key
-- KEYS[3]：购买资格Key

-- 已存在任意相关数据，都拒绝重新初始化
if redis.call('EXISTS', KEYS[1]) == 1
    or redis.call('EXISTS', KEYS[2]) == 1
    or redis.call('EXISTS', KEYS[3]) == 1 then
    return 0
end

-- 占位，表示初始化已经开始，但还没有准备完成
redis.call('HSET', KEYS[2], 'ready', '0')

return 1