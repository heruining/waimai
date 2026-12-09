package com.sky.service.impl;

import com.sky.service.ShopService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

@Service
public class ShopServiceImpl implements ShopService {
    public static String key="SHOP_STATUS";
    @Autowired
    RedisTemplate redisTemplate;
    public void setStatus(Integer status) {
        redisTemplate.opsForValue().set(key, status);
    }

    public Integer getStatus() {
        Integer status = (Integer) redisTemplate.opsForValue().get(key);
        return status;
    }
}
