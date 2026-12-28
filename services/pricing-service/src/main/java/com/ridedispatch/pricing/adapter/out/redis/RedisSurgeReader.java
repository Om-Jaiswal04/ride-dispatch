package com.ridedispatch.pricing.adapter.out.redis;

import com.ridedispatch.pricing.application.SurgeReader;
import java.math.BigDecimal;
import java.util.Optional;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

@Component
class RedisSurgeReader implements SurgeReader {

    private final StringRedisTemplate redis;

    RedisSurgeReader(StringRedisTemplate redis) {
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
}
