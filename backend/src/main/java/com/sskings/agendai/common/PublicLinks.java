package com.sskings.agendai.common;

/**
 * Links da página pública nos e-mails: {@code {PUBLIC_URL}/agendar/{link}/{página}#{token}}. O token vai no fragmento:
 * o navegador não o manda ao servidor nem o põe no Referer (a página o envia no corpo).
 */
public final class PublicLinks {

    private PublicLinks() {}

    public static String page(String publicUrl, String slug, String page, String token) {
        return publicUrl.replaceAll("/+$", "") + "/agendar/" + slug + "/" + page + "#" + token;
    }
}
