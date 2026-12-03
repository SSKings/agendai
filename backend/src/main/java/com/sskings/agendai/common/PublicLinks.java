package com.sskings.agendai.common;

/**
 * Links do front nos e-mails. O token vai no fragmento ({@code #token}): o navegador não o manda ao servidor nem o põe
 * no Referer (a página o envia no corpo).
 */
public final class PublicLinks {

    private PublicLinks() {}

    /** Página pública do estabelecimento: {@code {PUBLIC_URL}/agendar/{link}/{página}#{token}}. */
    public static String page(String publicUrl, String slug, String page, String token) {
        return app(publicUrl, "/agendar/" + slug + "/" + page, token);
    }

    /** Página do app com token: {@code {PUBLIC_URL}{caminho}#{token}} (ex.: {@code /redefinir-senha}). */
    public static String app(String publicUrl, String path, String token) {
        return app(publicUrl, path) + "#" + token;
    }

    /** Página do app: {@code {PUBLIC_URL}{caminho}}, sem barra dobrada se o endereço terminar em barra. */
    public static String app(String publicUrl, String path) {
        return publicUrl.replaceAll("/+$", "") + path;
    }
}
