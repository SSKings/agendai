package com.sskings.agendai.auth;

import com.sskings.agendai.common.ApiException;
import com.sskings.agendai.common.Tokens;
import com.sskings.agendai.notification.AccountMail;
import com.sskings.agendai.support.MutableClock;
import com.sskings.agendai.user.User;
import com.sskings.agendai.user.UserRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** O que a integração não alcança: corridas e as fronteiras de cada regra, uma a uma. */
class PasswordResetTest {

    private final UserRepository users = mock(UserRepository.class);
    private final AccountTokenRepository tokens = mock(AccountTokenRepository.class);
    private final RefreshTokens refreshTokens = mock(RefreshTokens.class);
    private final AccountMail mail = mock(AccountMail.class);
    private final MutableClock clock = new MutableClock();

    private final TransactionTemplate tx = mock(TransactionTemplate.class);

    private PasswordReset service(AccountEmailLimits limits) {
        return new PasswordReset(users, tokens, refreshTokens, limits, mail, mock(Signups.class), mock(com.sskings.agendai.db.Audit.class), mock(PasswordEncoder.class), tx, clock, "https://agendai.app/");
    }

    @Test
    @DisplayName("Conta apagada entre achar o link e redefinir: o mesmo 400 do link inválido, nada revogado nem enviado")
    void vanishedUser() {
        String raw = Tokens.random();
        when(tokens.findUserIdByHash(Tokens.sha256(raw))).thenReturn(Optional.of(UUID.randomUUID()));
        when(users.findByIdForUpdate(any())).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service(mock(AccountEmailLimits.class)).reset(raw, "Pirilampo9182"))
                .isInstanceOf(ApiException.class).hasMessage(PasswordReset.INVALID_LINK);
        verify(tokens, never()).findByHashForUpdate(anyString());
        verifyNoInteractions(refreshTokens, mail);
    }

    @Test
    @DisplayName("Link malformado: o mesmo 400, sem nem consultar o banco")
    void malformedLink() {
        assertThatThrownBy(() -> service(mock(AccountEmailLimits.class)).reset("curto", "Pirilampo9182"))
                .isInstanceOf(ApiException.class).hasMessage(PasswordReset.INVALID_LINK);
        verifyNoInteractions(tokens, users, refreshTokens, mail);
    }

    @Test
    @DisplayName("E-mail acima do limite: nada vai para a fila")
    void limitedEmailSkipsLookup() {
        AccountEmailLimits limits = mock(AccountEmailLimits.class);
        when(limits.allow(AccountEmailLimits.Kind.FORGOT, "1.2.3.4", "a@x.com")).thenReturn(false);
        service(limits).forgot("a@x.com", "1.2.3.4");
        verifyNoInteractions(users, tokens, mail, tx);
    }

    @Test
    @DisplayName("Pedido aceito: a requisição só entrega o trabalho à fila; procurar a conta e gravar o token é lá, numa transação")
    @SuppressWarnings("unchecked")
    void forgotDefersEverything() {
        AccountEmailLimits limits = mock(AccountEmailLimits.class);
        when(limits.allow(AccountEmailLimits.Kind.FORGOT, "1.2.3.4", "a@x.com")).thenReturn(true);
        service(limits).forgot("a@x.com", "1.2.3.4");
        verifyNoInteractions(users, tokens, tx);
        var job = org.mockito.ArgumentCaptor.forClass(java.util.function.Supplier.class);
        verify(mail).prepareAndSend(job.capture());
        when(tx.execute(any())).thenAnswer(inv -> ((org.springframework.transaction.support.TransactionCallback<?>) inv.getArgument(0)).doInTransaction(null));
        when(users.findByEmail("a@x.com")).thenReturn(Optional.empty());
        assertThat(job.getValue().get()).as("sem conta: nada a mandar").isEqualTo(Optional.empty());
        verify(tx).execute(any());

        User ana = new User("Ana", "a@x.com", "hash", clock.instant());
        when(users.findByEmail("a@x.com")).thenReturn(Optional.of(ana));
        var sent = (Optional<AccountMail.Message>) job.getValue().get();
        assertThat(sent).isPresent();
        assertThat(sent.get().to()).isEqualTo("a@x.com");
        assertThat(sent.get().text()).contains("https://agendai.app/redefinir-senha#").doesNotContain("app//");
        verify(tokens).save(any());
    }

    @Test
    @DisplayName("Redis fora no meio da contagem: 503 'tente de novo' para todos")
    void redisDown() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.opsForValue()).thenThrow(new org.springframework.data.redis.RedisConnectionFailureException("fora"));
        assertThatThrownBy(() -> new AccountEmailLimits(redis, clock).allow(AccountEmailLimits.Kind.FORGOT, "1.2.3.4", "a@x.com"))
                .isInstanceOf(ApiException.class).hasMessage(AccountEmailLimits.BUSY);
    }

    @Test
    @DisplayName("Link vale até o último instante antes de vencer, só uma vez e só para a própria finalidade")
    void usable() {
        Instant now = clock.instant();
        AccountToken t = new AccountToken(UUID.randomUUID(), AccountToken.Purpose.PASSWORD_RESET, "h", now, now.plus(Duration.ofMinutes(30)));
        assertThat(t.usableFor(AccountToken.Purpose.PASSWORD_RESET, now.plus(Duration.ofMinutes(30)).minusNanos(1))).isTrue();
        assertThat(t.usableFor(AccountToken.Purpose.PASSWORD_RESET, now.plus(Duration.ofMinutes(30)))).isFalse();
        assertThat(t.usableFor(null, now)).as("outra finalidade").isFalse();
        t.setUsedAt(now);
        assertThat(t.usableFor(AccountToken.Purpose.PASSWORD_RESET, now)).isFalse();
    }

    @Test
    @DisplayName("Limites: a chave do e-mail é o hash (nunca o endereço), por hora; TTL só na primeira contagem; IPv6 pelo /64")
    void limitKeys() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked") ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        long hour = clock.instant().getEpochSecond() / 3600;
        String ipKey = "rl:forgot:ip:2001:0db8:0001:0002::/64:" + hour;
        String emailKey = "rl:forgot:e:" + com.sskings.agendai.common.EmailKeys.limitKey("a@x.com") + ":" + hour;
        when(ops.increment(ipKey)).thenReturn(1L, 2L, (long) AccountEmailLimits.PER_SOURCE_HOUR, AccountEmailLimits.PER_SOURCE_HOUR + 1L);
        when(ops.increment(emailKey)).thenReturn(1L, (long) AccountEmailLimits.PER_EMAIL_HOUR, AccountEmailLimits.PER_EMAIL_HOUR + 1L);
        AccountEmailLimits limits = new AccountEmailLimits(redis, clock);
        assertThat(limits.allow(AccountEmailLimits.Kind.FORGOT, "2001:db8:1:2::99", "a@x.com")).isTrue();
        assertThat(limits.allow(AccountEmailLimits.Kind.FORGOT, "2001:db8:1:2::99", "a@x.com")).as("o 3º do e-mail ainda sai").isTrue();
        assertThat(limits.allow(AccountEmailLimits.Kind.FORGOT, "2001:db8:1:2::98", "a@x.com")).as("o 10º da origem passa; o 4º do e-mail não sai").isFalse();
        verify(redis).expire(ipKey, Duration.ofHours(2));
        verify(redis).expire(emailKey, Duration.ofHours(2));
        assertThatThrownBy(() -> limits.allow(AccountEmailLimits.Kind.FORGOT, "2001:db8:1:2::97", "a@x.com")).isInstanceOf(ApiException.class).hasMessage("Too many requests");
    }
}
