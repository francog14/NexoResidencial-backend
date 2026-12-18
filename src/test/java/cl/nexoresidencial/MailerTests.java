package cl.nexoresidencial;

import cl.nexoresidencial.core.Mailer;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.*;
import org.springframework.mail.javamail.*;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class MailerTests {
    @Autowired JdbcTemplate db;
    private final LocalSender sender = new LocalSender();
    private Mailer mail;

    static class LocalSender extends JavaMailSenderImpl {
        boolean offline;
        final List<SimpleMailMessage> messages = new ArrayList<>();
        @Override public void send(SimpleMailMessage message) {
            if (offline) throw new MailSendException("Simulación de caída");
            messages.add(message);
        }
    }

    @BeforeEach void start() {
        var factory = new DefaultListableBeanFactory();
        factory.registerSingleton("buzon", sender);
        mail = new Mailer(factory.getBeanProvider(JavaMailSender.class),db);
        ReflectionTestUtils.setField(mail,"from","app@nexo.test");
        ReflectionTestUtils.setField(mail,"url","https://local.test");
        ReflectionTestUtils.setField(mail,"enabledJobs",true);
    }

    @Test void failureSchedulesRetryAndDoesNotDuplicateSuccessfulNotice() {
        sender.offline=true;
        mail.process();
        assertEquals(1,db.queryForObject("SELECT intentos FROM aviso WHERE id=1",Integer.class));
        assertEquals("Pendiente",db.queryForObject("SELECT envio FROM aviso WHERE id=1",String.class));
        assertEquals("Recibida",db.queryForObject("SELECT estado FROM encomienda WHERE id=1",String.class));
        sender.offline=false;
        mail.process();
        assertTrue(sender.messages.isEmpty());
        db.update("UPDATE aviso SET proximo=0 WHERE id=1");
        mail.process();
        mail.process();
        assertEquals(1,sender.messages.size());
        assertEquals("residente@nexo.test",sender.messages.getFirst().getTo()[0]);
        assertEquals("Enviado",db.queryForObject("SELECT envio FROM aviso WHERE id=1",String.class));
    }

    @Test void disabledAccountIsExcludedAndRetryBudgetIsFinite() {
        db.update("UPDATE usuario SET activo=false WHERE id=4");
        db.update("UPDATE aviso SET intentos=4 WHERE id=2");
        sender.offline=true;
        mail.process();
        assertEquals(0,db.queryForObject("SELECT intentos FROM aviso WHERE id=1",Integer.class));
        assertEquals("Fallido",db.queryForObject("SELECT envio FROM aviso WHERE id=2",String.class));
    }
}
