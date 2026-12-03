package com.sskings.agendai.publicbooking;

import com.sskings.agendai.common.ApiException;
import com.sskings.agendai.common.EmailKeys;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;

/**
 * Limite por e-mail de destino dos envios da página pública (3.5c): o código de confirmação vai para qualquer endereço
 * digitado, com o remetente do Agendaí e o nome do estabelecimento no assunto. Sem este limite, qualquer um encheria a
 * caixa de alguém (ou queimaria a reputação do remetente) somando estabelecimentos e origens. No Redis (vale entre
 * instâncias e entre estabelecimentos); a chave leva só o SHA-256 do endereço. Conta só o que vai ser enviado de fato
 * (o pendente já criado), então ninguém gasta a cota de outra pessoa com pedidos que nem chegam a mandar e-mail.
 * Redis fora → 503 (a página pública já não reserva sem ele). Variações do mesmo endereço contam juntas
 * ({@link EmailKeys}). Limitação: quem sabe o e-mail de alguém consegue gastar a cota dele (até o dia virar, em UTC) e
 * impedir que receba código por este endereço — a mensagem sugere usar outro.
 */
@Slf4j
@Component
class MailDestinationLimit {

    static final int PER_HOUR = 5;
    static final int PER_DAY = 10;
    static final String TOO_MANY = "Too many emails to this address";

    private final StringRedisTemplate redis;
    private final Clock clock;

    MailDestinationLimit(StringRedisTemplate redis, Clock clock) {
        this.redis = redis;
        this.clock = clock;
    }

    /**
     * Antes de gravar qualquer coisa: só lê os contadores. Já acima do limite → 429 sem gastar a reserva nem gravar
     * cliente e pendente (que a {@link #count} desfaria depois).
     */
    void check(String email) {
        long seconds = clock.instant().getEpochSecond();
        String who = EmailKeys.limitKey(email);
        try {
            if (over(hourKey(who, seconds), PER_HOUR) || over(dayKey(who, seconds), PER_DAY)) throw refused();
        } catch (DataAccessException e) {
            throw ApiException.unavailable(Holds.UNAVAILABLE);
        }
    }

    /**
     * Conta um envio para {@code email}; acima do limite da hora ou do dia, 429. O do dia só conta se a hora não
     * estourou: uma recusa não gasta a cota do dia de ninguém.
     */
    void count(String email) {
        long seconds = clock.instant().getEpochSecond();
        String who = EmailKeys.limitKey(email);
        try {
            if (incr(hourKey(who, seconds), Duration.ofHours(2)) > PER_HOUR) throw refused();
            if (incr(dayKey(who, seconds), Duration.ofDays(2)) > PER_DAY) throw refused();
        } catch (DataAccessException e) {
            throw ApiException.unavailable(Holds.UNAVAILABLE);
        }
    }

    static String hourKey(String who, long seconds) {
        return "rl:mailto:h:" + who + ":" + seconds / 3600;
    }

    static String dayKey(String who, long seconds) {
        return "rl:mailto:d:" + who + ":" + seconds / 86400;
    }

    private boolean over(String key, int limit) {
        String v = redis.opsForValue().get(key);
        return v != null && Long.parseLong(v) >= limit;
    }

    private static ApiException refused() {
        log.info("Limite de e-mails por destino atingido na página pública");   // sem o endereço nem o hash
        return ApiException.tooManyRequests(TOO_MANY);
    }

    private long incr(String key, Duration ttl) {
        long n = redis.opsForValue().increment(key);       // nunca nulo fora de pipeline/transação do Redis
        if (n == 1) redis.expire(key, ttl);
        return n;
    }
}
