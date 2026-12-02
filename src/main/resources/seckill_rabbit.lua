-- ARGV 按顺序为券 ID、用户 ID、订单 ID、预订时间和支付截止时间（Unix 毫秒）。
-- 返回值：0 预订成功，1 库存不足，2 重复下单。
local voucherId = ARGV[1]
local userId = ARGV[2]
local orderId = ARGV[3]
local reservedAtMillis = ARGV[4]

local expiresAtMillis = ARGV[5]
if #ARGV ~= 5 or not string.match(reservedAtMillis, '^%d+$') or not string.match(expiresAtMillis, '^%d+$') then
    return redis.error_reply('Expected voucherId, userId, orderId and two millisecond timestamps')
end

local stockKey = 'seckill:stock:' .. voucherId
local orderKey = 'seckill:order:' .. voucherId
local reservationKey = 'seckill:reservation:' .. voucherId
local pendingKey = 'seckill:mq:pending'

if (tonumber(redis.call('GET', stockKey)) or 0) <= 0 then
    return 1
end
if redis.call('SISMEMBER', orderKey, userId) == 1
        or redis.call('HEXISTS', reservationKey, userId) == 1 then
    return 2
end

-- Redis 脚本执行出错时不会撤销先前的写入，扣库存前先检查待投递集合。
local pendingType = redis.call('TYPE', pendingKey).ok
if pendingType ~= 'none' and pendingType ~= 'zset' then
    return redis.error_reply('Expected a sorted set at ' .. pendingKey)
end

-- 全程拼接原始 ID 字符串，避免长整型订单号丢失精度。
local pendingOrder = orderId .. '|' .. userId .. '|' .. voucherId .. '|' .. reservedAtMillis .. '|' .. expiresAtMillis
redis.call('DECR', stockKey)
redis.call('SADD', orderKey, userId)
redis.call('HSET', reservationKey, userId, orderId)
redis.call('ZADD', pendingKey, reservedAtMillis, pendingOrder)
return 0
