package com.sskings.agendai.common;

import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.Payload;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Nome sem endereço de site nem de e-mail (3.5c): os nomes de estabelecimento, serviço, profissional e cliente vão em
 * e-mails mandados pelo Agendaí (o código de confirmação vai para qualquer endereço digitado na página pública) — com
 * um link no nome, o Agendaí viraria um disparador de phishing com remetente confiável. Recusa {@code http:},
 * {@code https:}, {@code www.}, {@code @} e qualquer "palavra.domínio" (letras ou dígitos, ponto, duas ou mais letras
 * coladas: {@code exemplo.com}, {@code bit.ly}, também "Sr.Silva"); "Dr. Silva", "J.R.", "S.A." e "Studio 3.0" passam. Não pega tudo (ponto
 * disfarçado, "exemplo [ponto] com"): é uma barreira contra o óbvio, não um filtro de conteúdo.
 */
@Documented
@Constraint(validatedBy = NoLinks.Validator.class)
@Target({ElementType.FIELD, ElementType.PARAMETER, ElementType.RECORD_COMPONENT})
@Retention(RetentionPolicy.RUNTIME)
public @interface NoLinks {

    /** Ponto: o ASCII e os que a normalização de domínio (IDNA) trata como ponto (U+3002, U+FF0E, U+FF61). */
    String DOT = "[.\\u3002\\uFF0E\\uFF61]";
    String REGEX = "^(?!.*(?:https?:|www" + DOT + "|@|[\\p{L}\\p{N}-]" + DOT + "\\p{L}{2,})).*$";
    String MESSAGE = "must not contain links or email addresses";

    /**
     * Validador próprio (e não um {@code @Pattern} composto): o mesmo campo já tem o {@code @Pattern} do
     * {@link PlainText}, e com dois o gerador do contrato OpenAPI escolhia um ou outro conforme a ordem da reflexão —
     * o contrato mudava sozinho entre execuções.
     */
    class Validator implements ConstraintValidator<NoLinks, String> {
        private static final java.util.regex.Pattern RULE = java.util.regex.Pattern.compile(REGEX,
                java.util.regex.Pattern.CASE_INSENSITIVE | java.util.regex.Pattern.UNICODE_CASE);

        @Override
        public boolean isValid(String value, ConstraintValidatorContext context) {
            return value == null || RULE.matcher(value).matches();
        }
    }

    String message() default MESSAGE;
    Class<?>[] groups() default {};
    Class<? extends Payload>[] payload() default {};
}
