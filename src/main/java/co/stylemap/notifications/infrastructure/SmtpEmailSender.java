package co.stylemap.notifications.infrastructure;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "stylemap.notifications.email.provider", havingValue = "smtp", matchIfMissing = true)
public class SmtpEmailSender implements EmailSender {

    private final JavaMailSender mail;
    private final String from;

    public SmtpEmailSender(JavaMailSender mail, @Value("${stylemap.notifications.email.from:StyleMap <no-reply@stylemap.local>}") String from) {
        this.mail = mail;
        this.from = from;
    }

    @Override
    public String provider() {
        return "smtp";
    }

    @Override
    public void send(String to, String subject, String body) {
        SimpleMailMessage m = new SimpleMailMessage();
        m.setFrom(from);
        m.setTo(to);
        m.setSubject(subject);
        m.setText(body + "\n\n--\nStyleMap. Puedes cambiar qué avisos recibes en Notificaciones > Preferencias.");
        mail.send(m);
    }
}
