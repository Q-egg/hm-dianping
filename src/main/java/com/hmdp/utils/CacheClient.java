package com.hmdp.utils;


import cn.hutool.core.util.BooleanUtil;
import cn.hutool.core.util.RandomUtil;
import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.github.benmanes.caffeine.cache.Cache;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import static com.hmdp.utils.RedisConstants.*;

@Component
@Slf4j
public class CacheClient {

    private final StringRedisTemplate stringRedisTemplate;

    private final Cache<String, RedisData> shopDetailLocalCache;

    public CacheClient(StringRedisTemplate stringRedisTemplate, Cache<String, RedisData> shopDetailLocalCache) {
        this.shopDetailLocalCache = shopDetailLocalCache;
        this.stringRedisTemplate = stringRedisTemplate;
    }

    public void set(String key, Object value, Long time, TimeUnit unit){
        stringRedisTemplate.opsForValue().set(key, JSONUtil.toJsonStr(value),time,unit);
    }

    public void setWithLogicalExpire(String key, Object value, Long time, TimeUnit unit)
    {
        stringRedisTemplate.opsForValue().set(key, JSONUtil.toJsonStr(logicalEntry(value, time, unit)));
        shopDetailLocalCache.invalidate(key);
    }

    private RedisData logicalEntry(Object value, Long time, TimeUnit unit) {
        RedisData redisData = new RedisData();
        redisData.setData(value);
        redisData.setExpireTime(LocalDateTime.now().plusSeconds(unit.toSeconds(time)));
        return redisData;
    }

    /**
     * 缓存穿透
     */
    public <R,ID> R queryWithPassThrough(String keyPrefix, ID id, Class<R> type, Function<ID,R> dbFallback,Long time, TimeUnit unit) {
        String key = keyPrefix + id;
        //1.根据id从redis中查询
        String json = stringRedisTemplate.opsForValue().get(key);
        //2.存在，则直接返回
        if (StrUtil.isNotBlank(json)) { //isNotBlank()只有真正有字符时才为true，例如"123"
            return JSONUtil.toBean(json,type);
        }

        //判断命中的是否为空字符串
        if(json != null){
            return null;
        }

        //3.不存在，则查询数据库
        R r = dbFallback.apply(id);

        //4.数据库不存在，返回错误信息
        if(r == null){
            //  将空值写入redis
            stringRedisTemplate.opsForValue().set(key,"",CACHE_NULL_TTL,TimeUnit.MINUTES);
            return null;
        }

        //5.存在，则将数据写入到redis,设定超时时间
        long randomTTL = RandomUtil.randomLong(0, 5);
        this.set(key,r,time + randomTTL,unit);

        //返回
        return r;
    }

    /**
     * 逻辑过期解决缓存击穿
     */
    //定义线程池
    private static final ExecutorService CACHE_REBUILD_EXECUTOR = Executors.newFixedThreadPool(10);

    public <R,ID> R queryWithLogicalExpire(String keyPrefix, ID id, Class<R> type, Function<ID,R> dbFallback,Long time, TimeUnit unit) {
        String key = keyPrefix + id;
        RedisData redisData = shopDetailLocalCache.get(key, k -> {
            String json = stringRedisTemplate.opsForValue().get(k);
            if (StrUtil.isNotBlank(json)) {
                RedisData entry = JSONUtil.toBean(json, RedisData.class);
                if (entry.getData() != null) {
                    return entry;
                }
            }
            return loadAndCacheDetail(k, id, dbFallback, time, unit, json);
        });
        if (redisData == null) {
            return null;
        }
        R r = JSONUtil.toBean((JSONObject) redisData.getData(), type);
        LocalDateTime expireTime = redisData.getExpireTime();

        //4.判断是否过期
        if(expireTime.isAfter(LocalDateTime.now())){
            //4.1未过期，返回商铺信息
            return r;
        }

        // 逻辑过期的值只供本次请求使用，下次请求重新读取 Redis。
        shopDetailLocalCache.asMap().remove(key, redisData);

        //5.缓存重建
        //5.1获取互斥锁
        String lockKey = LOCK_SHOP_KEY + id;
        boolean isLock = tryLock(lockKey);
        //5.2判断是否获取锁成功
        if(isLock){

            //二次检查redis中缓存是否过期
            String shopJsonAgain = stringRedisTemplate.opsForValue().get(key);
            if (StrUtil.isBlank(shopJsonAgain)) {
                //释放锁
                unLock(lockKey);
                RedisData loaded = loadAndCacheDetail(key, id, dbFallback, time, unit, shopJsonAgain);
                return loaded == null ? null : JSONUtil.toBean((JSONObject) loaded.getData(), type);
            }
            RedisData redisData2 = JSONUtil.toBean(shopJsonAgain, RedisData.class);
            r = JSONUtil.toBean((JSONObject) redisData2.getData(), type);
            LocalDateTime expireTime2 = redisData2.getExpireTime();
            if(expireTime2.isAfter(LocalDateTime.now())){
                //释放锁
                unLock(lockKey);
                return r;
            }

            //5.3获取成功，开启独立线程进行缓存重建
            CACHE_REBUILD_EXECUTOR.submit(()->{
                try {
                    //重建缓存
                    //1.查询数据库
                    R r1 = dbFallback.apply(id);
                    //2.写入redis
                    if (r1 != null) {
                        // 商铺更新可能已经删除该 key，异步重建只覆盖仍存在的缓存。
                        RedisData rebuilt = logicalEntry(r1, time, unit);
                        stringRedisTemplate.opsForValue().setIfPresent(key, JSONUtil.toJsonStr(rebuilt));
                    }

                } catch (Exception e) {
                    throw new RuntimeException(e);
                }finally {
                    //释放锁
                    unLock(lockKey);
                }
            });
        }


        //5.4获取失败，返回过期的商铺信息
        return r;
    }


    private <R, ID> RedisData loadAndCacheDetail(String key, ID id, Function<ID, R> dbFallback,
                                                   Long time, TimeUnit unit, String previousJson) {
        R value = dbFallback.apply(id);
        if (value == null) {
            return null;
        }
        RedisData entry = logicalEntry(JSONUtil.parseObj(value), time, unit);
        String json = JSONUtil.toJsonStr(entry);
        if (previousJson == null) {
            // 多个实例同时回源时，保留先写入 Redis 的结果。
            stringRedisTemplate.opsForValue().setIfAbsent(key, json);
        } else {
            // 替换空字符串或缺少店铺数据的旧缓存。
            stringRedisTemplate.opsForValue().setIfPresent(key, json);
        }
        return entry;
    }

    public void invalidateShop(Long id) {
        String key = CACHE_SHOP_KEY + id;
        try {
            stringRedisTemplate.delete(key);
        } finally {
            shopDetailLocalCache.invalidate(key);
        }
    }

    /**
     * 解决缓存击穿问题，获取锁
     */
    private boolean tryLock(String key){
        Boolean flag = stringRedisTemplate.opsForValue().setIfAbsent(key, "1", LOCK_SHOP_TTL, TimeUnit.SECONDS);
        return BooleanUtil.isTrue((flag));
    }

    /**
     * 解决缓存击穿问题，释放锁
     */
    private void unLock(String key){
        stringRedisTemplate.delete(key);
    }
}
