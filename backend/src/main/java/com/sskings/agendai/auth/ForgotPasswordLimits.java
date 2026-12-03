package com.sskings.agendai.auth;

import com.sskings.agendai.common.ApiException;
import com.sskings.agendai.common.ClientSource;
import com.sskings.agendai.common.Tokens;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;

/**
 * Limites do "esqueci a senha", no Redis, por hora (vale entre instâncias): por origem (IPv6 pelo /64) e por e-mail
 * de destino — ninguém usa o Agendaí para encher a caixa de alguém de e-mails de redefinição. O e-mail entra na chave
 * só como SHA-256.
 * <ul>
 *   <li>Origem acima do limite: 429 (não diz nada sobre conta nenhuma).</li>
 *   <li>E-mail acima do limite: a resposta continua a de sempre (202), só não sai e-mail — um 429 aqui diria que
 *       alguém pediu para esse endereço.</li>
 *   <li>Redis fora: 503 para todos. Diferente do login (que segue com o bloqueio por conta no banco), aqui o limite por
 *       e-mail é a única barreira contra usar o Agendaí como disparador de e-mail.</li>
 * </ul>
 */
@Component
class ForgotPasswordLimits {

    static final int PER_SOURCE_HOUR = 10;
    static final int PER_EMAIL_HOUR = 3;
    static final String PREFIX = "rl:forgot:";
    static final String BUSY = "Busy, try again";

    private final StringRedisTemplate redis;
    private final Clock clock;

    ForgotPasswordLimits(StringRedisTemplate redis, Clock clock) {
        this.redis = redis;
        this.clock = clock;
    }

    /** Conta o pedido. Origem estourada → 429; devolve se ainda pode mandar e-mail para este endereço. */
    boolean allow(String ip, String email) {
        long hour = clock.instant().getEpochSecond() / 3600;
        try {
            if (count(PREFIX + "ip:" + ClientSource.of(ip) + ":" + hour) > PER_SOURCE_HOUR) {
                throw ApiException.tooManyRequests("Too many requests");
            }
            return count(PREFIX + "e:" + Tokens.sha256(email) + ":" + hour) <= PER_EMAIL_HOUR;
        } catch (DataAccessException e) {
            throw ApiException.unavailable(BUSY);
        }
    }

    private long count(String key) {
        long n = redis.opsForValue().increment(key);       // nunca nulo fora de pipeline/transação do Redis
        if (n == 1) redis.expire(key, Duration.ofHours(2));
        return n;
    }
}
