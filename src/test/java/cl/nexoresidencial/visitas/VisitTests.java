package cl.nexoresidencial.visitas;

import java.time.LocalDateTime;
import java.util.List;
import cl.nexoresidencial.core.Access;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class VisitTests {
    @Autowired Visits visits;
    @Autowired Parking parking;
    @Autowired JdbcTemplate db;
    @Autowired Access access;

    private void login(long id) {
        var auth = new UsernamePasswordAuthenticationToken(id,id,List.of());
        auth.setDetails(id);
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    @AfterEach void clear() {
        SecurityContextHolder.clearContext();
    }

    private long pass() {
        login(4);
        return visits.create(new Visits.Pass(1,"Ana Test","Normal",null,null,null,null,null)).get("id");
    }

    private long space() {
        login(2);
        return parking.createSpace(new Parking.Space("PRUEBA-01")).get("id");
    }

    @Test void weeklyCalendarChecksDateDayAndTime() {
        var start = LocalDateTime.parse("2026-01-05T09:00");
        var end = LocalDateTime.parse("2026-01-16T12:00");
        var w = new VisitRules.Window(start,end,"1, 3, 5");
        assertTrue(w.allows(start));
        assertTrue(w.allows(start.plusDays(2).plusHours(1)));
        assertFalse(w.allows(start.plusDays(1)));
        assertFalse(w.allows(start.plusDays(4).plusHours(3)));
        assertFalse(w.allows(start.minusWeeks(1)));
        assertFalse(w.allows(end));
        assertThrows(IllegalArgumentException.class,()->new VisitRules.Window(start,end,"0,8"));
        assertThrows(IllegalArgumentException.class,()->VisitRules.plate("123;DELETE"));
    }

    @Test void plateAndSpotAreExclusiveUntilExit() {
        long spot=space(), first=pass(), second=pass();
        login(2);
        long other=parking.createSpace(new Parking.Space("PRUEBA-02")).get("id");
        login(3);
        long id=visits.enter(first,new Visits.Entry("ab-cd 12",spot)).get("id");
        assertThrows(ResponseStatusException.class,()->visits.enter(first,new Visits.Entry(null,null)));
        assertThrows(ResponseStatusException.class,()->visits.enter(second,new Visits.Entry("ABCD12",other)));
        assertThrows(ResponseStatusException.class,()->visits.enter(second,new Visits.Entry("AABB11",spot)));
        assertEquals("ABCD12",db.queryForObject("SELECT patente FROM ingreso WHERE id=?",String.class,id));
        assertTrue(parking.spaces().stream().anyMatch(row -> "ABCD12".equals(row.get("patente")) &&
                "Ocupado".equals(row.get("estado"))));
        assertEquals(420*60000L,db.queryForObject("SELECT limite_ms-entrada_ms FROM ingreso WHERE id=?",Long.class,id));
        parking.exit(id);
        assertThrows(ResponseStatusException.class,()->visits.enter(first,new Visits.Entry(null,null)));
        visits.enter(second,new Visits.Entry("ABCD12",spot));
        assertEquals(2,parking.entries().stream().filter(r->"ABCD12".equals(r.get("patente"))).count());
    }

    @Test void warningsAndExpiryAreIdempotentAndExtensionIsBounded() {
        long spot=space(), pass=pass();
        login(3);
        long id=visits.enter(pass,new Visits.Entry("BBCC12",spot)).get("id");
        login(2);
        db.update("UPDATE edificio SET limite_min=240,extension_min=120 WHERE id=1");
        assertThrows(ResponseStatusException.class,()->parking.extend(id,new Parking.Extension(90,"Excede regla original")));
        parking.extend(id,new Parking.Extension(10,"Retraso"));
        assertThrows(ResponseStatusException.class,()->parking.extend(id,new Parking.Extension(10,"Segunda")));
        assertEquals(430*60000L,db.queryForObject("SELECT limite_ms-entrada_ms FROM ingreso WHERE id=?",Long.class,id));
        db.update("UPDATE ingreso SET aviso_ms=0 WHERE id=?",id);
        parking.alerts();
        parking.alerts();
        assertEquals(1,db.queryForObject("""
            SELECT COUNT(*) FROM aviso WHERE usuario_id=3 AND titulo='Estacionamiento por vencer' AND mensaje LIKE '%BBCC12%'
            """,Integer.class));
        db.update("UPDATE ingreso SET limite_ms=1 WHERE id=?",id);
        parking.alerts();
        parking.alerts();
        assertEquals(1,db.queryForObject("""
            SELECT COUNT(*) FROM aviso WHERE usuario_id=3 AND titulo='Estacionamiento vencido' AND mensaje LIKE '%BBCC12%'
            """,Integer.class));
        assertTrue(parking.entries().stream().anyMatch(r->"BBCC12".equals(r.get("patente")) && "Vencido".equals(r.get("alerta"))));
        parking.exit(id);
        assertTrue(parking.entries().stream().anyMatch(r->"BBCC12".equals(r.get("patente")) &&
            "Finalizado".equals(r.get("estado")) && r.get("exceso")!=null));
    }

    @Test void residentCannotAdmitOthersOrViewAnotherHousehold() {
        long id=pass();
        assertThrows(ResponseStatusException.class,()->visits.enter(id,new Visits.Entry(null,null)));
        visits.revoke(id);
        login(3);
        assertThrows(ResponseStatusException.class,()->visits.enter(id,new Visits.Entry(null,null)));
        long resident=access.insert("""
            INSERT INTO residente(edificio_id,unidad_id,nombre,relacion,ingreso,autoriza)
            VALUES(1,2,'Otro residente','Integrante',?,true)
            """,access.now().toLocalDate());
        long other=visits.create(new Visits.Pass(resident,"Visitante privado","Normal",null,null,null,null,"Confirmado 10:00")).get("id");
        visits.enter(other,new Visits.Entry(null,null));
        login(4);
        assertFalse(visits.list().stream().anyMatch(r->"Visitante privado".equals(r.get("visitante"))));
        assertFalse(parking.entries().stream().anyMatch(r->"Visitante privado".equals(r.get("visitante"))));
        assertThrows(ResponseStatusException.class,()->visits.revoke(other));
        assertThrows(ResponseStatusException.class,()->parking.addVehicle(new Parking.Vehicle(resident,"DDFF44",null,null,null)));
        long vehicle=parking.addVehicle(new Parking.Vehicle(1,"DDFF44",null,null,null)).get("id");
        parking.retire(vehicle);
        assertTrue(parking.vehicles().stream().anyMatch(r->"DDFF44".equals(r.get("patente")) && "Retirado".equals(r.get("estado"))));
    }
}
