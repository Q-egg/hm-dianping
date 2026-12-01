package com.hmdp.service.impl;

import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONUtil;
import com.github.benmanes.caffeine.cache.Cache;
import com.hmdp.dto.Result;
import com.hmdp.entity.ShopType;
import com.hmdp.mapper.ShopTypeMapper;
import com.hmdp.service.IShopTypeService;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import javax.annotation.Resource;
import java.util.List;

import static com.hmdp.utils.RedisConstants.CACHE_SHOP_TYPE_KEY;

/**
 * <p>
 *  服务实现类
 * </p>
 *
 * @author G-egg
 * @since 2026-11-26
 */
@Service
public class ShopTypeServiceImpl extends ServiceImpl<ShopTypeMapper, ShopType> implements IShopTypeService {

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Resource
    private Cache<String, List<ShopType>> shopTypeLocalCache;

    @Override
    public Result queryShopList() {
        List<ShopType> types = shopTypeLocalCache.get(CACHE_SHOP_TYPE_KEY, this::loadShopTypes);
        return types == null ? Result.fail("店铺类型出错了") : Result.ok(types);
    }

    private List<ShopType> loadShopTypes(String key) {
        String json = stringRedisTemplate.opsForValue().get(key);
        if (StrUtil.isNotBlank(json)) {
            return JSONUtil.toList(json, ShopType.class);
        }
        List<ShopType> types = query().orderByAsc("sort").list();
        if (types == null || types.isEmpty()) {
            return null;
        }
        stringRedisTemplate.opsForValue().set(key, JSONUtil.toJsonStr(types));
        return types;
    }
}
