package com.sskings.agendai.publicbooking;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class HoldsTest {

    @Test
    @DisplayName("O que foi segurado vai e volta do Redis sem perder nada")
    void encodeDecode() {
        Holds.Hold h = new Holds.Hold(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), LocalDateTime.parse("2026-11-30T09:15"));
        assertThat(Holds.Hold.decode(h.encode())).isEqualTo(h);
    }

    @Test
    @DisplayName("Redis fora ao usar a reserva: 503 'tente de novo'")
    void takeWithRedisDown() {
        org.springframework.data.redis.core.StringRedisTemplate redis = org.mockito.Mockito.mock(org.springframework.data.redis.core.StringRedisTemplate.class);
        org.mockito.Mockito.when(redis.opsForValue()).thenThrow(new org.springframework.data.redis.RedisConnectionFailureException("fora"));
        Holds holds = new Holds(redis, new com.sskings.agendai.support.MutableClock());
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> holds.take("x".repeat(43)))
                .isInstanceOf(com.sskings.agendai.common.ApiException.class).hasMessage(Holds.UNAVAILABLE);
    }
}
