package com.universal.messenger.notification;

import com.universal.messenger.notification.internal.EmailMessage;
import com.universal.messenger.notification.internal.MailTransport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.util.HtmlUtils;

/**
 * Public API for transactional email. Messages are sent asynchronously and only after the
 * surrounding transaction commits, so a rolled-back action never emails anyone.
 * Links carry secrets, so they are passed straight to the transport and never persisted.
 */
@Service
public class EmailService {

    private static final Logger log = LoggerFactory.getLogger(EmailService.class);

    private final MailTransport transport;
    private final TaskExecutor executor;

    public EmailService(MailTransport transport, @Qualifier(MailExecutorConfig.MAIL_EXECUTOR) TaskExecutor executor) {
        this.transport = transport;
        this.executor = executor;
    }

    public void sendEmailVerification(String to, String name, String link) {
        dispatch(render("email-verification", to, "Confirm your email address",
                "Hi " + name + ",",
                "Confirm your email address to finish setting up your Messagi account. "
                        + "This link expires in 24 hours.",
                "Confirm email", link,
                "If you didn't create an account, you can ignore this email."));
    }

    public void sendPasswordReset(String to, String name, String link) {
        dispatch(render("password-reset", to, "Reset your password",
                "Hi " + name + ",",
                "Someone asked to reset the password for your account. This link expires in 30 minutes "
                        + "and can be used once.",
                "Choose a new password", link,
                "If this wasn't you, ignore this email: your password stays the same."));
    }

    public void sendInvitation(String to, String organizationName, String inviterName, String role, String link) {
        dispatch(render("invitation", to, inviterName + " invited you to " + organizationName,
                "Hello,",
                inviterName + " invited you to join " + organizationName + " on Messagi as "
                        + role.toLowerCase() + ". The invitation expires in 7 days.",
                "Accept invitation", link,
                "Sign in or create an account with this email address to accept."));
    }

    private void dispatch(EmailMessage message) {
        Runnable task = () -> {
            try {
                transport.send(message);
            } catch (Exception e) {
                log.error("Failed to send email '{}'", message.subject(), e);
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    executor.execute(task);
                }
            });
        } else {
            executor.execute(task);
        }
    }

    private static EmailMessage render(String tag, String to, String subject, String greeting, String body,
            String cta, String link, String footer) {
        String text = greeting + "\n\n" + body + "\n\n" + cta + ": " + link + "\n\n" + footer + "\n";
        String html = """
                <!doctype html><html><body style="margin:0;background:#f6f7f9;font-family:Inter,Arial,sans-serif;color:#0f172a">
                <table role="presentation" width="100%%" cellpadding="0" cellspacing="0"><tr><td align="center" style="padding:32px 16px">
                <table role="presentation" width="480" cellpadding="0" cellspacing="0" style="background:#ffffff;border:1px solid #e5e7eb;border-radius:14px">
                <tr><td style="padding:24px 32px 0;font-size:24px;font-weight:800;letter-spacing:-0.5px;color:#0f172a">Messag<span style="color:#2563eb">i</span></td></tr>
                <tr><td style="padding:20px 32px 32px">
                <p style="margin:0 0 16px;font-size:15px">%s</p>
                <p style="margin:0 0 24px;font-size:15px;line-height:1.55">%s</p>
                <a href="%s" style="display:inline-block;background:#0f172a;color:#ffffff;text-decoration:none;font-weight:600;padding:12px 24px;border-radius:999px">%s</a>
                <p style="margin:24px 0 0;font-size:13px;color:#5b6475;line-height:1.5">%s</p>
                </td></tr></table></td></tr></table></body></html>
                """.formatted(HtmlUtils.htmlEscape(greeting), HtmlUtils.htmlEscape(body),
                HtmlUtils.htmlEscape(link), HtmlUtils.htmlEscape(cta), HtmlUtils.htmlEscape(footer));
        return new EmailMessage(to, subject, text, html, tag);
    }
}
