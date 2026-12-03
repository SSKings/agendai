package com.sskings.agendai.common;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CommonTest {

    @Test
    @DisplayName("Texto: espaços juntos e nas pontas saem; nulo continua nulo")
    void texts() {
        assertThat(Texts.clean("  Ana   Souza  ")).isEqualTo("Ana Souza");
        assertThat(Texts.clean(null)).isNull();
    }

    @Test
    @DisplayName("Comparação sem acento e sem maiúscula; nulo vira vazio")
    void folding() {
        assertThat(Folding.fold("  São   JOÃO ")).isEqualTo("sao joao");
        assertThat(Folding.fold(null)).isEmpty();
    }

    @Test
    @DisplayName("Tokens: 256 bits em base64url (43 caracteres), formato conferido, SHA-256 hexadecimal; algoritmo ausente dá erro claro")
    void tokens() {
        String t = Tokens.random();
        assertThat(Tokens.wellFormed(t)).isTrue();
        assertThat(Tokens.random()).isNotEqualTo(t);
        assertThat(Tokens.wellFormed(null)).isFalse();
        assertThat(Tokens.wellFormed(t + "x")).isFalse();
        assertThat(Tokens.wellFormed("+".repeat(43))).isFalse();
        assertThat(Tokens.sha256("abc")).isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
        assertThatThrownBy(() -> Tokens.digest("NAO-EXISTE", "abc")).isInstanceOf(IllegalStateException.class)
                .hasMessage("NAO-EXISTE unavailable");
        assertThat(Tokens.sha256Text("ção")).as("UTF-8, não ASCII com '?'")
                .isEqualTo("4ab2d81279c483cb89ff8224683c386fc9ad7837c9fe19a3f6c32af25384bdaf").isNotEqualTo(Tokens.sha256Text("???"));
    }

    record Named(@NoLinks String name) {}

    @Test
    @DisplayName("Nomes sem link nem e-mail: barra endereço de site, de e-mail e 'palavra.domínio'; abreviações e números passam")
    void noLinks() {
        try (var factory = jakarta.validation.Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();
            assertThat(validator.validate(new Named(null))).as("nulo é com @NotBlank").isEmpty();
            for (String ok : new String[]{"Ana Souza", "Dr. Silva", "J.R. Barbearia", "S.A.", "Studio 3.0", "Salão & Cia.", "Zé - Corte 1.5h"}) {
                assertThat(validator.validate(new Named(ok))).as(ok).isEmpty();
            }
            for (String bad : new String[]{"exemplo.com", "Barbearia EXEMPLO.COM.BR", "bit.ly/oferta", "www.golpe", "WWW.x",
                    "http://x", "HTTPS://x", "ana@x", "Sr.Silva", "loja.app agora", "exemplo\uFF0Ecom", "exemplo\u3002com", "www\uFF61x"}) {
                assertThat(validator.validate(new Named(bad))).as(bad).hasSize(1)
                        .allMatch(v -> v.getMessage().equals(NoLinks.MESSAGE));
            }
        }
    }

    @Test
    @DisplayName("Chave de limite por e-mail: variações da mesma caixa (+sufixo, caixa, pontos no Gmail) dão a mesma chave; outra caixa, outra")
    void emailKeys() {
        String base = EmailKeys.limitKey("ana@teste.com");
        assertThat(base).isEqualTo(Tokens.sha256Text("ana@teste.com"));
        assertThat(EmailKeys.limitKey(" ANA+promo@Teste.com ")).isEqualTo(base);
        assertThat(EmailKeys.limitKey("+ana@teste.com")).as("'+' no começo não é sufixo").isNotEqualTo(base);
        assertThat(EmailKeys.limitKey("a.n.a@teste.com")).as("pontos contam fora do Gmail").isNotEqualTo(base);
        assertThat(EmailKeys.limitKey("a.n.a+x@googlemail.com")).isEqualTo(EmailKeys.limitKey("ana@gmail.com"));
        assertThat(EmailKeys.limitKey("sem-arroba")).isEqualTo(Tokens.sha256Text("sem-arroba@"));
    }
}
