local voucherId = ARGV[1]
local userId = ARGV[2]
local orderId = ARGV[3]

local stockKey = "seckill:stock:"..voucherId
local orderKey = "seckill:order:"..voucherId
local reservationKey = "seckill:reservation:"..voucherId
local reservation = redis.call('hget',reservationKey,userId)
local isMember = redis.call('sismember',orderKey,userId)

-- 重试旧订单时保留用户的新订单。旧版下单只记录集合成员。
if reservation and reservation ~= orderId then
    return 1
end
-- 库存键缺失时保留回补任务，避免从 0 开始误设库存。
if redis.call('exists',stockKey) == 0 then
    return 0
end

if not reservation and isMember == 0 then
    return 1
end

redis.call('incrby',stockKey,1)
redis.call('srem',orderKey,userId)
redis.call('hdel',reservationKey,userId)
return 1
