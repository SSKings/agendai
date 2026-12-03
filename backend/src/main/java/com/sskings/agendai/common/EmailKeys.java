package com.sskings.agendai.common;

import java.util.Locale;
import java.util.Set;

/**
 * Chave de limite por e-mail de destino (3.5c): o SHA-256 do endereço <b>normalizado para a caixa</b>, nunca o
 * endereço em claro. Variações que caem na mesma caixa contam juntas — senão {@code vitima+1@}, {@code vitima+2@}...
 * (sub-endereçamento, aceito pela maioria dos provedores) e {@code v.i.t.i.m.a@gmail.com} (o Gmail ignora os pontos)
 * furariam o limite. Serve só para contar: o e-mail é enviado ao endereço como foi digitado.
 */
public final class EmailKeys {

    private static final Set<String> DOTLESS = Set.of("gmail.com", "googlemail.com");

    private EmailKeys() {}

    public static String limitKey(String email) {
        String e = email.strip().toLowerCase(Locale.ROOT);
        int at = e.lastIndexOf('@');
        String local = at < 0 ? e : e.substring(0, at);
        String domain = at < 0 ? "" : e.substring(at + 1);
        int plus = local.indexOf('+');
        if (plus > 0) local = local.substring(0, plus);
        if (DOTLESS.contains(domain)) {
            local = local.replace(".", "");
            domain = "gmail.com";
        }
        return Tokens.sha256Text(local + "@" + domain);
    }
}
