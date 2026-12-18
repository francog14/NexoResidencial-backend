package cl.nexoresidencial.operaciones;

import cl.nexoresidencial.core.Access;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class OperacionesTests {
    @Autowired EncomiendasController encomiendas;
    @Autowired CasosController casos;
    @Autowired ComunicadosController comunicados;
    @Autowired Access access;
    @Autowired JdbcTemplate db;

    private void ingresar(long usuario, long membresia) {
        var auth = UsernamePasswordAuthenticationToken.authenticated(usuario, null, List.of());
        auth.setDetails(membresia);
        SecurityContextHolder.getContext().setAuthentication(auth);
    }

    @AfterEach
    void salir() {
        SecurityContextHolder.clearContext();
    }

    private boolean contiene(List<Map<String, Object>> filas, long id) {
        return filas.stream().anyMatch(fila -> ((Number) fila.get("id")).longValue() == id);
    }

    @Test
    void encomiendaSoloDelDestinatarioYRetiroUnico() {
        ingresar(3, 3);
        long tercero = access.insert("""
            INSERT INTO residente(edificio_id,unidad_id,nombre,relacion,ingreso)
            VALUES(1,1,'Otra persona','Integrante',?)
            """, access.now().toLocalDate());
        long otra = encomiendas.recibir(new EncomiendasController.Recepcion(1, tercero, "Transporte", null)).get("id");
        long propia = encomiendas.recibir(new EncomiendasController.Recepcion(1, 1, "Transporte", null)).get("id");
        ingresar(4, 4);
        assertTrue(contiene(encomiendas.listar(), propia));
        assertFalse(contiene(encomiendas.listar(), otra));
        var retiro = new EncomiendasController.Retiro("Camila Díaz");
        assertThrows(ResponseStatusException.class, () -> encomiendas.retirar(propia, retiro));
        ingresar(3, 3);
        encomiendas.retirar(propia, retiro);
        assertEquals("Retirada", db.queryForObject("SELECT estado FROM encomienda WHERE id=?", String.class, propia));
        assertThrows(ResponseStatusException.class, () -> encomiendas.retirar(propia, retiro));
        assertThrows(ResponseStatusException.class, () ->
                encomiendas.recibir(new EncomiendasController.Recepcion(2, 1, "Transporte", null)));
    }

    @Test
    void historialDeSolicitudYSeguimientoPrivadoDeBitacora() {
        ingresar(3, 3);
        long incidente = casos.registrar(new CasosController.NuevoIncidente(null, null, "Noche", "Daños",
                "Alta", "Vidrio roto", "En la entrada")).get("id");
        casos.seguimiento(incidente, new CasosController.Seguimiento("En seguimiento", "Alta", "Área aislada"));
        assertTrue(contiene(casos.incidentes(), incidente));
        ingresar(4, 4);
        long caso = casos.abrir(new CasosController.NuevaSolicitud(1, "Reclamo", "Ruido",
                "Obras", "Martillazos de noche")).get("id");
        ingresar(2, 2);
        casos.responder(caso, new CasosController.Respuesta("Resuelto", "Normal", "Obras detenidas"));
        ingresar(4, 4);
        casos.reabrir(caso, new CasosController.Comentario("Volvieron hoy"));
        var solicitudes = casos.solicitudes();
        assertFalse(contiene(solicitudes, incidente));
        var fila = solicitudes.stream().filter(f -> f.get("id").equals(caso)).findFirst().orElseThrow();
        assertEquals("Pendiente", fila.get("estado"));
        assertTrue(fila.get("historial").toString().contains("Obras detenidas"));
        assertTrue(fila.get("historial").toString().contains("Volvieron hoy"));
        assertThrows(ResponseStatusException.class, casos::incidentes);
        assertThrows(ResponseStatusException.class,
                () -> casos.comentar(incidente, new CasosController.Comentario("No permitido")));
        db.update("UPDATE residente SET activo=false WHERE id=1");
        assertFalse(contiene(casos.solicitudes(), caso));
    }

    @Test
    void comunicadoProgramadoRespetaDestinoYNoDuplicaAvisos() {
        ingresar(2, 2);
        var ahora = access.now();
        long propio = comunicados.crear(new ComunicadosController.Aviso("Prueba", "Agua", "Departamentos",
                null, Set.of(1L, 2L), true, ahora.plusHours(1), ahora.plusHours(2))).get("id");
        long ajeno = comunicados.crear(new ComunicadosController.Aviso("Prueba", "Ascensor", "Torre",
                2L, null, false, null, null)).get("id");
        assertTrue(contiene(comunicados.listar(), propio));
        ingresar(4, 4);
        assertFalse(contiene(comunicados.listar(), ajeno));
        assertFalse(contiene(comunicados.listar(), propio));
        String avisos = "SELECT COUNT(*) FROM aviso WHERE usuario_id=4 AND titulo='Nuevo comunicado'";
        int inicial = db.queryForObject(avisos, Integer.class);
        db.update("UPDATE comunicado SET fecha=? WHERE id=?", ahora.minusMinutes(1), propio);
        comunicados.publicarPendientes();
        comunicados.publicarPendientes();
        assertTrue(contiene(comunicados.listar(), propio));
        assertEquals(inicial + 1, db.queryForObject(avisos, Integer.class));
        ingresar(2, 2);
        comunicados.retirar(propio, new ComunicadosController.Retiro("Corrección"));
        ingresar(4, 4);
        assertFalse(contiene(comunicados.listar(), propio));
    }

    @Test
    void administradorNoAccedeADatosDeOtroEdificio() {
        long otro = access.insert("INSERT INTO edificio(nombre,direccion) VALUES('Otro','Otra calle')");
        long membresia = access.insert("INSERT INTO membresia(usuario_id,edificio_id,rol) VALUES(2,?,'ADMIN')", otro);
        ingresar(2, membresia);
        assertTrue(encomiendas.listar().isEmpty());
        assertTrue(casos.solicitudes().isEmpty());
        assertTrue(comunicados.listar().isEmpty());
        assertThrows(ResponseStatusException.class,
                () -> casos.responder(1, new CasosController.Respuesta("Cerrado", "Alta", "Sin permiso")));
        assertThrows(ResponseStatusException.class,
                () -> encomiendas.retirar(1, new EncomiendasController.Retiro("Sin permiso")));
        assertThrows(ResponseStatusException.class,
                () -> comunicados.retirar(1, new ComunicadosController.Retiro("Sin permiso")));
    }
}
