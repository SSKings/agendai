package com.sskings.agendai.publicbooking;

import com.sskings.agendai.common.ApiException;
import com.sskings.agendai.support.MutableClock;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** O que a integração não alcança: o Redis cair entre a reserva e o envio. */
class MailDestinationLimitTest {

    @Test
    @DisplayName("Redis fora: 503 'tente de novo' tanto na checagem quanto na contagem (sem o limite, nada sai)")
    void redisDown() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.opsForValue()).thenThrow(new RedisConnectionFailureException("fora"));
        MailDestinationLimit limit = new MailDestinationLimit(redis, new MutableClock());
        assertThatThrownBy(() -> limit.check("a@x.com")).isInstanceOf(ApiException.class).hasMessage(Holds.UNAVAILABLE);
        assertThatThrownBy(() -> limit.count("a@x.com")).isInstanceOf(ApiException.class).hasMessage(Holds.UNAVAILABLE);
    }

    @Test
    @DisplayName("Corrida entre a checagem e o envio: a contagem também recusa acima da hora (sem contar o dia) ou do dia")
    @SuppressWarnings("unchecked")
    void countRefuses() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        org.springframework.data.redis.core.ValueOperations<String, String> ops = mock(org.springframework.data.redis.core.ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        MutableClock clock = new MutableClock();
        MailDestinationLimit limit = new MailDestinationLimit(redis, clock);
        String who = com.sskings.agendai.common.EmailKeys.limitKey("a@x.com");
        long now = clock.instant().getEpochSecond();
        String hour = MailDestinationLimit.hourKey(who, now);
        String day = MailDestinationLimit.dayKey(who, now);
        when(ops.increment(hour)).thenReturn(6L, 2L);
        when(ops.increment(day)).thenReturn(11L);
        assertThatThrownBy(() -> limit.count("a@x.com")).hasMessage(MailDestinationLimit.TOO_MANY);
        org.mockito.Mockito.verify(ops, org.mockito.Mockito.never()).increment(day);
        assertThatThrownBy(() -> limit.count("a@x.com")).hasMessage(MailDestinationLimit.TOO_MANY);
        when(ops.get(hour)).thenReturn("4");
        when(ops.get(day)).thenReturn("9");
        org.assertj.core.api.Assertions.assertThatCode(() -> limit.check("a@x.com")).doesNotThrowAnyException();
        when(ops.get(day)).thenReturn("10");
        assertThatThrownBy(() -> limit.check("a@x.com")).hasMessage(MailDestinationLimit.TOO_MANY);
    }
}
