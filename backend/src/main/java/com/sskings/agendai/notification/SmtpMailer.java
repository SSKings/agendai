package com.sskings.agendai.notification;

import com.sskings.agendai.common.ApiException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;

/** SMTP do provedor (application.yml: spring.mail.*). Falha → 503, sem o detalhe do provedor e sem o endereço no log. */
@Slf4j
@Component
class SmtpMailer implements Mailer {

    static final String UNAVAILABLE = "Email unavailable, try again";

    private final JavaMailSender sender;
    private final String from;

    SmtpMailer(JavaMailSender sender, @Value("${agendai.mail.from}") String from) {
        this.sender = sender;
        this.from = from;
    }

    @Override
    public void send(String to, String subject, String text) {
        send(to, subject, text, null);
    }

    @Override
    public void send(String to, String subject, String text, String unsubscribe) {
        try {
            MimeMessage m = sender.createMimeMessage();
            MimeMessageHelper h = new MimeMessageHelper(m, false, StandardCharsets.UTF_8.name());
            h.setFrom(from);
            h.setTo(to);
            h.setSubject(subject);
            h.setText(text, false);
            if (unsubscribe != null) m.setHeader("List-Unsubscribe", "<" + unsubscribe + ">");
            sender.send(m);
        } catch (MailException | MessagingException e) {
            log.warn("Envio de e-mail falhou: {}", e.getClass().getSimpleName());
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, UNAVAILABLE);
        }
    }
}
