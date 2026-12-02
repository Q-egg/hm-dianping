-- KEYS[1] 是待投递 ZSET；ARGV 依次为截止时间、本次领取时间、批量上限。
local pendingKey = KEYS[1]
local members = redis.call('ZRANGEBYSCORE', pendingKey, '-inf', ARGV[1], 'LIMIT', 0, ARGV[3])

-- 原子地推迟下一次领取。进程中断后，记录仍可重试；投递确认后由发送器删除。
for _, member in ipairs(members) do
    redis.call('ZADD', pendingKey, ARGV[2], member)
end
return members
