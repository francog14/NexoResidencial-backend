package cl.nexoresidencial.core;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.*;
import org.springframework.stereotype.Service;

@Service
@EnableAsync
public class Mailer {
    private final JavaMailSender sender;
    private final JdbcTemplate db;
    @Value("${nexo.mail.from}") private String from;
    @Value("${nexo.jobs:true}") private boolean enabledJobs;
    @Value("${nexo.base-url}") private String url;

    public Mailer(ObjectProvider<JavaMailSender> provider,JdbcTemplate db) {
        this.sender=provider.getIfAvailable(); this.db=db;
    }
    public boolean enabled() { return sender!=null && !from.isBlank(); }

    private void send(String to,String subject,String body) {
        var message=new SimpleMailMessage();
        message.setFrom(from); message.setTo(to);
        message.setSubject(subject); message.setText(body);
        sender.send(message);
    }

    @Async public void recovery(String to,String link) {
        try {
            send(to,"Recupera tu acceso a NexoResidencial",
                "Usa este enlace en los próximos 15 minutos. Si no lo pediste, ignora el mensaje.\n"+link);
        } catch (RuntimeException e) {
            System.getLogger("correo").log(System.Logger.Level.WARNING,"No se pudo enviar un enlace de recuperación.");
        }
    }

    // El envío se realiza fuera de las transacciones de recepción, ingreso y retiro.
    @Scheduled(fixedDelay=30000)
    public void process() {
        if(!enabledJobs || !enabled()) return;
        long time=System.currentTimeMillis();
        var pending=db.queryForList("""
            SELECT a.id,u.correo FROM aviso a JOIN usuario u ON u.id=a.usuario_id
            JOIN edificio e ON e.id=a.edificio_id
            WHERE a.envio='Pendiente' AND a.proximo<=? AND a.intentos<5 AND u.activo=true
            AND e.activo=true AND EXISTS (SELECT 1 FROM membresia m WHERE m.edificio_id=a.edificio_id
            AND m.usuario_id=u.id AND m.activo=true) ORDER BY a.id LIMIT 20
            """,time);
        for(var item:pending) {
            var id=item.get("id");
            if(db.update("""
                UPDATE aviso SET proximo=?, intentos=intentos+1
                WHERE id=? AND envio='Pendiente' AND proximo<=? AND intentos<5
                """,time+300000,id,time)==0) continue;
            try {
                send((String)item.get("correo"),"Nuevo aviso de NexoResidencial",
                    "Tienes una actualización de tu comunidad. Consulta el detalle en "+url);
                db.update("UPDATE aviso SET envio='Enviado',error_envio=NULL WHERE id=?",id);
            } catch (RuntimeException e) {
                db.update("""
                    UPDATE aviso SET envio=CASE WHEN intentos>=5 THEN 'Fallido' ELSE 'Pendiente' END,
                    error_envio='Fallo SMTP' WHERE id=?
                    """,id);
            }
        }
    }

    @Scheduled(fixedDelay=86400000,initialDelay=60000)
    public void expire() {
        if (!enabledJobs) return;
        db.update("DELETE FROM intento WHERE instante<?",System.currentTimeMillis()-2592000000L);
        db.update("DELETE FROM recuperacion WHERE expira<?",System.currentTimeMillis());
    }
}
