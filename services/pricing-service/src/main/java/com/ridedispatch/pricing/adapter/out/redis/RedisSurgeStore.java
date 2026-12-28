package com.ridedispatch.pricing.adapter.out.redis;

import com.ridedispatch.pricing.application.SurgeReader;
import com.ridedispatch.pricing.application.SurgeStore;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.Optional;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

@Component
class RedisSurgeStore implements SurgeReader, SurgeStore {

    private final StringRedisTemplate redis;

    RedisSurgeStore(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public Optional<BigDecimal> multiplier(String cityId, String cell) {
        String value = redis.opsForValue().get(SurgeKeys.surge(cityId, cell));
        if (value == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(new BigDecimal(value));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    @Override
    public void put(String cityId, String cell, BigDecimal multiplier, Duration ttl) {
        redis.opsForValue().set(SurgeKeys.surge(cityId, cell), multiplier.toPlainString(), ttl);
    }

    @Override
    public void clear(String cityId, String cell) {
        redis.delete(SurgeKeys.surge(cityId, cell));
    }
}
