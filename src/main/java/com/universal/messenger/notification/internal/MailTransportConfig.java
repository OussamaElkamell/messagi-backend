package com.universal.messenger.notification.internal;

import com.universal.messenger.shared.AppProperties;
import jakarta.mail.internet.MimeMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.time.Duration;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;

/**
 * Picks the mail transport, in this order:
 * <ol>
 *   <li>Brevo's transactional API when {@code BREVO_API_KEY} is set;</li>
 *   <li>SMTP when {@code spring.mail.host} (env SPRING_MAIL_HOST) is configured;</li>
 *   <li>otherwise the development transport, which writes each email, links included, to the
 *       application log (a warning is logged at startup).</li>
 * </ol>
 */
@Configuration
@EnableConfigurationProperties(BrevoProperties.class)
class MailTransportConfig {

    private static final Logger log = LoggerFactory.getLogger(MailTransportConfig.class);

    @Bean
    MailTransport mailTransport(ObjectProvider<JavaMailSender> senderProvider, AppProperties props, BrevoProperties brevo) {
        if (brevo.enabled()) {
            log.info("Sending email through Brevo ({})", brevo.baseUrl());
            SimpleClientHttpRequestFactory http = new SimpleClientHttpRequestFactory();
            http.setConnectTimeout(Duration.ofSeconds(5));
            http.setReadTimeout(brevo.timeout());
            return new BrevoMailTransport(RestClient.builder().requestFactory(http), brevo, props.mail().from());
        }
        JavaMailSender sender = senderProvider.getIfAvailable();
        if (sender != null) {
            return message -> {
                MimeMessage mime = sender.createMimeMessage();
                MimeMessageHelper helper = new MimeMessageHelper(mime, true, "UTF-8");
                helper.setFrom(props.mail().from());
                helper.setTo(message.to());
                helper.setSubject(message.subject());
                helper.setText(message.textBody(), message.htmlBody());
                sender.send(mime);
            };
        }
        log.warn("No email provider configured (BREVO_API_KEY or SPRING_MAIL_HOST). Emails will be written to the log. "
                + "Do not run like this in production.");
        return message -> log.info("""

                ===== DEV EMAIL (not sent) =====
                To: {}
                Subject: {}

                {}
                ================================""", message.to(), message.subject(), message.textBody());
    }
}
